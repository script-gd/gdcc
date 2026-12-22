package gd.script.gdcc.api;

import gd.script.gdcc.exception.ApiBrokenLinkException;
import gd.script.gdcc.exception.ApiDirectoryNotEmptyException;
import gd.script.gdcc.exception.ApiEntryTypeMismatchException;
import gd.script.gdcc.exception.ApiLinkCycleException;
import gd.script.gdcc.exception.ApiPathNotFoundException;
import gd.script.gdcc.frontend.FrontendClassNameContract;
import gd.script.gdcc.util.StringUtil;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.nio.file.Path;
import java.time.Clock;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;

final class ModuleState {
    private static final @NotNull VirtualPath ROOT_PATH = VirtualPath.parse("/");
    private static final @NotNull String GENERATED_OUTPUT_DIR = "generated";
    private static final @NotNull String ARTIFACT_OUTPUT_DIR = "artifacts";

    private final @NotNull String moduleId;
    private final @NotNull String moduleName;
    private final @NotNull Clock clock;
    /// Allocated once by `API.createModule` from a global monotonic counter. Same-id module
    /// recreation after delete gets a fresh generation, so staleness checks must compare
    /// (generation, contentVersion) pairs rather than the version alone.
    private final long moduleGeneration;
    /// Monotonic count of content-changing writes (`putFile`/`deletePath`/`createDirectory`/
    /// `createLink`/options/classMap). Compile-output mounts do NOT count: they only publish
    /// non-`.gd` links that never enter the analysis source set
    /// (`frontend_lsp_foundation_implementation.md` §2.3.1).
    private long contentVersion;
    private final @NotNull DirectoryNode root;
    private @NotNull CompileOptions compileOptions;
    private @NotNull Map<String, String> topLevelCanonicalNameMap;
    private @Nullable CompileResult lastCompileResult;
    private @Nullable VirtualPath publishedOutputMountRoot;

    ModuleState(@NotNull String moduleId, @NotNull String moduleName, @NotNull Clock clock, long moduleGeneration) {
        this.moduleId = Objects.requireNonNull(moduleId, "moduleId must not be null");
        this.moduleName = Objects.requireNonNull(moduleName, "moduleName must not be null");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
        this.moduleGeneration = moduleGeneration;
        root = new DirectoryNode();
        compileOptions = CompileOptions.defaults();
        topLevelCanonicalNameMap = Map.of();
        lastCompileResult = null;
    }

    long moduleGeneration() {
        return moduleGeneration;
    }

    synchronized long contentVersion() {
        return contentVersion;
    }

    @NotNull
    synchronized ModuleSnapshot snapshot() {
        return new ModuleSnapshot(
                moduleId,
                moduleName,
                compileOptions,
                topLevelCanonicalNameMap,
                lastCompileResult != null,
                root.childCount()
        );
    }

    /// Creates an independent copy of this module under a new id. The VFS is deep-copied with
    /// fresh directory nodes while immutable file/link leaves are shared by reference (their
    /// content and metadata, including `updatedAt`, can never change, and later writes replace
    /// nodes instead of mutating them, so neither module can observe the other's edits).
    /// Compile options and the frozen class-name map are immutable values carried over as-is;
    /// compile runtime state deliberately starts fresh on the copy: no last result, no
    /// publication tracking, and the compiler-managed output links (`generated`/`artifacts`
    /// under the published mount root) are stripped — they would dangle onto the source's
    /// build directory, and the copy's first compile re-creates them anyway.
    synchronized @NotNull ModuleState copyFor(
            @NotNull String newModuleId, @Nullable String newModuleName, long newModuleGeneration
    ) {
        var copy = new ModuleState(newModuleId, newModuleName == null ? moduleName : newModuleName, clock, newModuleGeneration);
        copyChildrenInto(root, copy.root, ROOT_PATH);
        copy.compileOptions = compileOptions;
        copy.topLevelCanonicalNameMap = topLevelCanonicalNameMap;
        return copy;
    }

    private void copyChildrenInto(
            @NotNull DirectoryNode source,
            @NotNull DirectoryNode target,
            @NotNull VirtualPath currentPath
    ) {
        for (var entry : source.children()) {
            if (currentPath.equals(publishedOutputMountRoot)
                    && (GENERATED_OUTPUT_DIR.equals(entry.getKey()) || ARTIFACT_OUTPUT_DIR.equals(entry.getKey()))) {
                continue;
            }
            target.putChild(entry.getKey(), switch (entry.getValue()) {
                case DirectoryNode directory -> {
                    var directoryCopy = new DirectoryNode();
                    copyChildrenInto(directory, directoryCopy, currentPath.child(entry.getKey()));
                    yield directoryCopy;
                }
                case FileNode file -> file;
                case LinkNode link -> link;
            });
        }
    }

    /// `createDirectory(...)` is idempotent for existing directories and creates missing ancestors.
    /// `contentVersion` advances only when the tree actually changes: an idempotent mkdir and a
    /// type-conflict failure both leave the version untouched.
    synchronized @NotNull VfsEntrySnapshot.DirectoryEntrySnapshot createDirectory(@NotNull VirtualPath path) {
        if (path.isRoot()) {
            return root.snapshot(path);
        }
        DirectoryNode parent;
        try {
            parent = requireParentDirectory(path, false);
        } catch (ApiPathNotFoundException _) {
            parent = null; // missing ancestors will be created below — a real change
        }
        var existing = parent == null ? null : parent.child(path.name());
        if (existing instanceof DirectoryNode directoryNode) {
            return directoryNode.snapshot(path);
        }
        if (existing != null) {
            // File/link conflict: let the internal path raise without touching the version.
            return createDirectoryInternal(path);
        }
        contentVersion++;
        return createDirectoryInternal(path);
    }

