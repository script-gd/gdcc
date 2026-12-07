package gd.script.gdcc.hir.verify;

import gd.script.gdcc.enums.GdInstruction;
import gd.script.gdcc.exception.InvalidHirFunctionException;
import gd.script.gdcc.hir.HirInstructionFacts;
import gd.script.gdcc.type.GdArrayType;
import gd.script.gdcc.type.GdCallableType;
import gd.script.gdcc.type.GdDictionaryType;
import gd.script.gdcc.type.GdFloatType;
import gd.script.gdcc.type.GdIntType;
import gd.script.gdcc.type.GdObjectType;
import gd.script.gdcc.type.GdPackedArrayType;
import gd.script.gdcc.type.GdStringNameType;
import gd.script.gdcc.type.GdStringType;
import gd.script.gdcc.type.GdType;
import gd.script.gdcc.type.GdVariantType;
import org.jetbrains.annotations.Nullable;

import static gd.script.gdcc.hir.verify.HirTypeVerifier.describeValidatedType;
import static gd.script.gdcc.hir.verify.HirTypeVerifier.sameValidatedType;

/// Checks the operand types and supported effects of Variant index access.
final class HirIndexAccessVerifier {
    private enum Access {
        GENERIC("key"),
        KEYED("key"),
        NAMED("name"),
        INDEXED("index");

        private final String role;

        Access(String role) {
            this.role = role;
        }
    }

    private record ReadResult(@Nullable GdType exactType, boolean callableOnly) {
        private static final ReadResult DYNAMIC = new ReadResult(null, false);
        private static final ReadResult CALLABLE_ONLY = new ReadResult(null, true);

        private static ReadResult exact(@Nullable GdType type) {
            return type == null || type instanceof GdVariantType ? DYNAMIC : new ReadResult(type, false);
        }
    }

    private HirIndexAccessVerifier() {
    }

    static void checkGet(GdInstruction opcode, GdType receiver, GdType key, GdType result,
                         HirInstructionFacts facts, String position) {
        var access = switch (opcode) {
            case VARIANT_GET -> Access.GENERIC;
            case VARIANT_GET_KEYED -> Access.KEYED;
            case VARIANT_GET_NAMED -> Access.NAMED;
            case VARIANT_GET_INDEXED -> Access.INDEXED;
            default -> throw new IllegalArgumentException("Expected a Variant index read");
        };
        checkAddress(access, key, facts, position);
        checkPackable(receiver, facts, position + " receiver");
        var readResult = switch (receiver) {
            case GdVariantType _ -> ReadResult.DYNAMIC;
            case GdObjectType _ -> {
                if (access == Access.INDEXED) {
                    throw unsupportedReceiver(opcode, receiver, position);
                }
                yield ReadResult.DYNAMIC;
            }
            case GdDictionaryType dictionary -> {
                checkDictionaryKey(dictionary, key, access, position);
                yield ReadResult.exact(dictionary.getValueType());
            }
            case GdArrayType array ->
                    builtinReadResult(opcode, access, array, key, array.getValueType(), facts, position);
            case GdPackedArrayType packed ->
                    builtinReadResult(opcode, access, packed, key, packed.getValueType(), facts, position);
            default -> builtinReadResult(opcode, access, receiver, key, null, facts, position);
        };
        checkReadResult(readResult, result, facts, position + " result");
    }

    static void checkSet(GdInstruction opcode, GdType receiver, GdType key, GdType value,
                         HirInstructionFacts facts, String position) {
        var access = switch (opcode) {
            case VARIANT_SET -> Access.GENERIC;
            case VARIANT_SET_KEYED -> Access.KEYED;
            case VARIANT_SET_NAMED -> Access.NAMED;
            case VARIANT_SET_INDEXED -> Access.INDEXED;
            default -> throw new IllegalArgumentException("Expected a Variant index write");
        };
        checkAddress(access, key, facts, position);
        switch (receiver) {
            case GdObjectType _ when access != Access.INDEXED -> {
            }
            case GdDictionaryType dictionary -> {
                checkDictionaryKey(dictionary, key, access, position);
                if (!dictionary.isGenericDictionary()) {
                    checkExact(dictionary.getValueType(), value, position + " value");
                }
            }
            case GdArrayType array -> {
                checkArrayWriteAddress(opcode, access, array, key, position);
                if (!array.isGenericArray()) {
                    checkExact(array.getValueType(), value, position + " value");
                }
            }
            case GdPackedArrayType packed when access == Access.INDEXED ->
                    checkExact(packed.getValueType(), value, position + " value");
            default -> throw unsupportedReceiver(opcode, receiver, position);
        }
        checkPackable(receiver, facts, position + " receiver");
        checkPackable(value, facts, position + " value");
    }

    private static void checkAddress(Access access, GdType key, HirInstructionFacts facts, String position) {
        var keyPosition = position + " " + access.role;
        switch (access) {
            case NAMED -> checkExact(GdStringNameType.STRING_NAME, key, keyPosition);
            case INDEXED -> checkExact(GdIntType.INT, key, keyPosition);
            case GENERIC, KEYED -> checkPackable(key, facts, keyPosition);
        }
    }

