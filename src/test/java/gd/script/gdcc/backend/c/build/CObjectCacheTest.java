package gd.script.gdcc.backend.c.build;

import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/// Anchors [CObjectCache] without any native work: the key changes when any single input is
/// perturbed and is stable for identical inputs (both directions pinned, so a dropped key input
/// fails a test), and the publish/hit/evict semantics guarantee that only complete entries are
/// ever consumed.
class CObjectCacheTest {

    private static final String BUNDLE_VERSION = "bundleFormat=1\ntinyccCommit=abc\nplatform=linux-x86_64\n";

    private static @NotNull Path writeTu(@NotNull Path dir, @NotNull String content) throws IOException {
        Files.createDirectories(dir);
        return Files.writeString(dir.resolve("a.c"), content);
    }

    private static @NotNull Path writeIncludeTree(@NotNull Path root) throws IOException {
        Files.createDirectories(root.resolve("gdcc"));
        Files.writeString(root.resolve("gdcc/helper.h"), "#define GDCC_HELPER 1\n");
        return root;
    }

    private static @NotNull List<String> includeHashes(@NotNull List<Path> includeDirs) throws IOException {
        return CObjectCache.hashIncludeTrees(includeDirs);
    }

    @Test
    void tinyCcKeepsExistingV2Entries() throws IOException {
        Assumptions.assumeTrue(File.separatorChar == '/');
        // Pins the v2 key format so existing TinyCC entries stay valid. The absolute path itself is part of the key.
        assertEquals("ad69d6adff086971497cd9e18fab49b9", CObjectCache.TINY_CC.requireKey(
                Path.of("/gdcc-cache-fixture/a.c"), "int a;".getBytes(StandardCharsets.UTF_8),
                List.of(Path.of("/gdcc-cache-fixture/inc")), List.of("tree"), "abc\n", TargetPlatform.LINUX_X86_64));
    }

    @Test
    void clangKeysIncludeArgumentBoundariesOrderFormatAndCompilerVersion(@TempDir Path root) throws IOException {
        var tu = root.resolve("a.c");
        var flags = List.of("-O0", "-g");
        var key = clangKey(tu, flags, false, "1");
        assertNotEquals(key, clangKey(tu, flags, false, "2"));
        assertNotEquals(key, clangKey(tu, flags, true, "1"));
        assertNotEquals(key, clangKey(tu, List.of("-g", "-O0"), false, "1"));
        assertNotEquals(key, clangKey(tu, List.of("-O0 -g"), false, "1"));
        assertNotEquals(key, clangKey(tu, List.of("-O2", "-g"), false, "1"));
    }

    private static String clangKey(Path tu, List<String> flags, boolean bitcode, String version) throws IOException {
        return CObjectCache.justClang(flags, bitcode).requireKey(tu, new byte[]{1}, List.of(), List.of(), version,
                TargetPlatform.LINUX_X86_64);
    }

    @Test
    void emptyEntriesNeverReachTheLinker(@TempDir Path root) throws IOException {
        for (var cache : List.of(CObjectCache.TINY_CC, CObjectCache.justClang(List.of("-O0"), false))) {
            var temp = cache.newTempObjectPath(root, "test");
            assertThrows(IOException.class, () -> cache.publish(root, "test", temp));
            Files.createFile(cache.finalPath(root, "test"));
            assertNull(cache.findHit(root, "test"));
        }
    }

    @Test
    void sameInputsProduceTheSameKey(@TempDir Path tempDir) throws IOException {
        var includeDir = writeIncludeTree(tempDir.resolve("inc"));
        var tu = writeTu(tempDir, "int a(void) { return 1; }\n");
        var content = Files.readAllBytes(tu);

        var first = CObjectCache.TINY_CC.requireKey(tu, content, List.of(includeDir), includeHashes(List.of(includeDir)), BUNDLE_VERSION, TargetPlatform.LINUX_X86_64);
        var second = CObjectCache.TINY_CC.requireKey(tu, content, List.of(includeDir), includeHashes(List.of(includeDir)), BUNDLE_VERSION, TargetPlatform.LINUX_X86_64);

        assertEquals(first, second);
        assertTrue(first.matches("[0-9a-f]{32}"), "the key is a 16-byte truncated SHA-256 hex: " + first);
    }

    @Test
    void tuContentChangeChangesTheKey(@TempDir Path tempDir) throws IOException {
        var includeDir = writeIncludeTree(tempDir.resolve("inc"));
        var tu = writeTu(tempDir, "int a(void) { return 1; }\n");
        var before = CObjectCache.TINY_CC.requireKey(tu, Files.readAllBytes(tu), List.of(includeDir), includeHashes(List.of(includeDir)), BUNDLE_VERSION, TargetPlatform.LINUX_X86_64);

        Files.writeString(tu, "int a(void) { return 2; }\n");
        var after = CObjectCache.TINY_CC.requireKey(tu, Files.readAllBytes(tu), List.of(includeDir), includeHashes(List.of(includeDir)), BUNDLE_VERSION, TargetPlatform.LINUX_X86_64);

        assertNotEquals(before, after);
    }