    /// Mount-side/internal directory creation that must not bump `contentVersion` (compile outputs
    /// only publish non-source links).
    private @NotNull VfsEntrySnapshot.DirectoryEntrySnapshot createDirectoryInternal(@NotNull VirtualPath path) {
        if (path.isRoot()) {
            return root.snapshot(path);
        }
        var parent = requireParentDirectory(path, true);
        var existing = parent.child(path.name());
        if (existing == null) {
            var created = new DirectoryNode();
            parent.putChild(path.name(), created);
            return created.snapshot(path);
        }
        return switch (existing) {
            case DirectoryNode directoryNode -> directoryNode.snapshot(path);
            case FileNode _, LinkNode _ ->
                    throw typeMismatch(path.text(), nodeLabel(existing), VfsEntrySnapshot.Kind.DIRECTORY);
        };
    }

    /// `putFile(...)` owns the "mkdir -p parent directories" behavior: missing parents are
    /// created implicitly instead of requiring explicit `createDirectory(...)` calls.
    synchronized @NotNull VfsEntrySnapshot.FileEntrySnapshot putFile(
            @NotNull VirtualPath path,
            @NotNull String content
    ) {
        return putFile(path, content, null);
    }

    /// `displayPath` labels snapshots and diagnostics without changing the file's VFS identity.
    /// A `res://` file label also supplies resource metadata and the directory for relative
    /// `@icon` paths, so changing just the label can change the compiled result.
    synchronized @NotNull VfsEntrySnapshot.FileEntrySnapshot putFile(
            @NotNull VirtualPath path,
            @NotNull String content,
            @Nullable String displayPath
    ) {
        return putFile(path, content, displayPath, null);
    }

    /// `absolutePath` is an optional host-absolute source path (compile-time class
    /// metadata `source_path`); like `displayPath`, a re-put without it preserves the value the
    /// file already has, and it stays absent entirely for callers that never provide one.
    synchronized @NotNull VfsEntrySnapshot.FileEntrySnapshot putFile(
            @NotNull VirtualPath path,
            @NotNull String content,
            @Nullable String displayPath,
            @Nullable String absolutePath
    ) {
        if (path.isRoot()) {
            throw new IllegalArgumentException("path '/' cannot be used as a file path");
        }
        Objects.requireNonNull(content, "content must not be null");
        // Validate the caller-facing paths before creating missing parents: a failed write must
        // not leave mutated parent directories behind at an unchanged content version.
        var normalizedDisplayPath = displayPath == null ? null : normalizeDisplayPath(displayPath);
        var normalizedAbsolutePath = absolutePath == null
                ? null : StringUtil.requireTrimmedNonBlank(absolutePath, "absolutePath");
        var parent = requireParentDirectory(path, true);
        var existing = parent.child(path.name());
        if (existing instanceof DirectoryNode) {
            throw typeMismatch(path.text(), "directory", VfsEntrySnapshot.Kind.FILE);
        }
        var fileNode = FileNode.fromContent(
                content,
                resolveDisplayPath(path, normalizedDisplayPath, existing),
                resolveAbsolutePath(normalizedAbsolutePath, existing),
                clock
        );
        contentVersion++;
        parent.putChild(path.name(), fileNode);
        return fileNode.snapshot(path);
    }

    synchronized @NotNull String readFile(@NotNull VirtualPath path) {
        var resolved = resolvePath(path, true, VfsEntrySnapshot.Kind.FILE);
        return switch (resolved.node()) {
            case FileNode fileNode -> fileNode.content();
            case DirectoryNode _ -> throw contentTypeMismatch(
                    path.text(),
                    "directory",
                    VfsEntrySnapshot.Kind.FILE,
                    resolved.finalLinkResolved()
            );
            case LinkNode linkNode -> throw typeMismatch(path.text(), nodeLabel(linkNode), VfsEntrySnapshot.Kind.FILE);
        };
    }

    /// `contentVersion` advances only after the link was actually created; a validation failure
    /// (root path, directory conflict, blank target) leaves the version untouched.
    synchronized @NotNull VfsEntrySnapshot.LinkEntrySnapshot createLink(
            @NotNull VirtualPath path,
            @NotNull VfsEntrySnapshot.LinkKind linkKind,
            @NotNull String target
    ) {
        var snapshot = createLinkInternal(path, linkKind, target);
        contentVersion++;
        return snapshot;
    }

