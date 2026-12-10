package gd.script.gdcc.hir;

import gd.script.gdcc.enums.GodotOperator;
import gd.script.gdcc.hir.verify.HirInstructionFactsFactory;
import gd.script.gdcc.scope.ClassRegistry;
import gd.script.gdcc.scope.ScopeOwnerKind;
import gd.script.gdcc.type.GdSignalType;
import gd.script.gdcc.type.GdType;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Objects;

/// External facts read during instruction validation. They must remain unchanged from validation
/// through the end of consumption. The function does not retain this view or detect changes to it.
/// To use changed facts, stop consuming the old result, thaw the function, and successfully freeze
/// it with the new facts before resuming. Freezing an already frozen function does not revalidate it.
public interface HirInstructionFacts {
    /// An exact Object declaration.
    ///
    /// @param ownerKind       the engine or GDCC declaration domain
    /// @param superName       the canonical direct parent, or the empty string at a known root
    /// @param isAbstract      whether the declaration is abstract
    /// @param isConstructible whether this class has a supported construction route
    record ObjectClass(@NotNull ScopeOwnerKind ownerKind, @NotNull String superName, boolean isAbstract,
                       boolean isConstructible) {
        public ObjectClass {
            Objects.requireNonNull(ownerKind, "ownerKind");
            Objects.requireNonNull(superName, "superName");
        }
    }

    /// The declared types of a call, independent of any use or result at a call site.
    ///
    /// @param fixedTypes         the ordered fixed parameter types, excluding any instance receiver
    /// @param returnType         the declared return type, including Void for a call with no value
    /// @param requiredFixedCount the count before the trailing defaulted parameters
    /// @param isVararg           whether the declaration accepts a variadic tail
    record CallSignature(@NotNull List<GdType> fixedTypes, @NotNull GdType returnType, int requiredFixedCount,
                         boolean isVararg) {
        public CallSignature {
            fixedTypes = List.copyOf(fixedTypes);
            Objects.requireNonNull(returnType, "returnType");
            if (requiredFixedCount < 0 || requiredFixedCount > fixedTypes.size()) {
                throw new IllegalArgumentException("Required parameter count must be within the fixed signature");
            }
        }
    }

    /// A real extension utility declaration.
    ///
    /// @param signature   the complete declared signature
    /// @param utilityHash the unsigned extension utility lookup hash, or zero if not available
    record UtilityTarget(@NotNull CallSignature signature, long utilityHash) {
        public UtilityTarget {
            Objects.requireNonNull(signature, "signature");
        }
    }

    /// A member declaration of the instance or static role requested by the query.
    ///
    /// @param signature        the complete declared signature
    /// @param declaringOwner   the canonical owner that declares the method
    /// @param ownerKind        the domain of the declaring owner
    /// @param ownerDistance    the number of parent edges from the queried owner to the declaration
    /// @param isCoroutine      whether the declaration is a coroutine
    /// @param isBuiltinConst   whether builtin metadata declares the method const
    /// @param hasDirectCallAbi whether the declaration supports the ordinary call route without closure state
    /// @param isBindable       whether the declaration is eligible for name-based Callable binding
    /// @param methodHash       the method lookup hash, or zero if not available or not applicable
    record MethodCandidate(@NotNull CallSignature signature, @NotNull String declaringOwner,
                           @NotNull ScopeOwnerKind ownerKind, int ownerDistance, boolean isCoroutine,
                           boolean isBuiltinConst, boolean hasDirectCallAbi, boolean isBindable, long methodHash) {
        public MethodCandidate {
            Objects.requireNonNull(signature, "signature");
            Objects.requireNonNull(declaringOwner, "declaringOwner");
            Objects.requireNonNull(ownerKind, "ownerKind");
        }
    }

    /// The nearest exact Signal declaration.
    ///
    /// @param declaringOwner the canonical Object class that declares the signal
    /// @param type           the declared ordered signal signature (an empty parameter list means zero parameters)
    record SignalTarget(@NotNull String declaringOwner, @NotNull GdSignalType type) {
        public SignalTarget {
            Objects.requireNonNull(declaringOwner, "declaringOwner");
            Objects.requireNonNull(type, "type");
        }
    }

    /// An instance property declaration and its independently verified access directions.
    ///
    /// @param ownerKind      the declaration domain of the property
    /// @param declaringOwner the canonical owner that declares the property
    /// @param declaredType   the property type, which may differ from an accessor's ABI type
    /// @param isReadable     whether the declaration permits reading
    /// @param isWritable     whether the declaration permits writing, not a guarantee of HIR write admission
    /// @param getter         the resolved engine getter, or null if not proved or not applicable
    /// @param setter         the resolved engine setter, or null if not proved or not applicable
    record PropertyTarget(@NotNull ScopeOwnerKind ownerKind, @NotNull String declaringOwner,
                          @NotNull GdType declaredType, boolean isReadable, boolean isWritable,
                          @Nullable PropertyAccessor getter, @Nullable PropertyAccessor setter) {
        public PropertyTarget {
            Objects.requireNonNull(ownerKind, "ownerKind");
            Objects.requireNonNull(declaringOwner, "declaringOwner");
            Objects.requireNonNull(declaredType, "declaredType");
        }
    }