    @Test
    void tuPathChangeChangesTheKeyEvenForIdenticalContent(@TempDir Path tempDir) throws IOException {
        var includeDir = writeIncludeTree(tempDir.resolve("inc"));
        var content = "int a(void) { return 1; }\n".getBytes(StandardCharsets.UTF_8);
        var tuA = writeTu(tempDir.resolve("project-a"), new String(content, StandardCharsets.UTF_8));
        var tuB = writeTu(tempDir.resolve("project-b"), new String(content, StandardCharsets.UTF_8));

        // STT_FILE/__FILE__ bake the TU path into the object, so identical sources in different
        // directories must never share an entry.
        assertNotEquals(
                CObjectCache.TINY_CC.requireKey(tuA, content, List.of(includeDir), includeHashes(List.of(includeDir)), BUNDLE_VERSION, TargetPlatform.LINUX_X86_64),
                CObjectCache.TINY_CC.requireKey(tuB, content, List.of(includeDir), includeHashes(List.of(includeDir)), BUNDLE_VERSION, TargetPlatform.LINUX_X86_64));
    }

    @Test
    void bundleVersionChangeChangesTheKey(@TempDir Path tempDir) throws IOException {
        var includeDir = writeIncludeTree(tempDir.resolve("inc"));
        var tu = writeTu(tempDir, "int a(void) { return 1; }\n");
        var content = Files.readAllBytes(tu);

        var before = CObjectCache.TINY_CC.requireKey(tu, content, List.of(includeDir), includeHashes(List.of(includeDir)), BUNDLE_VERSION, TargetPlatform.LINUX_X86_64);
        var after = CObjectCache.TINY_CC.requireKey(tu, content, List.of(includeDir), includeHashes(List.of(includeDir)),
                BUNDLE_VERSION.replace("abc", "def"), TargetPlatform.LINUX_X86_64);

        assertNotEquals(before, after);
    }

    @Test
    void targetPlatformChangeChangesTheKey(@TempDir Path tempDir) throws IOException {
        var includeDir = writeIncludeTree(tempDir.resolve("inc"));
        var tu = writeTu(tempDir, "int a(void) { return 1; }\n");
        var content = Files.readAllBytes(tu);

        var linux = CObjectCache.TINY_CC.requireKey(tu, content, List.of(includeDir), includeHashes(List.of(includeDir)), BUNDLE_VERSION, TargetPlatform.LINUX_X86_64);
        var windows = CObjectCache.TINY_CC.requireKey(tu, content, List.of(includeDir), includeHashes(List.of(includeDir)), BUNDLE_VERSION, TargetPlatform.WINDOWS_X86_64);

        assertNotEquals(linux, windows);
    }

    @Test
    void includeTreeContentChangeChangesTheKey(@TempDir Path tempDir) throws IOException {
        var includeDir = writeIncludeTree(tempDir.resolve("inc"));
        var tu = writeTu(tempDir, "int a(void) { return 1; }\n");
        var content = Files.readAllBytes(tu);
        var before = CObjectCache.TINY_CC.requireKey(tu, content, List.of(includeDir), includeHashes(List.of(includeDir)), BUNDLE_VERSION, TargetPlatform.LINUX_X86_64);

        Files.writeString(includeDir.resolve("gdcc/helper.h"), "#define GDCC_HELPER 2\n");
        var after = CObjectCache.TINY_CC.requireKey(tu, content, List.of(includeDir), includeHashes(List.of(includeDir)), BUNDLE_VERSION, TargetPlatform.LINUX_X86_64);

        assertNotEquals(before, after);
    }

    @Test
    void includeDirectoryOrderChangeChangesTheKey(@TempDir Path tempDir) throws IOException {
        var includeA = writeIncludeTree(tempDir.resolve("inc_a"));
        var includeB = writeIncludeTree(tempDir.resolve("inc_b"));
        var tu = writeTu(tempDir, "int a(void) { return 1; }\n");
        var content = Files.readAllBytes(tu);

        // `-I` order is semantic: swapping two directories that carry a same-named header must
        // change the key.
        assertNotEquals(
                CObjectCache.TINY_CC.requireKey(tu, content, List.of(includeA, includeB), includeHashes(List.of(includeA, includeB)), BUNDLE_VERSION, TargetPlatform.LINUX_X86_64),
                CObjectCache.TINY_CC.requireKey(tu, content, List.of(includeB, includeA), includeHashes(List.of(includeB, includeA)), BUNDLE_VERSION, TargetPlatform.LINUX_X86_64));
    }