    /// Mount-side link creation that must not bump `contentVersion` (compile outputs only publish
    /// non-source links).
    private @NotNull VfsEntrySnapshot.LinkEntrySnapshot createLinkInternal(
            @NotNull VirtualPath path,
            @NotNull VfsEntrySnapshot.LinkKind linkKind,
            @NotNull String target
    ) {
        if (path.isRoot()) {
            throw new IllegalArgumentException("path '/' cannot be used as a link path");
        }
        var normalizedKind = Objects.requireNonNull(linkKind, "linkKind must not be null");
        var normalizedTarget = Objects.requireNonNull(target, "target must not be null");
        // Validate the target syntax before creating missing parents; a failed creation must not
        // leave mutated parent directories behind at an unchanged content version.
        var linkNode = switch (normalizedKind) {
            case VIRTUAL -> LinkNode.virtual(VirtualPath.parse(normalizedTarget));
            case LOCAL -> LinkNode.local(StringUtil.requireTrimmedNonBlank(normalizedTarget, "target"));
        };
        // Place tentatively and inspect on the prospective tree: self-referencing links resolve to
        // a CYCLE broken link exactly as before, while a target that can never resolve fails the
        // whole creation and rolls back every trace (replaced leaf included).
        var lookup = requireParentDirectoryTracked(path, true);
        var parent = lookup.parent();
        var existing = parent.child(path.name());
        try {
            if (existing instanceof DirectoryNode) {
                throw typeMismatch(path.text(), "directory", VfsEntrySnapshot.Kind.LINK);
            }
            parent.putChild(path.name(), linkNode);
            try {
                return linkNode.snapshot(path, inspectLink(path, linkNode).brokenReason());
            } catch (RuntimeException exception) {
                if (existing == null) {
                    parent.removeChild(path.name());
                } else {
                    parent.putChild(path.name(), existing);
                }
                throw exception;
            }
        } catch (RuntimeException exception) {
            rollbackCreatedDirectories(lookup.created());
            throw exception;
        }
    }

    /// `contentVersion` advances only after the entry was actually removed; a failed delete (root
    /// path, missing path, non-empty directory) leaves the version untouched.
    synchronized @NotNull VfsEntrySnapshot deletePath(@NotNull VirtualPath path, boolean recursive) {
        var snapshot = deletePathInternal(path, recursive);
        contentVersion++;
        return snapshot;
    }

    /// Compiler-owned output cleanup must not bump `contentVersion`: managed output directories only
    /// ever contain non-source `LOCAL` links, so deleting them cannot change the analysis source
    /// set.
    private @NotNull VfsEntrySnapshot deletePathInternal(@NotNull VirtualPath path, boolean recursive) {
        if (path.isRoot()) {
            throw new IllegalArgumentException("path '/' cannot be deleted; delete the module instead");
        }
        var parent = requireParentDirectory(path, false);
        var existing = parent.child(path.name());
        if (existing == null) {
            throw pathNotFound(path.text());
        }
        if (!recursive && existing instanceof DirectoryNode directoryNode && directoryNode.hasChildren()) {
            throw new ApiDirectoryNotEmptyException(
                    "Directory '" + path.text() + "' in module '" + moduleId + "' is not empty; recursive delete required"
            );
        }
        var removedSnapshot = snapshotNode(path, existing);
        parent.removeChild(path.name());
        return removedSnapshot;
    }

    synchronized @NotNull List<VfsEntrySnapshot> listDirectory(@NotNull VirtualPath path) {
        var resolved = resolvePath(path, true, VfsEntrySnapshot.Kind.DIRECTORY);
        return switch (resolved.node()) {
            case DirectoryNode directoryNode -> snapshotChildren(path, directoryNode);
            case FileNode _ -> throw contentTypeMismatch(
                    path.text(),
                    "file",
                    VfsEntrySnapshot.Kind.DIRECTORY,
                    resolved.finalLinkResolved()
            );
            case LinkNode linkNode ->
                    throw typeMismatch(path.text(), nodeLabel(linkNode), VfsEntrySnapshot.Kind.DIRECTORY);
        };
    }

    synchronized @NotNull VfsEntrySnapshot readEntry(@NotNull VirtualPath path) {
        return snapshotNode(path, resolvePath(path, false, null).node());
    }

    synchronized @NotNull CompileOptions getCompileOptions() {
        return compileOptions;
    }

    /// Compile options are replaced as one immutable snapshot so later compile orchestration can
    /// freeze exactly one coherent configuration per module.
    synchronized @NotNull CompileOptions setCompileOptions(@NotNull CompileOptions compileOptions) {
        this.compileOptions = Objects.requireNonNull(compileOptions, "compileOptions must not be null");
        contentVersion++;
        return this.compileOptions;
    }

    synchronized @NotNull Map<String, String> getTopLevelCanonicalNameMap() {
        return topLevelCanonicalNameMap;
    }

    /// The API layer deliberately reuses the frontend public contract instead of re-implementing
    /// reserved-sequence and blank-entry checks under a second set of rules.
    synchronized @NotNull Map<String, String> setTopLevelCanonicalNameMap(@NotNull Map<String, String> topLevelCanonicalNameMap) {
        this.topLevelCanonicalNameMap = FrontendClassNameContract.freezeTopLevelCanonicalNameMap(Objects.requireNonNull(
                topLevelCanonicalNameMap,
                "topLevelCanonicalNameMap must not be null"
        ));
        contentVersion++;
        return this.topLevelCanonicalNameMap;
    }

