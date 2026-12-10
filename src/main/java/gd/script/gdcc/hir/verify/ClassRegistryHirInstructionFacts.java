package gd.script.gdcc.hir.verify;

import gd.script.gdcc.enums.GodotOperator;
import gd.script.gdcc.frontend.FrontendClassNameContract;
import gd.script.gdcc.hir.HirInstructionFacts;
import gd.script.gdcc.scope.ClassRegistry;
import gd.script.gdcc.type.GdObjectType;
import gd.script.gdcc.type.GdType;
import gd.script.gdcc.util.type.BuiltinOperatorMetadata;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Objects;

/// Registry-backed fact views for HIR validation.
final class ClassRegistryHirInstructionFacts implements HirInstructionFacts {
    private static final HirInstructionFacts EMPTY = new ClassRegistryHirInstructionFacts(null);

    private final @Nullable ClassRegistry registry;

    private ClassRegistryHirInstructionFacts(@Nullable ClassRegistry registry) {
        this.registry = registry;
    }

    static @NotNull HirInstructionFacts empty() {
        return EMPTY;
    }

    static @NotNull HirInstructionFacts fromClassRegistry(@NotNull ClassRegistry registry) {
        return new ClassRegistryHirInstructionFacts(Objects.requireNonNull(registry, "registry"));
    }

    @Override
    public @NotNull CanonicalNameStatus exactCanonicalNameStatus(@NotNull String canonicalName) {
        if (canonicalName.startsWith("compiler::")
                || FrontendClassNameContract.startsWithCoroStateClassPrefix(canonicalName)
                || canonicalName.contains(FrontendClassNameContract.CORO_STATE_CLASS_SEPARATOR)) {
            return CanonicalNameStatus.OCCUPIED;
        }
        if (!HirTypeInstructionVerifier.isCanonicalIdentifier(canonicalName)) {
            return CanonicalNameStatus.UNKNOWN;
        }
        if (ClassRegistry.tryParseStrictTextType(canonicalName, null) != null
                || registry != null && (registry.isGdClass(canonicalName) || registry.isGdccClass(canonicalName)
                || registry.isBuiltinClass(canonicalName) || registry.isGlobalEnum(canonicalName))) {
            return CanonicalNameStatus.OCCUPIED;
        }
        return registry == null ? CanonicalNameStatus.UNKNOWN : CanonicalNameStatus.AVAILABLE;
    }

    @Override
    public @Nullable List<AbstractMethodContract> findAbstractInstanceContracts(@NotNull String canonicalOwner) {
        return registry == null ? null : RegistryHirAbstractMethodFacts.findContracts(registry, this, canonicalOwner);
    }

    @Override
    public boolean isAmbiguousTypeName(@NotNull String canonicalName) {
        if (registry == null || !canonicalName.equals(canonicalName.strip())
                || !ClassRegistry.isLegalGodotIdentifier(canonicalName)) {
            return false;
        }
        var matches = (registry.isGdClass(canonicalName) ? 1 : 0)
                + (registry.isGdccClass(canonicalName) ? 1 : 0)
                + (registry.isGlobalEnum(canonicalName) ? 1 : 0);
        return matches > 1 || matches == 1 && isBuiltinName(registry, canonicalName);
    }

    private static boolean isBuiltinName(ClassRegistry registry, String canonicalName) {
        if (registry.isBuiltinClass(canonicalName)) {
            return true;
        }
        var builtin = ClassRegistry.tryParseStrictTextType(canonicalName, null);
        return builtin != null && !(builtin instanceof GdObjectType) && canonicalName.equals(builtin.getTypeName());
    }

    @Override
    public @Nullable String findObjectSuperclass(@NotNull String canonicalName) {
        if (registry == null || canonicalName.isBlank() || !canonicalName.equals(canonicalName.strip())
                || registry.isBuiltinClass(canonicalName) || registry.isContainerClass(canonicalName)
                || registry.isGlobalEnum(canonicalName)) {
            return null;
        }
        var builtin = ClassRegistry.tryParseStrictTextType(canonicalName, null);
        if (builtin != null && !(builtin instanceof GdObjectType)) {
            return null;
        }
        var script = registry.findGdccClass(canonicalName);
        var engine = registry.isGdClass(canonicalName);
        if (engine && script != null) {
            return null;
        }
        var definition = engine ? registry.getClassDef(new GdObjectType(canonicalName)) : script;
        return definition != null && canonicalName.equals(definition.getName()) ? definition.getSuperName() : null;
    }