    @Test
    void includeRootPathChangeChangesTheKeyEvenForIdenticalTrees(@TempDir Path tempDir) throws IOException {
        var includeA = writeIncludeTree(tempDir.resolve("root-a"));
        var includeB = writeIncludeTree(tempDir.resolve("root-b"));
        var tu = writeTu(tempDir, "int a(void) { return 1; }\n");
        var content = Files.readAllBytes(tu);

        assertNotEquals(
                CObjectCache.TINY_CC.requireKey(tu, content, List.of(includeA), includeHashes(List.of(includeA)), BUNDLE_VERSION, TargetPlatform.LINUX_X86_64),
                CObjectCache.TINY_CC.requireKey(tu, content, List.of(includeB), includeHashes(List.of(includeB)), BUNDLE_VERSION, TargetPlatform.LINUX_X86_64));
    }

    @Test
    void publishMakesTheEntryHittableAndEvictRemovesIt(@TempDir Path tempDir) throws IOException {
        var cacheRoot = tempDir.resolve("cache");
        var temp = CObjectCache.TINY_CC.newTempObjectPath(cacheRoot, "k1");
        Files.writeString(temp, "object bytes");

        assertNull(CObjectCache.TINY_CC.findHit(cacheRoot, "k1"), "a temp file must never count as a hit");
        var published = CObjectCache.TINY_CC.publish(cacheRoot, "k1", temp);
        assertEquals(CObjectCache.TINY_CC.finalPath(cacheRoot, "k1"), published);
        assertEquals(published, CObjectCache.TINY_CC.findHit(cacheRoot, "k1"));
        assertEquals("object bytes", Files.readString(published));

        CObjectCache.TINY_CC.evict(cacheRoot, "k1");
        assertNull(CObjectCache.TINY_CC.findHit(cacheRoot, "k1"), "an evicted entry must miss");
        CObjectCache.TINY_CC.evict(cacheRoot, "k1");
        assertNull(CObjectCache.TINY_CC.findHit(cacheRoot, "k1"), "evicting an absent entry is a no-op");
    }

    @Test
    void publishReplacesASameKeyEntryLastWriterWins(@TempDir Path tempDir) throws IOException {
        var cacheRoot = tempDir.resolve("cache");
        var firstTemp = CObjectCache.TINY_CC.newTempObjectPath(cacheRoot, "k1");
        Files.writeString(firstTemp, "first");
        CObjectCache.TINY_CC.publish(cacheRoot, "k1", firstTemp);

        var secondTemp = CObjectCache.TINY_CC.newTempObjectPath(cacheRoot, "k1");
        Files.writeString(secondTemp, "second");
        var published = CObjectCache.TINY_CC.publish(cacheRoot, "k1", secondTemp);

        // Concurrent same-key writers race atomically; the entry must end up complete, never
        // a half-written mix.
        assertEquals("second", Files.readString(published));
    }

    @Test
    void hitRequiresARegularFile(@TempDir Path tempDir) throws IOException {
        var cacheRoot = tempDir.resolve("cache");
        // A directory squatting on the entry name is not consumable.
        Files.createDirectories(CObjectCache.TINY_CC.finalPath(cacheRoot, "k1"));

        assertNull(CObjectCache.TINY_CC.findHit(cacheRoot, "k1"));
    }

    @Test
    void hitOnAMissingCacheRootIsAPlainMiss(@TempDir Path tempDir) {
        assertNull(CObjectCache.TINY_CC.findHit(tempDir.resolve("never-created"), "k1"));
    }

    @Test
    void tempObjectNameEndsInDotOAndNeverEqualsTheFinalPath(@TempDir Path tempDir) throws IOException {
        var cacheRoot = tempDir.resolve("cache");
        var temp = CObjectCache.TINY_CC.newTempObjectPath(cacheRoot, "k1");

        assertTrue(temp.getFileName().toString().endsWith(".o"),
                "the temp name keeps the .o extension so the linker classifies it as an object: " + temp);
        assertTrue(temp.getFileName().toString().startsWith("k1.tmp-"), () -> "temp name shape: " + temp);
        assertNotEquals(CObjectCache.TINY_CC.finalPath(cacheRoot, "k1"), temp);
        assertEquals(CObjectCache.TINY_CC.objectDirectory(cacheRoot), temp.getParent(),
                "temp and final paths share a directory, guaranteeing the same filesystem for the atomic move");
    }