    /// Compile orchestration and analysis both freeze against this snapshot, so this method captures
    /// the current (moduleGeneration, contentVersion) pair alongside all compile-facing inputs while
    /// the tree is still stable. Callers compare the pair to detect staleness across delete/recreate.
    synchronized @NotNull CompileRequest freezeCompileRequest() {
        var sourcesByFile = new IdentityHashMap<FileNode, SourceSnapshot>();
        CompileRequestFailure failure = null;
        try {
            collectCompileSources(ROOT_PATH, root, sourcesByFile, new ArrayDeque<>(), new LinkedHashSet<>());
        } catch (ApiBrokenLinkException | ApiLinkCycleException exception) {
            failure = new CompileRequestFailure(CompileResult.Outcome.SOURCE_COLLECTION_FAILED, exception.getMessage());
        }
        var sources = sourcesByFile.values().stream()
                .sorted(Comparator.comparing(SourceSnapshot::virtualPath))
                .toList();
        return new CompileRequest(
                moduleId,
                moduleName,
                moduleGeneration,
                contentVersion,
                compileOptions,
                topLevelCanonicalNameMap,
                sources,
                failure
        );
    }

    synchronized @Nullable CompileResult getLastCompileResult() {
        return lastCompileResult;
    }

    synchronized void setLastCompileResult(@NotNull CompileResult compileResult) {
        lastCompileResult = Objects.requireNonNull(compileResult, "compileResult must not be null");
    }

    /// Validate that the caller-selected mount root and compiler-owned subdirectories can later host
    /// generated outputs without mutating any existing published links yet.
    synchronized void validateOutputMountRoot(@NotNull String outputMountRoot) {
        var mountRoot = VirtualPath.parse(outputMountRoot);
        validateManagedOutputDirectories(mountRoot);
    }

    /// Once the compile has passed source collection, configuration, and frontend validation, the
    /// API can replace any previously published outputs before native build begins.
    ///
    /// Note: external `VIRTUAL` aliases pointing into the managed output directories observe a
    /// transient broken window between this cleanup and the later remount — an off-latch analysis
    /// freezing in between fails source collection at an unchanged `contentVersion`, which callers
    /// can detect via the version pair and retry.
    synchronized void prepareOutputPublication(@NotNull String outputMountRoot) {
        var currentRoot = VirtualPath.parse(outputMountRoot);
        clearManagedOutputDirectories(currentRoot, true);
        if (publishedOutputMountRoot != null && !publishedOutputMountRoot.equals(currentRoot)) {
            clearManagedOutputDirectories(publishedOutputMountRoot, false);
        }
        publishedOutputMountRoot = null;
    }

    /// Successful compiles publish their generated files and final artifacts back into the module
    /// VFS as `LOCAL` links so remote callers can inspect them without host-directory scans.
    synchronized @NotNull List<VfsEntrySnapshot.LinkEntrySnapshot> mountCompileOutputs(
            @NotNull String outputMountRoot,
            @NotNull List<Path> generatedFiles,
            @NotNull List<Path> artifacts
    ) {
        var mountRoot = VirtualPath.parse(outputMountRoot);
        createDirectoryInternal(mountRoot);
        var mountedLinks = new ArrayList<VfsEntrySnapshot.LinkEntrySnapshot>(generatedFiles.size() + artifacts.size());

        var generatedDir = mountRoot.child(GENERATED_OUTPUT_DIR);
        createDirectoryInternal(generatedDir);
        for (var generatedFile : generatedFiles) {
            mountedLinks.add(createLinkInternal(
                    generatedDir.child(generatedFile.getFileName().toString()),
                    VfsEntrySnapshot.LinkKind.LOCAL,
                    generatedFile.toString()
            ));
        }

        var artifactsDir = mountRoot.child(ARTIFACT_OUTPUT_DIR);
        createDirectoryInternal(artifactsDir);
        for (var artifact : artifacts.stream()
                .sorted(Comparator.comparing((Path path) -> path.getFileName().toString()).thenComparing(Path::toString))
                .toList()) {
            mountedLinks.add(createLinkInternal(
                    artifactsDir.child(artifact.getFileName().toString()),
                    VfsEntrySnapshot.LinkKind.LOCAL,
                    artifact.toString()
            ));
        }
        publishedOutputMountRoot = mountRoot;
        return List.copyOf(mountedLinks);
    }

    private @NotNull DirectoryNode requireParentDirectory(@NotNull VirtualPath path, boolean createMissing) {
        return requireParentDirectoryTracked(path, createMissing).parent();
    }

    /// Tracked variant that additionally reports every directory this call auto-created, so a
    /// failing write can roll the tree back to its exact prior shape (no mutation at an unchanged
    /// `contentVersion`).
    private @NotNull ParentLookup requireParentDirectoryTracked(@NotNull VirtualPath path, boolean createMissing) {
        var linkStack = new ArrayDeque<String>();
        var activeLinks = new LinkedHashSet<String>();
        var created = new ArrayList<CreatedChild>();
        var current = root;
        for (var i = 0; i < path.segments().size() - 1; i++) {
            var segment = path.segments().get(i);
            var existing = current.child(segment);
            if (existing == null) {
                if (!createMissing) {
                    throw pathNotFound(path.text());
                }
                var createdDirectory = new DirectoryNode();
                current.putChild(segment, createdDirectory);
                created.add(new CreatedChild(current, segment));
                current = createdDirectory;
                continue;
            }
            var currentPath = path.prefixText(i + 1);
            current = switch (existing) {
                case DirectoryNode directoryNode -> directoryNode;
                case FileNode _ -> throw typeMismatch(currentPath, "file", VfsEntrySnapshot.Kind.DIRECTORY);
                case LinkNode linkNode -> {
                    if (linkNode.linkKind() == VfsEntrySnapshot.LinkKind.LOCAL) {
                        throw typeMismatch(currentPath, nodeLabel(linkNode), VfsEntrySnapshot.Kind.DIRECTORY);
                    }
                    yield requireDirectoryTarget(currentPath, resolveLinkTarget(currentPath, linkNode, linkStack, activeLinks));
                }
            };
        }
        return new ParentLookup(current, List.copyOf(created));
    }