    /// The real engine instance method bound to one property direction.
    ///
    /// @param name           the exact accessor method name from the property declaration
    /// @param declaringOwner the canonical engine owner that declares the accessor
    /// @param signature      the complete instance signature, including any fixed index parameter
    /// @param methodHash     the nonzero engine method-bind hash
    /// @param fixedIndex     the property metadata index, or null when the accessor has no index parameter
    record PropertyAccessor(@NotNull String name, @NotNull String declaringOwner,
                            @NotNull CallSignature signature, long methodHash, @Nullable Integer fixedIndex) {
        public PropertyAccessor {
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(declaringOwner, "declaringOwner");
            Objects.requireNonNull(signature, "signature");
        }
    }

    /// The possible sources of a successful named read on a builtin receiver.
    enum BuiltinNamedLookupKind {
        METHOD_ONLY,
        COMPONENTS_ONLY,
        MIXED_OR_UNKNOWN
    }

    /// Evidence for named lookup, independent of the runtime name or requested result.
    ///
    /// @param kind whether successful lookup can only return method Callables, only
    ///             components, or has mixed or unproved alternatives
    /// @param exactComponentType the common exact type of all components when proved
    ///                           for a components-only lookup, otherwise null
    record BuiltinNamedLookup(@NotNull BuiltinNamedLookupKind kind, @Nullable GdType exactComponentType) {
        public BuiltinNamedLookup {
            Objects.requireNonNull(kind, "kind");
            if (kind != BuiltinNamedLookupKind.COMPONENTS_ONLY && exactComponentType != null) {
                throw new IllegalArgumentException("Only components-only named lookup can have an exact component type");
            }
        }
    }

    /// The existing route that provides a static value or backing field.
    enum StaticAccessKind {
        GDCC_FIELD,
        SINGLETON,
        GLOBAL_INT,
        GLOBAL_ENUM,
        BUILTIN_CONSTANT,
        BUILTIN_ENUM,
        ENGINE_CONSTANT,
        ENGINE_ENUM
    }

    /// A verified static target, preserving the instruction's lookup start and the actual owner.
    ///
    /// @param startOwner     the exact owner supplied to the lookup
    /// @param declaringOwner the canonical owner or global namespace that declares the target
    /// @param kind           the existing storage or read-only route
    /// @param type           the stored or materialized value type
    /// @param isWritable     whether the target is backed by writable GDCC storage
    record StaticAccessTarget(@NotNull String startOwner, @NotNull String declaringOwner,
                              @NotNull StaticAccessKind kind, @NotNull GdType type, boolean isWritable) {
        public StaticAccessTarget {
            Objects.requireNonNull(startOwner, "startOwner");
            Objects.requireNonNull(declaringOwner, "declaringOwner");
            Objects.requireNonNull(kind, "kind");
            Objects.requireNonNull(type, "type");
        }
    }

    /// Whether an exact canonical name is free to declare in a module.
    enum CanonicalNameStatus {
        AVAILABLE,
        OCCUPIED,
        UNKNOWN
    }

    /// A visible abstract instance requirement, whether or not it is implemented at the queried owner.
    ///
    /// @param name           the exact method name
    /// @param declaringOwner the canonical owner declaring the requirement
    /// @param signature      the declared user signature, excluding the instance receiver
    /// @param nearest        the nearest same-name instance declaration, or null if no implementation is proved
    record AbstractMethodContract(@NotNull String name, @NotNull String declaringOwner,
                                  @NotNull CallSignature signature, @Nullable InstanceDeclaration nearest) {
        public AbstractMethodContract {
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(declaringOwner, "declaringOwner");
            Objects.requireNonNull(signature, "signature");
        }

        public AbstractMethodContract(@NotNull String name, @NotNull String declaringOwner,
                                      @NotNull CallSignature signature) {
            this(name, declaringOwner, signature, null);
        }
    }

    /// The nearest same-name instance declaration, before filtering by ABI or visibility.
    ///
    /// @param declaringOwner the canonical owner at which nearest lookup stopped
    /// @param signature      the declared user signature, or null when the nearest owner has multiple candidates
    /// @param isBindable     whether a unique concrete implementation is bindable
    record InstanceDeclaration(@NotNull String declaringOwner, @Nullable CallSignature signature, boolean isBindable) {
        public InstanceDeclaration {
            Objects.requireNonNull(declaringOwner, "declaringOwner");
            if (isBindable && signature == null) {
                throw new IllegalArgumentException("A bindable declaration requires a unique signature");
            }
        }
    }