    private static void checkArrayWriteAddress(
            GdInstruction opcode, Access access, GdArrayType array, GdType key, String position) {
        if (access == Access.INDEXED) {
            return;
        }
        if (access != Access.GENERIC) {
            throw unsupportedReceiver(opcode, array, position);
        }
        if (!array.isGenericArray()) {
            checkExact(GdIntType.INT, key, position + " key");
        } else if (!isGenericIndex(key)) {
            throw invalid(position + " key", "expected a numeric or Variant key for Array indexing, got "
                    + describeValidatedType(key));
        }
    }

    private static void checkDictionaryKey(GdDictionaryType dictionary, GdType key, Access access, String position) {
        var fixedAddress = access == Access.NAMED || access == Access.INDEXED;
        // These entry points form the Dictionary key from StringName or int inside the existing runtime call.
        if (!dictionary.isGenericDictionary() && !(fixedAddress && dictionary.getKeyType() instanceof GdVariantType)) {
            checkExact(dictionary.getKeyType(), key, position + " " + access.role);
        }
    }

    private static ReadResult builtinReadResult(
            GdInstruction opcode, Access access, GdType receiver, GdType key, @Nullable GdType sequenceElement,
            HirInstructionFacts facts, String position) {
        var indexed = isIndexedAccess(access, key);
        var dynamicKey = isDynamicKey(access, key);
        if (indexed || dynamicKey) {
            if (sequenceElement != null) {
                return indexed ? ReadResult.exact(sequenceElement) : ReadResult.DYNAMIC;
            }
            var element = facts.findBuiltinIndexedElementType(receiver);
            if (element != null) {
                HirTypeVerifier.checkValueTypeWithKnownObjectChains(element, facts, position + " indexed element");
                return indexed ? ReadResult.exact(element) : ReadResult.DYNAMIC;
            }
        }
        if (isNamedAccess(access, key) || dynamicKey) {
            var lookup = facts.findBuiltinNamedLookup(receiver);
            if (lookup != null) {
                // A Variant key can select a different address route; missing element metadata does not rule it out.
                if (dynamicKey) {
                    return ReadResult.DYNAMIC;
                }
                return switch (lookup.kind()) {
                    case METHOD_ONLY -> ReadResult.CALLABLE_ONLY;
                    case COMPONENTS_ONLY -> {
                        var componentType = lookup.exactComponentType();
                        if (componentType != null) {
                            HirTypeVerifier.checkValueTypeWithKnownObjectChains(componentType, facts,
                                    position + " named component");
                        }
                        yield ReadResult.exact(componentType);
                    }
                    case MIXED_OR_UNKNOWN -> ReadResult.DYNAMIC;
                };
            }
        }
        throw unsupportedReceiver(opcode, receiver, position);
    }

    private static boolean isIndexedAccess(Access access, GdType key) {
        return access == Access.INDEXED || (access == Access.GENERIC && isNumericIndex(key));
    }

    private static boolean isNamedAccess(Access access, GdType key) {
        return access == Access.NAMED
                || (access == Access.GENERIC && (key instanceof GdStringNameType || key instanceof GdStringType));
    }

    private static boolean isDynamicKey(Access access, GdType key) {
        return access == Access.GENERIC && key instanceof GdVariantType;
    }

    private static boolean isGenericIndex(GdType key) {
        return isNumericIndex(key) || key instanceof GdVariantType;
    }

    private static boolean isNumericIndex(GdType key) {
        // The generic Variant API dispatches both integer and float keys to its indexed route.
        return key instanceof GdIntType || key instanceof GdFloatType;
    }

    private static void checkReadResult(ReadResult readResult, GdType result, HirInstructionFacts facts, String position) {
        if (result instanceof GdVariantType) {
            return;
        }
        var exactType = readResult.exactType();
        if (exactType != null) {
            checkExact(exactType, result, position);
        } else if (readResult.callableOnly() && !(result instanceof GdCallableType)) {
            throw invalid(position, "expected Callable for named method lookup, got " + describeValidatedType(result));
        }
        if (!HirVariantTypeSupport.supportsPayload(result, facts)) {
            throw invalid(position, "cannot unpack Variant result as " + describeValidatedType(result));
        }
        // Validate the declaration, not the runtime payload of a dynamic read.
        HirTypeVerifier.checkValueTypeWithKnownObjectChains(result, facts, position);
    }

    private static void checkPackable(GdType type, HirInstructionFacts facts, String position) {
        if (!(type instanceof GdVariantType) && !HirVariantTypeSupport.supportsPayload(type, facts)) {
            throw invalid(position, "cannot pack " + describeValidatedType(type) + " as Variant");
        }
    }

    private static void checkExact(GdType expected, GdType actual, String position) {
        if (!sameValidatedType(expected, actual)) {
            throw invalid(position, "expected " + describeValidatedType(expected) + ", got "
                    + describeValidatedType(actual));
        }
    }

    private static InvalidHirFunctionException unsupportedReceiver(GdInstruction opcode, GdType receiver, String position) {
        return invalid(position + " receiver", opcode.opcode() + " does not support " + describeValidatedType(receiver));
    }

    private static InvalidHirFunctionException invalid(String position, String detail) {
        return new InvalidHirFunctionException(position + ": " + detail);
    }
}