    /// One directory auto-created while materializing missing parents, recorded for rollback.
    private record CreatedChild(@NotNull DirectoryNode parent, @NotNull String name) {
    }

    private record ParentLookup(@NotNull DirectoryNode parent, @NotNull List<CreatedChild> created) {
    }

    /// Removes auto-created parent directories deepest-first; each holds only the next created
    /// entry (the leaf write is rolled back first), so this restores the exact prior tree.
    private static void rollbackCreatedDirectories(@NotNull List<CreatedChild> created) {
        for (var i = created.size() - 1; i >= 0; i--) {
            created.get(i).parent().removeChild(created.get(i).name());
        }
    }

    private @NotNull ResolvedNode resolvePath(
            @NotNull VirtualPath path,
            boolean followFinalLink,
            @Nullable VfsEntrySnapshot.Kind finalExpectedKind
    ) {
        return resolvePath(path, followFinalLink, finalExpectedKind, new ArrayDeque<>(), new LinkedHashSet<>());
    }

    private @NotNull ResolvedNode resolvePath(
            @NotNull VirtualPath path,
            boolean followFinalLink,
            @Nullable VfsEntrySnapshot.Kind finalExpectedKind,
            @NotNull ArrayDeque<String> linkStack,
            @NotNull LinkedHashSet<String> activeLinks
    ) {
        if (path.isRoot()) {
            return new ResolvedNode(root, false);
        }
        return resolveFromDirectory(root, path, 0, followFinalLink, finalExpectedKind, linkStack, activeLinks);
    }

    @SuppressWarnings("SameParameterValue")
    private @NotNull ResolvedNode resolveFromDirectory(
            @NotNull DirectoryNode directoryNode,
            @NotNull VirtualPath surfacePath,
            int startIndex,
            boolean followFinalLink,
            @Nullable VfsEntrySnapshot.Kind finalExpectedKind,
            @NotNull ArrayDeque<String> linkStack,
            @NotNull LinkedHashSet<String> activeLinks
    ) {
        var current = directoryNode;
        // Intermediate virtual links behave like directory aliases, while final-link following
        // stays opt-in so metadata APIs can still observe the link node itself.
        for (var i = startIndex; i < surfacePath.segments().size(); i++) {
            var segment = surfacePath.segments().get(i);
            var existing = current.child(segment);
            var currentPath = surfacePath.prefixText(i + 1);
            var isFinal = i == surfacePath.segments().size() - 1;
            if (existing == null) {
                throw pathNotFound(surfacePath.text());
            }
            switch (existing) {
                case DirectoryNode nestedDirectory -> {
                    if (isFinal) {
                        return new ResolvedNode(nestedDirectory, false);
                    }
                    current = nestedDirectory;
                }
                case FileNode fileNode -> {
                    if (isFinal) {
                        return new ResolvedNode(fileNode, false);
                    }
                    throw typeMismatch(currentPath, "file", VfsEntrySnapshot.Kind.DIRECTORY);
                }
                case LinkNode linkNode -> {
                    if (isFinal && !followFinalLink) {
                        return new ResolvedNode(linkNode, false);
                    }
                    if (linkNode.linkKind() == VfsEntrySnapshot.LinkKind.LOCAL) {
                        if (isFinal && finalExpectedKind == null) {
                            return new ResolvedNode(linkNode, false);
                        }
                        throw typeMismatch(
                                currentPath,
                                nodeLabel(linkNode),
                                isFinal ? Objects.requireNonNull(finalExpectedKind) : VfsEntrySnapshot.Kind.DIRECTORY
                        );
                    }
                    var resolvedTarget = resolveLinkTarget(currentPath, linkNode, linkStack, activeLinks);
                    if (isFinal) {
                        return new ResolvedNode(resolvedTarget.node(), true);
                    }
                    current = requireDirectoryTarget(currentPath, resolvedTarget);
                }
            }
        }
        throw new IllegalStateException("Failed to resolve path: " + surfacePath.text());
    }

    private @NotNull ResolvedNode resolveLinkTarget(
            @NotNull String surfaceLinkPath,
            @NotNull LinkNode linkNode,
            @NotNull ArrayDeque<String> linkStack,
            @NotNull LinkedHashSet<String> activeLinks
    ) {
        // Cycle detection is keyed by the surfaced link path so aliases such as `/src-link` and
        // `/other-link` can be reported exactly as the RPC caller observed them.
        if (!activeLinks.add(surfaceLinkPath)) {
            throw linkCycle(linkStack, surfaceLinkPath);
        }
        linkStack.addLast(surfaceLinkPath);
        try {
            return resolvePath(linkNode.requireVirtualTarget(), true, null, linkStack, activeLinks);
        } catch (ApiPathNotFoundException _) {
            throw brokenLink(surfaceLinkPath, linkNode.target());
        } finally {
            linkStack.removeLast();
            activeLinks.remove(surfaceLinkPath);
        }
    }