    @Override
    public @Nullable ObjectClass findObjectClass(@NotNull String canonicalName) {
        return registry == null ? null : RegistryHirTypeFacts.findObjectClass(registry, this, canonicalName);
    }

    @Override
    public @NotNull List<List<GdType>> findBuiltinConstructorParameters(@NotNull GdType resultFamily) {
        return registry == null ? List.of() : RegistryHirConstructorFacts.findParameters(registry, this, resultFamily);
    }

    @Override
    public @Nullable UtilityTarget findExtensionUtilitySignature(@NotNull String name) {
        return registry == null ? null : RegistryHirUtilityFacts.findExtensionUtility(registry, this, name);
    }

    @Override
    public @NotNull List<MethodCandidate> findInstanceMethodCandidates(@NotNull GdType receiver, @NotNull String name) {
        return registry == null ? List.of() : RegistryHirMethodFacts.findInstanceMethods(registry, this, receiver, name);
    }

    @Override
    public @NotNull List<MethodCandidate> findStaticMethodCandidates(@NotNull String canonicalOwner,
                                                                     @NotNull String name) {
        return registry == null ? List.of() : RegistryHirMethodFacts.findStaticMethods(registry, this, canonicalOwner, name);
    }

    @Override
    public @Nullable List<MethodCandidate> findCompleteInstanceMethodCandidates(
            @NotNull GdType receiver, @NotNull String name) {
        return registry != null && receiver instanceof GdObjectType(var owner)
                ? RegistryHirMethodFacts.findCompleteObjectMethods(registry, this, owner, name, false)
                : null;
    }

    @Override
    public @Nullable List<MethodCandidate> findCompleteStaticMethodCandidates(
            @NotNull String canonicalOwner, @NotNull String name) {
        return registry == null ? null
                : RegistryHirMethodFacts.findCompleteObjectMethods(registry, this, canonicalOwner, name, true);
    }

    @Override
    public @Nullable SignalTarget findSignalType(@NotNull String canonicalReceiver, @NotNull String name) {
        return registry == null ? null : RegistryHirTypeFacts.findSignal(registry, this, canonicalReceiver, name);
    }

    @Override
    public @Nullable PropertyTarget findPropertyTarget(@NotNull GdType receiver, @NotNull String name) {
        return registry == null ? null : RegistryHirPropertyFacts.findPropertyTarget(registry, this, receiver, name);
    }

    @Override
    public @Nullable StaticAccessTarget findStaticAccessTarget(@NotNull String startOwner, @NotNull String name) {
        return registry == null ? null : RegistryHirStaticFacts.findStaticAccessTarget(registry, this, startOwner, name);
    }

    @Override
    public @Nullable GdType findBuiltinIndexedElementType(@NotNull GdType receiver) {
        return registry == null ? null : RegistryHirBuiltinAccessFacts.findIndexedElementType(registry, this, receiver);
    }

    @Override
    public @Nullable BuiltinNamedLookup findBuiltinNamedLookup(@NotNull GdType receiver) {
        return registry == null ? null : RegistryHirBuiltinAccessFacts.findNamedLookup(registry, this, receiver);
    }

    @Override
    public @Nullable GdType resolveUnaryOperatorReturnType(@NotNull GodotOperator op, @NotNull GdType operand) {
        return resolveOperatorReturnType(op, operand, null);
    }

    @Override
    public @Nullable GdType resolveBinaryOperatorReturnType(
            @NotNull GodotOperator op, @NotNull GdType left, @NotNull GdType right) {
        return resolveOperatorReturnType(op, left, right);
    }

    private @Nullable GdType resolveOperatorReturnType(
            @NotNull GodotOperator op, @NotNull GdType left, @Nullable GdType right) {
        if (registry == null || left instanceof GdObjectType
                || (right instanceof GdObjectType(var name) && findObjectSuperclass(name) == null)) {
            return null;
        }
        var owner = registry.findBuiltinClass(BuiltinOperatorMetadata.operandName(left));
        return BuiltinOperatorMetadata.resolveUniqueReturnType(owner, op, right, this::resolveMetadataType);
    }

    private @Nullable GdType resolveMetadataType(@NotNull String name) {
        var type = HirTypeInstructionVerifier.resolveTarget(name, this);
        // Match the declared spelling exactly and verify the ABI and class facts of any container leaves.
        return type != null && name.equals(type.getTypeName()) && HirVariantTypeSupport.supportsContainer(type, this)
                ? type : null;
    }
}
