package gd.script.gdcc.hir;

import gd.script.gdcc.exception.InvalidHirFunctionException;
import gd.script.gdcc.exception.InvalidHirModuleException;
import gd.script.gdcc.insn.HirDef;
import gd.script.gdcc.insn.HirFunctionDomain.BlockId;
import gd.script.gdcc.insn.HirFunctionDomain.ValueId;
import gd.script.gdcc.insn.HirInstruction;
import gd.script.gdcc.insn.HirTerminator;
import gd.script.gdcc.insn.Phase.Hir;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Function;

/// Collects module declarations and publishes them only after linking and body validation.
///
/// Callers serialize operations on this builder and keep shared types and external facts stable.
public final class HirModuleBuilder {
    private final String name;
    private final List<HirClass> classes = new ArrayList<>();
    private final List<BodyAuthor> bodyAuthors = new ArrayList<>();
    private boolean completing;

    public HirModuleBuilder(@NotNull String name) {
        this.name = name;
    }

    public void addClass(@NotNull HirClass declaration) {
        checkNotCompleting();
        classes.add(Objects.requireNonNull(declaration, "declaration"));
    }

    /// Supplies the body for a concrete declaration without a caller-provided body.
    /// The author is called during completion and its editor expires when the call ends.
    public void defineBody(@NotNull String ownerName, @NotNull String functionName,
                           @NotNull Consumer<BodyEditor> author) {
        checkNotCompleting();
        bodyAuthors.add(new BodyAuthor(new BodyKey(ownerName, functionName), Objects.requireNonNull(author, "author")));
    }

    /// Links declarations and validates every body against the same module facts.
    /// Caller-provided bodies must already be frozen and remain the same objects.
    public @NotNull HirModule finish(@NotNull HirInstructionFacts external) {
        checkNotCompleting();
        Objects.requireNonNull(external, "external");
        completing = true;
        try {
            var declarations = List.copyOf(classes);
            var authors = collectAuthors(name, bodyAuthors);
            return withValidatedBodies(name, declarations, authors, external, verified -> new HirModule(name, verified));
        } finally {
            completing = false;
        }
    }

    static <T> T readValidated(HirModule module, HirInstructionFacts external,
                               Function<? super HirModule, ? extends T> consumer) {
        return withValidatedBodies(module.name(), module.classes(), Map.of(), external, _ -> consumer.apply(module));
    }

    private void checkNotCompleting() {
        if (completing) {
            throw new IllegalStateException("HIR module completion is already in progress");
        }
    }

    private static Map<BodyKey, Consumer<BodyEditor>> collectAuthors(String name, List<BodyAuthor> bodyAuthors) {
        var authors = new LinkedHashMap<BodyKey, Consumer<BodyEditor>>();
        for (var author : bodyAuthors) {
            if (authors.putIfAbsent(author.key(), author.write()) != null) {
                throw new InvalidHirModuleException(author.key().position(name) + ": more than one body author");
            }
        }
        return authors;
    }

    private static <T> T withValidatedBodies(
            String name, List<HirClass> classes, Map<BodyKey, Consumer<BodyEditor>> authors,
            HirInstructionFacts external, Function<List<HirClass>, T> consumer
    ) {
        checkBodySources(name, classes, authors);
        var pinned = new ArrayList<HirFunction>();
        try {
            pinCallerBodies(name, classes, pinned);
            var facts = createModuleFacts(name, classes, external);
            HirModuleLinker.checkDeclarations(name, classes, facts);
            checkDistinctCallerBodies(name, classes);
            ArrayList<HirClass> boundClasses = null;
            for (var classIndex = 0; classIndex < classes.size(); classIndex++) {
                var owner = classes.get(classIndex);
                ArrayList<HirFunctionDecl> boundFunctions = null;
                for (var index = 0; index < owner.functions().size(); index++) {
                    var declaration = owner.functions().get(index);
                    var key = new BodyKey(owner.name(), declaration.name());
                    var bound = validateBody(key.position(name), declaration, authors.get(key), facts);
                    if (bound != declaration) {
                        if (boundFunctions == null) {
                            boundFunctions = new ArrayList<>(owner.functions());
                        }
                        boundFunctions.set(index, bound);
                    }
                }
                if (boundFunctions != null) {
                    if (boundClasses == null) {
                        boundClasses = new ArrayList<>(classes);
                    }
                    boundClasses.set(classIndex, owner.withFunctions(boundFunctions));
                }
            }
            return consumer.apply(boundClasses == null ? classes : boundClasses);
        } finally {
            for (var body : pinned.reversed()) {
                body.unpinAfterModuleValidation();
            }
        }
    }

    private static HirInstructionFacts createModuleFacts(
            String name, List<HirClass> classes, HirInstructionFacts external
    ) {
        try {
            return HirModuleInstructionFacts.create(classes, external);
        } catch (InvalidHirModuleException e) {
            throw new InvalidHirModuleException("Module '" + name + "': " + e.getMessage(), e);
        }
    }