    private @NotNull DirectoryNode requireDirectoryTarget(
            @NotNull String surfacePath,
            @NotNull ResolvedNode resolvedTarget
    ) {
        return switch (resolvedTarget.node()) {
            case DirectoryNode directoryNode -> directoryNode;
            case FileNode _ -> throw resolvedTypeMismatch(surfacePath, "file", VfsEntrySnapshot.Kind.DIRECTORY);
            case LinkNode linkNode -> throw resolvedTypeMismatch(
                    surfacePath,
                    nodeLabel(linkNode),
                    VfsEntrySnapshot.Kind.DIRECTORY
            );
        };
    }

    private @NotNull List<VfsEntrySnapshot> snapshotChildren(
            @NotNull VirtualPath directoryPath,
            @NotNull DirectoryNode directoryNode
    ) {
        var entries = new ArrayList<VfsEntrySnapshot>(directoryNode.childCount());
        for (var childEntry : directoryNode.children()) {
            var childPath = directoryPath.child(childEntry.getKey());
            entries.add(snapshotNode(childPath, childEntry.getValue()));
        }
        return entries;
    }

    private @NotNull VfsEntrySnapshot snapshotNode(@NotNull VirtualPath path, @NotNull VfsNode node) {
        return switch (node) {
            case DirectoryNode directoryNode -> directoryNode.snapshot(path);
            case FileNode fileNode -> fileNode.snapshot(path);
            case LinkNode linkNode -> linkNode.snapshot(path, inspectLink(path, linkNode).brokenReason());
        };
    }

    private @NotNull LinkInspection inspectLink(@NotNull VirtualPath path, @NotNull LinkNode linkNode) {
        if (linkNode.linkKind() == VfsEntrySnapshot.LinkKind.LOCAL) {
            return new LinkInspection(null);
        }
        try {
            resolveLinkTarget(path.text(), linkNode, new ArrayDeque<>(), new LinkedHashSet<>());
            return new LinkInspection(null);
        } catch (ApiBrokenLinkException _) {
            return new LinkInspection(VfsEntrySnapshot.BrokenReason.MISSING_TARGET);
        } catch (ApiLinkCycleException _) {
            return new LinkInspection(VfsEntrySnapshot.BrokenReason.CYCLE);
        }
    }

    /// Virtual links participate in source discovery, but only surfaced `.gd`/`.gd3` files are
    /// compile sources. Duplicate surfaced aliases of the same backing file are collapsed so one
    /// file node cannot be compiled twice in a single module pass.
    private void collectCompileSources(
            @NotNull VirtualPath directoryPath,
            @NotNull DirectoryNode directoryNode,
            @NotNull IdentityHashMap<FileNode, SourceSnapshot> sourcesByFile,
            @NotNull ArrayDeque<String> linkStack,
            @NotNull LinkedHashSet<String> activeLinks
    ) {
        for (var childEntry : directoryNode.children()) {
            collectCompileEntry(
                    directoryPath.child(childEntry.getKey()),
                    childEntry.getValue(),
                    sourcesByFile,
                    linkStack,
                    activeLinks
            );
        }
    }

    private void collectCompileEntry(
            @NotNull VirtualPath surfacePath,
            @NotNull VfsNode node,
            @NotNull IdentityHashMap<FileNode, SourceSnapshot> sourcesByFile,
            @NotNull ArrayDeque<String> linkStack,
            @NotNull LinkedHashSet<String> activeLinks
    ) {
        switch (node) {
            case DirectoryNode directoryNode ->
                    collectCompileSources(surfacePath, directoryNode, sourcesByFile, linkStack, activeLinks);
            case FileNode fileNode -> rememberSource(surfacePath, fileNode, sourcesByFile);
            case LinkNode linkNode -> {
                if (linkNode.linkKind() == VfsEntrySnapshot.LinkKind.LOCAL) {
                    return;
                }
                var resolvedTarget = resolveLinkTarget(surfacePath.text(), linkNode, linkStack, activeLinks);
                switch (resolvedTarget.node()) {
                    case DirectoryNode directoryNode ->
                            collectCompileSources(surfacePath, directoryNode, sourcesByFile, linkStack, activeLinks);
                    case FileNode fileNode -> rememberSource(surfacePath, fileNode, sourcesByFile);
                    case LinkNode nestedLink -> throw new IllegalStateException(
                            "Virtual link '" + surfacePath.text() + "' unexpectedly resolved to link '" + nestedLink.target() + "'"
                    );
                }
            }
        }
    }

    private void rememberSource(
            @NotNull VirtualPath surfacePath,
            @NotNull FileNode fileNode,
            @NotNull IdentityHashMap<FileNode, SourceSnapshot> sourcesByFile
    ) {
        if (!isSourceFileName(surfacePath.name())) {
            return;
        }
        var candidate = new SourceSnapshot(
                surfacePath.text(),
                fileNode.displayPath(),
                logicalPathFor(surfacePath),
                fileNode.content(),
                fileNode.absolutePath()
        );
        var existing = sourcesByFile.get(fileNode);
        if (existing == null || candidate.virtualPath().compareTo(existing.virtualPath()) < 0) {
            sourcesByFile.put(fileNode, candidate);
        }
    }