    /// Tests the exact canonical name without guessing. Unknown is not evidence that the name is available.
    default @NotNull CanonicalNameStatus exactCanonicalNameStatus(@NotNull String canonicalName) {
        return CanonicalNameStatus.UNKNOWN;
    }

    /// Returns all visible abstract instance contracts in this owner's chain, including implemented contracts.
    /// Null means the facts are incomplete; an empty list proves there are no such contracts.
    default @Nullable List<AbstractMethodContract> findAbstractInstanceContracts(@NotNull String canonicalOwner) {
        return null;
    }

    /// Returns the complete set of instance candidates, or null if the metadata cannot prove completeness.
    default @Nullable List<MethodCandidate> findCompleteInstanceMethodCandidates(
            @NotNull GdType receiver, @NotNull String name) {
        return null;
    }

    /// Returns the complete set of static candidates, or null if the metadata cannot prove completeness.
    default @Nullable List<MethodCandidate> findCompleteStaticMethodCandidates(
            @NotNull String canonicalOwner, @NotNull String name) {
        return null;
    }

    /// Tests whether more than one type namespace claims this exact canonical leaf name.
    /// An unknown name is not ambiguous. This query does not resolve or guess a type.
    boolean isAmbiguousTypeName(@NotNull String canonicalName);

    /// Returns the direct canonical parent, the empty string for a known root, or null if the
    /// exact canonical Object class is unknown or ambiguous.
    @Nullable String findObjectSuperclass(@NotNull String canonicalName);

    /// Looks up a unary builtin signature. Returns null when no unique, usable signature exists.
    @Nullable GdType resolveUnaryOperatorReturnType(@NotNull GodotOperator op, @NotNull GdType operand);

    /// Looks up a binary builtin signature in operand order. Returns null when no unique, usable
    /// signature exists.
    @Nullable GdType resolveBinaryOperatorReturnType(
            @NotNull GodotOperator op, @NotNull GdType left, @NotNull GdType right);

    /// Returns Object declaration facts, or null for an unknown or ambiguous canonical name.
    default @Nullable ObjectClass findObjectClass(@NotNull String canonicalName) {
        return null;
    }

    /// Returns the ordered parameter lists of the known builtin constructors, without selecting one.
    /// An empty outer list provides no evidence; an empty inner list represents a zero-parameter declaration.
    default @NotNull List<List<GdType>> findBuiltinConstructorParameters(@NotNull GdType resultFamily) {
        return List.of();
    }

    /// Returns a real extension utility for the exact name, excluding synthetic language helpers.
    default @Nullable UtilityTarget findExtensionUtilitySignature(@NotNull String name) {
        return null;
    }

    /// Returns the known instance declarations for an Object or builtin receiver and exact member name.
    default @NotNull List<MethodCandidate> findInstanceMethodCandidates(@NotNull GdType receiver, @NotNull String name) {
        return List.of();
    }

    /// Returns the known static declarations for an exact canonical owner and member name.
    default @NotNull List<MethodCandidate> findStaticMethodCandidates(@NotNull String canonicalOwner,
                                                                      @NotNull String name) {
        return List.of();
    }

    /// Returns the nearest known signal declaration, or null if the exact lookup cannot be proved.
    default @Nullable SignalTarget findSignalType(@NotNull String canonicalReceiver, @NotNull String name) {
        return null;
    }

    /// Returns the actual instance property and any verified accessors, or null when unknown.
    default @Nullable PropertyTarget findPropertyTarget(@NotNull GdType receiver, @NotNull String name) {
        return null;
    }

    /// Returns the exact static target or null when no usable declaration proves the route.
    default @Nullable StaticAccessTarget findStaticAccessTarget(@NotNull String startOwner, @NotNull String name) {
        return null;
    }

    /// Returns the builtin binding's declared indexed element, or null if no exact metadata proves it.
    /// Structural Array, Dictionary, and Packed element types are independent of this metadata.
    default @Nullable GdType findBuiltinIndexedElementType(@NotNull GdType receiver) {
        return null;
    }

    /// Returns facts for an existing builtin named route, or null if none is proved.
    /// Method-only evidence identifies the Callable carrier, not its signature or runtime name.
    default @Nullable BuiltinNamedLookup findBuiltinNamedLookup(@NotNull GdType receiver) {
        return null;
    }

    /// A view with no external instruction facts.
    static @NotNull HirInstructionFacts empty() {
        return HirInstructionFactsFactory.empty();
    }

    /// Adapts the caller's already-loaded registry without modifying it or loading other metadata.
    /// This is a live view. Keep the relevant registry facts unchanged from validation through consumption.
    static @NotNull HirInstructionFacts fromClassRegistry(@NotNull ClassRegistry registry) {
        return HirInstructionFactsFactory.fromClassRegistry(registry);
    }
}