    private static void checkBodySources(
            String name, List<HirClass> classes, Map<BodyKey, Consumer<BodyEditor>> authors
    ) {
        var unusedAuthors = new LinkedHashSet<>(authors.keySet());
        for (var owner : classes) {
            for (var declaration : owner.functions()) {
                var key = new BodyKey(owner.name(), declaration.name());
                var hasAuthor = authors.containsKey(key);
                var body = declaration.body();
                unusedAuthors.remove(key);
                if (declaration.isAbstract()) {
                    if (body != null || hasAuthor) {
                        throw new InvalidHirModuleException(key.position(name) + ": abstract function must not have a body");
                    }
                } else if (body != null && hasAuthor) {
                    throw new InvalidHirModuleException(key.position(name) + ": both a caller body and a body author were supplied");
                } else if (body == null && !hasAuthor) {
                    throw new InvalidHirModuleException(key.position(name) + ": concrete function must have a body");
                } else if (body != null && !body.isFrozen()) {
                    throw new InvalidHirModuleException(key.position(name) + ": caller-provided body must be frozen");
                }
            }
        }
        if (!unusedAuthors.isEmpty()) {
            var key = unusedAuthors.getFirst();
            throw new InvalidHirModuleException(key.position(name) + ": body author has no function declaration");
        }
    }

    private static void pinCallerBodies(String name, List<HirClass> classes, List<HirFunction> pinned) {
        var seen = Collections.newSetFromMap(new IdentityHashMap<HirFunction, Boolean>());
        for (var owner : classes) {
            for (var declaration : owner.functions()) {
                var body = declaration.body();
                if (body != null && seen.add(body)) {
                    try {
                        body.pinForModuleValidation();
                    } catch (IllegalStateException e) {
                        var position = new BodyKey(owner.name(), declaration.name()).position(name);
                        throw new InvalidHirModuleException(position + ": cannot pin caller-provided body: " + e.getMessage(), e);
                    }
                    pinned.add(body);
                }
            }
        }
    }

    private static void checkDistinctCallerBodies(String name, List<HirClass> classes) {
        var owners = new IdentityHashMap<HirFunction, BodyKey>();
        for (var owner : classes) {
            for (var declaration : owner.functions()) {
                var body = declaration.body();
                if (body != null) {
                    var key = new BodyKey(owner.name(), declaration.name());
                    var prior = owners.putIfAbsent(body, key);
                    if (prior != null) {
                        throw new InvalidHirModuleException(key.position(name) + ": caller-provided body is already used"
                                + " by class '" + prior.owner() + "', function '" + prior.function() + "'");
                    }
                }
            }
        }
    }

    private static HirFunctionDecl validateBody(
            String position, HirFunctionDecl declaration, @Nullable Consumer<BodyEditor> author,
            HirInstructionFacts facts
    ) {
        if (declaration.isAbstract()) {
            return declaration;
        }
        try {
            var callerBody = declaration.body();
            if (callerBody != null) {
                callerBody.validatePinnedForModule(facts);
                HirModuleLinker.checkBodySignature(position, declaration, callerBody);
                return declaration;
            }
            var body = authorBody(position, declaration, Objects.requireNonNull(author, "author"));
            body.freezeForModule(facts);
            HirModuleLinker.checkBodySignature(position, declaration, body);
            return declaration.withBody(body);
        } catch (InvalidHirFunctionException e) {
            throw new InvalidHirModuleException(position + ": " + e.getMessage(), e);
        }
    }

    private static HirFunction authorBody(String position, HirFunctionDecl declaration, Consumer<BodyEditor> author) {
        var builder = new HirFunctionBuilder(declaration.name(), declaration.bodySignature());
        var editor = new BodyEditor(builder);
        try {
            author.accept(editor);
        } catch (IllegalArgumentException | IllegalStateException e) {
            throw new InvalidHirModuleException(position + ": cannot author body: " + e.getMessage(), e);
        } finally {
            editor.close();
        }
        return builder.takeEditableFunction();
    }

    private record BodyKey(String owner, String function) {
        String position(String module) {
            return "Module '" + module + "', class '" + owner + "', function '" + function + "'";
        }
    }

    private record BodyAuthor(BodyKey key, Consumer<BodyEditor> write) {
    }

    /// The limited CFG write surface available while authoring a module-owned body.
    public static final class BodyEditor {
        private @Nullable HirFunctionBuilder builder;

        private BodyEditor(@NotNull HirFunctionBuilder builder) {
            this.builder = builder;
        }

        public @NotNull ValueId allocateValue() {
            return requireBuilder().allocateValue();
        }

        public @NotNull ValueId allocateValue(@NotNull String displayName) {
            return requireBuilder().allocateValue(displayName);
        }

        public @NotNull BlockId allocateBlock() {
            return requireBuilder().allocateBlock();
        }

        public @NotNull BlockId allocateBlock(@NotNull String displayName) {
            return requireBuilder().allocateBlock(displayName);
        }

        public void addBlock(@NotNull BlockId id, @NotNull List<HirDef> parameters) {
            requireBuilder().addBlock(id, parameters);
        }

        public void setEntryBlock(@NotNull BlockId id) {
            requireBuilder().setEntryBlock(id);
        }

        public void appendInstruction(@NotNull BlockId id, @NotNull HirInstruction<Hir> instruction) {
            requireBuilder().appendInstruction(id, instruction);
        }

        public void setTerminator(@NotNull BlockId id, @NotNull HirTerminator<Hir> terminator) {
            requireBuilder().setTerminator(id, terminator);
        }

        private HirFunctionBuilder requireBuilder() {
            if (builder == null) {
                throw new IllegalStateException("HIR module body editor is no longer active");
            }
            return builder;
        }

        private void close() {
            builder = null;
        }
    }
}