    /// Compile sources carry a `.gd` or `.gd3` extension; every other file stays an ordinary
    /// module file. Same-basename pairs like `a.gd`/`a.gd3` are both collected here — a duplicate
    /// default class name is diagnosed by the frontend, not by the API layer.
    private static boolean isSourceFileName(@NotNull String fileName) {
        return fileName.endsWith(".gd") || fileName.endsWith(".gd3");
    }

    private @NotNull String resolveDisplayPath(
            @NotNull VirtualPath surfacePath,
            @Nullable String displayPath,
            @Nullable VfsNode existingNode
    ) {
        if (displayPath != null) {
            return normalizeDisplayPath(displayPath);
        }
        return existingNode instanceof FileNode fileNode ? fileNode.displayPath() : surfacePath.text();
    }

    /// Mirrors the displayPath retention rule: a re-put without `absolutePath` keeps the stored
    /// value instead of dropping provenance the earlier upload established.
    private @Nullable String resolveAbsolutePath(
            @Nullable String absolutePath,
            @Nullable VfsNode existingNode
    ) {
        if (absolutePath != null) {
            return StringUtil.requireTrimmedNonBlank(absolutePath, "absolutePath");
        }
        return existingNode instanceof FileNode fileNode ? fileNode.absolutePath() : null;
    }

    /// Compiler-facing paths are internal anchors only. They stay detached from caller-facing
    /// `displayPath` strings so labels such as `res://player.gd` never need to masquerade as a
    /// host-native `Path`.
    private @NotNull Path logicalPathFor(@NotNull VirtualPath sourcePath) {
        return Path.of("vfs", moduleId).resolve(sourcePath.text().substring(1));
    }

    private @NotNull String normalizeDisplayPath(@NotNull String displayPath) {
        return StringUtil.requireTrimmedNonBlank(displayPath, "displayPath");
    }

    private void validateManagedOutputDirectories(@NotNull VirtualPath mountRoot) {
        resolveExistingOutputDirectory(mountRoot, true);
        resolveExistingOutputDirectory(mountRoot.child(GENERATED_OUTPUT_DIR), true);
        resolveExistingOutputDirectory(mountRoot.child(ARTIFACT_OUTPUT_DIR), true);
    }

    private void clearManagedOutputDirectories(@NotNull VirtualPath mountRoot, boolean strict) {
        var rootDirectory = resolveExistingOutputDirectory(mountRoot, strict);
        if (rootDirectory == null) {
            return;
        }
        deleteManagedOutputDirectory(mountRoot.child(GENERATED_OUTPUT_DIR), strict);
        deleteManagedOutputDirectory(mountRoot.child(ARTIFACT_OUTPUT_DIR), strict);
        if (!mountRoot.isRoot() && !rootDirectory.hasChildren()) {
            deletePathInternal(mountRoot, false);
        }
    }

    private void deleteManagedOutputDirectory(@NotNull VirtualPath directoryPath, boolean strict) {
        var existing = resolveExistingOutputNode(directoryPath);
        if (existing == null) {
            return;
        }
        switch (existing) {
            case DirectoryNode directoryNode -> {
                requireNoSourcesUnderManagedOutput(directoryPath, directoryNode);
                deletePathInternal(directoryPath, true);
            }
            case FileNode _, LinkNode _ -> {
                if (strict) {
                    throw typeMismatch(directoryPath.text(), nodeLabel(existing), VfsEntrySnapshot.Kind.DIRECTORY);
                }
            }
        }
    }

    /// Managed output cleanup deliberately skips the `contentVersion` bump, which is only sound
    /// while those directories cannot contribute to the analysis source set. A `.gd`/`.gd3` entry
    /// underneath means a caller mounted sources into the compiler-owned output area; fail loudly
    /// instead of silently deleting sources at an unchanged version.
    private void requireNoSourcesUnderManagedOutput(@NotNull VirtualPath directoryPath, @NotNull DirectoryNode directoryNode) {
        for (var childEntry : directoryNode.children()) {
            var childNode = childEntry.getValue();
            if (childNode instanceof DirectoryNode childDirectory) {
                requireNoSourcesUnderManagedOutput(directoryPath.child(childEntry.getKey()), childDirectory);
            } else if (isSourceFileName(childEntry.getKey())) {
                throw new IllegalArgumentException(
                        "Managed output directory '" + directoryPath.text() + "' in module '" + moduleId
                                + "' contains source entry '" + childEntry.getKey()
                                + "'; managed output directories are compiler-owned and must not host sources"
                );
            }
        }
    }

    private @Nullable DirectoryNode resolveExistingOutputDirectory(@NotNull VirtualPath path, boolean strict) {
        var existing = resolveExistingOutputNode(path);
        if (existing == null) {
            return null;
        }
        return switch (existing) {
            case DirectoryNode directoryNode -> directoryNode;
            case FileNode _, LinkNode _ -> {
                if (strict) {
                    throw typeMismatch(path.text(), nodeLabel(existing), VfsEntrySnapshot.Kind.DIRECTORY);
                }
                yield null;
            }
        };
    }