    @Test
    void tuAdjacentHeaderChangeChangesTheKey(@TempDir Path tempDir) throws IOException {
        var includeDir = writeIncludeTree(tempDir.resolve("inc"));
        var tu = writeTu(tempDir, "#include \"local.h\"\nint a(void) { return LOCAL; }\n");
        Files.writeString(tempDir.resolve("local.h"), "#define LOCAL 1\n");
        var content = Files.readAllBytes(tu);
        var before = CObjectCache.TINY_CC.requireKey(tu, content, List.of(includeDir), includeHashes(List.of(includeDir)), BUNDLE_VERSION, TargetPlatform.LINUX_X86_64);

        // Quote-includes resolve next to the TU: the header is a real compilation input even
        // though it never appears in includeDirs.
        Files.writeString(tempDir.resolve("local.h"), "#define LOCAL 2\n");
        assertNotEquals(before, CObjectCache.TINY_CC.requireKey(tu, content, List.of(includeDir), includeHashes(List.of(includeDir)), BUNDLE_VERSION, TargetPlatform.LINUX_X86_64),
                "editing a TU-adjacent header must change the key");

        var restored = CObjectCache.TINY_CC.requireKey(tu, content, List.of(includeDir), includeHashes(List.of(includeDir)), BUNDLE_VERSION, TargetPlatform.LINUX_X86_64);
        Files.writeString(tempDir.resolve("extra.h"), "#define EXTRA 1\n");
        assertNotEquals(restored, CObjectCache.TINY_CC.requireKey(tu, content, List.of(includeDir), includeHashes(List.of(includeDir)), BUNDLE_VERSION, TargetPlatform.LINUX_X86_64),
                "adding a TU-adjacent header must change the key");
    }

    @Test
    void nonHeaderFilesNextToTheTuDoNotEnterTheKey(@TempDir Path tempDir) throws IOException {
        var includeDir = writeIncludeTree(tempDir.resolve("inc"));
        var tu = writeTu(tempDir, "int a(void) { return 1; }\n");
        var content = Files.readAllBytes(tu);
        var before = CObjectCache.TINY_CC.requireKey(tu, content, List.of(includeDir), includeHashes(List.of(includeDir)), BUNDLE_VERSION, TargetPlatform.LINUX_X86_64);

        // The project directory also carries the shared-library artifact and build metadata;
        // hashing non-headers would make every round self-invalidating.
        Files.writeString(tempDir.resolve("notes.txt"), "build notes\n");
        assertEquals(before, CObjectCache.TINY_CC.requireKey(tu, content, List.of(includeDir), includeHashes(List.of(includeDir)), BUNDLE_VERSION, TargetPlatform.LINUX_X86_64));
    }

    @Test
    void directorySymlinkInTheIncludeTreeIsRejected(@TempDir Path tempDir) throws IOException {
        var includeDir = writeIncludeTree(tempDir.resolve("inc"));
        var linkTarget = Files.createDirectories(tempDir.resolve("external"));
        Files.writeString(linkTarget.resolve("config.h"), "#define X 1\n");
        try {
            Files.createSymbolicLink(includeDir.resolve("vendor"), linkTarget);
        } catch (UnsupportedOperationException | IOException | SecurityException e) {
            Assumptions.abort("symlinks unavailable here: " + e);
            return;
        }
        var tu = writeTu(tempDir, "int a(void) { return 1; }\n");

        // The native include search would follow the link into content the hash cannot see.
        assertThrows(IOException.class, () ->
                CObjectCache.TINY_CC.requireKey(tu, Files.readAllBytes(tu), List.of(includeDir), includeHashes(List.of(includeDir)), BUNDLE_VERSION, TargetPlatform.LINUX_X86_64));
    }

    @Test
    void publishToADirectoryPlaceholderFails(@TempDir Path tempDir) throws IOException {
        var cacheRoot = tempDir.resolve("cache");
        Files.createDirectories(CObjectCache.TINY_CC.finalPath(cacheRoot, "k1").resolve("child"));
        var temp = CObjectCache.TINY_CC.newTempObjectPath(cacheRoot, "k1");
        Files.writeString(temp, "object bytes");

        assertThrows(IOException.class,
                () -> CObjectCache.TINY_CC.publish(cacheRoot, "k1", temp),
                "a squatted final path must fail the atomic move — never a silent overwrite");
    }

    @Test
    void entriesLiveUnderTheSharedResolverCacheRoot(@TempDir Path tempDir) throws IOException {
        var projectDir = tempDir.resolve("workspace/project-a");
        Files.createDirectories(projectDir);
        var envCache = tempDir.resolve("env-cache");

        var cacheRoot = CCompilerCacheRoot.resolve(projectDir, Map.of(CCompilerCacheRoot.SHARED_CACHE_ENV, envCache.toString()));

        assertEquals(envCache.toAbsolutePath().normalize().resolve(CObjectCache.TINY_CC.directoryName()),
                CObjectCache.TINY_CC.objectDirectory(cacheRoot));
    }
}