    private @Nullable VfsNode resolveExistingOutputNode(@NotNull VirtualPath path) {
        try {
            return resolvePath(path, false, null).node();
        } catch (ApiPathNotFoundException _) {
            return null;
        }
    }

    private @NotNull ApiPathNotFoundException pathNotFound(@NotNull String pathText) {
        return new ApiPathNotFoundException("Path '" + pathText + "' does not exist in module '" + moduleId + "'");
    }

    private @NotNull ApiBrokenLinkException brokenLink(@NotNull String pathText, @NotNull String targetText) {
        return new ApiBrokenLinkException(
                "Virtual link '" + pathText + "' in module '" + moduleId + "' points to missing path '" + targetText + "'"
        );
    }

    private @NotNull ApiLinkCycleException linkCycle(
            @NotNull ArrayDeque<String> linkStack,
            @NotNull String repeatedPath
    ) {
        var stackView = new ArrayList<>(linkStack);
        var cycleStart = stackView.indexOf(repeatedPath);
        if (cycleStart < 0) {
            cycleStart = 0;
        }
        var cycle = new ArrayList<>(stackView.subList(cycleStart, stackView.size()));
        cycle.add(repeatedPath);
        return new ApiLinkCycleException(
                "Virtual link cycle detected in module '" + moduleId + "': " + String.join(" -> ", cycle)
        );
    }

    private @NotNull ApiEntryTypeMismatchException typeMismatch(
            @NotNull String pathText,
            @NotNull String actualLabel,
            @NotNull VfsEntrySnapshot.Kind expectedKind
    ) {
        return new ApiEntryTypeMismatchException(
                "Path '" + pathText + "' in module '" + moduleId + "' is a "
                        + actualLabel
                        + ", not a "
                        + kindLabel(expectedKind)
        );
    }

    private @NotNull ApiEntryTypeMismatchException contentTypeMismatch(
            @NotNull String pathText,
            @NotNull String actualLabel,
            @NotNull VfsEntrySnapshot.Kind expectedKind,
            boolean resolvedThroughFinalLink
    ) {
        return resolvedThroughFinalLink
                ? resolvedTypeMismatch(pathText, actualLabel, expectedKind)
                : typeMismatch(pathText, actualLabel, expectedKind);
    }

    private @NotNull ApiEntryTypeMismatchException resolvedTypeMismatch(
            @NotNull String pathText,
            @NotNull String actualLabel,
            @NotNull VfsEntrySnapshot.Kind expectedKind
    ) {
        return new ApiEntryTypeMismatchException(
                "Path '" + pathText + "' in module '" + moduleId + "' resolves to a "
                        + actualLabel
                        + ", not a "
                        + kindLabel(expectedKind)
        );
    }

    private @NotNull String nodeLabel(@NotNull VfsNode node) {
        return switch (node) {
            case DirectoryNode _ -> "directory";
            case FileNode _ -> "file";
            case LinkNode linkNode -> switch (linkNode.linkKind()) {
                case VIRTUAL -> "virtual link";
                case LOCAL -> "local link";
            };
        };
    }

    private @NotNull String kindLabel(@NotNull VfsEntrySnapshot.Kind kind) {
        return switch (kind) {
            case DIRECTORY -> "directory";
            case FILE -> "file";
            case LINK -> "link";
        };
    }

    private record ResolvedNode(@NotNull VfsNode node, boolean finalLinkResolved) {
    }

    private record LinkInspection(@Nullable VfsEntrySnapshot.BrokenReason brokenReason) {
    }

    record CompileRequest(
            @NotNull String moduleId,
            @NotNull String moduleName,
            long moduleGeneration,
            long contentVersion,
            @NotNull CompileOptions compileOptions,
            @NotNull Map<String, String> topLevelCanonicalNameMap,
            @NotNull List<SourceSnapshot> sourceSnapshots,
            @Nullable CompileRequestFailure failure
    ) {
        CompileRequest {
            Objects.requireNonNull(moduleId, "moduleId must not be null");
            Objects.requireNonNull(moduleName, "moduleName must not be null");
            Objects.requireNonNull(compileOptions, "compileOptions must not be null");
            topLevelCanonicalNameMap = Collections.unmodifiableMap(new LinkedHashMap<>(Objects.requireNonNull(
                    topLevelCanonicalNameMap,
                    "topLevelCanonicalNameMap must not be null"
            )));
            sourceSnapshots = List.copyOf(Objects.requireNonNull(sourceSnapshots, "sourceSnapshots must not be null"));
        }
    }

    record SourceSnapshot(
            @NotNull String virtualPath,
            @NotNull String displayPath,
            @NotNull Path logicalPath,
            @NotNull String source,
            @Nullable String absolutePath
    ) {
        SourceSnapshot {
            virtualPath = VirtualPath.parse(virtualPath).text();
            displayPath = StringUtil.requireTrimmedNonBlank(displayPath, "displayPath");
            Objects.requireNonNull(logicalPath, "logicalPath must not be null");
            Objects.requireNonNull(source, "source must not be null");
        }
    }

    record CompileRequestFailure(
            @NotNull CompileResult.Outcome outcome,
            @NotNull String message
    ) {
        CompileRequestFailure {
            Objects.requireNonNull(outcome, "outcome must not be null");
            message = StringUtil.requireTrimmedNonBlank(message, "message");
        }
    }
}
