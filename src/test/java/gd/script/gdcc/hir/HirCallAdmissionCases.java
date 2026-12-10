package gd.script.gdcc.hir;

import gd.script.gdcc.enums.GodotOperator;
import gd.script.gdcc.exception.InvalidHirFunctionException;
import gd.script.gdcc.gdextension.ExtensionAPI;
import gd.script.gdcc.gdextension.ExtensionApiLoader;
import gd.script.gdcc.gdextension.ExtensionFunctionArgument;
import gd.script.gdcc.gdextension.ExtensionUtilityFunction;
import gd.script.gdcc.hir.HirInstructionFacts.CallSignature;
import gd.script.gdcc.hir.HirInstructionFacts.MethodCandidate;
import gd.script.gdcc.insn.AssertObjectLiveInsn;
import gd.script.gdcc.insn.AttributeOperand;
import gd.script.gdcc.insn.CallGlobalInsn;
import gd.script.gdcc.insn.CallIntrinsicInsn;
import gd.script.gdcc.insn.CallMethodInsn;
import gd.script.gdcc.insn.CallStaticMethodInsn;
import gd.script.gdcc.insn.ConstructObjectInsn;
import gd.script.gdcc.insn.GotoInsn;
import gd.script.gdcc.insn.HirDef;
import gd.script.gdcc.insn.HirEdge;
import gd.script.gdcc.insn.HirFunctionDomain.BlockId;
import gd.script.gdcc.insn.HirInstruction;
import gd.script.gdcc.insn.HirUse;
import gd.script.gdcc.insn.ObjectCastInsn;
import gd.script.gdcc.insn.Operand;
import gd.script.gdcc.insn.PackVariantInsn;
import gd.script.gdcc.insn.Phase.Hir;
import gd.script.gdcc.insn.ReturnInsn;
import gd.script.gdcc.insn.UnpackVariantInsn;
import gd.script.gdcc.insn.VarargOperand;
import gd.script.gdcc.lir.LirBasicBlock;
import gd.script.gdcc.lir.LirCaptureDef;
import gd.script.gdcc.lir.LirClassDef;
import gd.script.gdcc.lir.LirFunctionDef;
import gd.script.gdcc.lir.LirParameterDef;
import gd.script.gdcc.scope.ClassRegistry;
import gd.script.gdcc.scope.ScopeOwnerKind;
import gd.script.gdcc.type.GdArrayType;
import gd.script.gdcc.type.GdCallableType;
import gd.script.gdcc.type.GdDictionaryType;
import gd.script.gdcc.type.GdObjectType;
import gd.script.gdcc.type.GdSignalType;
import gd.script.gdcc.type.GdType;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

import static gd.script.gdcc.type.GdBoolType.BOOL;
import static gd.script.gdcc.type.GdColorType.COLOR;
import static gd.script.gdcc.type.GdFloatType.FLOAT;
import static gd.script.gdcc.type.GdFloatVectorType.VECTOR2;
import static gd.script.gdcc.type.GdFloatVectorType.VECTOR3;
import static gd.script.gdcc.type.GdFloatVectorType.VECTOR4;
import static gd.script.gdcc.type.GdIntType.INT;
import static gd.script.gdcc.type.GdIntVectorType.VECTOR2I;
import static gd.script.gdcc.type.GdIntVectorType.VECTOR3I;
import static gd.script.gdcc.type.GdIntVectorType.VECTOR4I;
import static gd.script.gdcc.type.GdPackedNumericArrayType.PACKED_INT32_ARRAY;
import static gd.script.gdcc.type.GdStringNameType.STRING_NAME;
import static gd.script.gdcc.type.GdStringType.STRING;
import static gd.script.gdcc.type.GdVariantType.VARIANT;
import static gd.script.gdcc.type.GdVoidType.VOID;
import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/// Exercises typed call publication through the public HIR function lifecycle.
interface HirCallAdmissionCases {
    @Test
    default void publishesCanonicalUtilitiesWithTheirDeclaredResultOrWithDiscard() throws IOException {
        var facts = callFacts();
        accept(global("absf", FLOAT, FLOAT), facts);
        accept(global("absf", null, FLOAT), facts);
        accept(global("print", null, VARIANT), facts);

        var body = callBody(VARIANT, INT, STRING);
        var packedInt = body.definition("packedInt", VARIANT);
        var packedString = body.definition("packedString", VARIANT);
        var packInt = new PackVariantInsn<>(packedInt, body.input(1));
        var packString = new PackVariantInsn<>(packedString, body.input(2));
        var print = new CallGlobalInsn<>(null, "print",
                List.of(body.input(0), new HirUse(packedInt.id()), new HirUse(packedString.id())));
        body.append(packInt);
        body.append(packString);
        body.append(print);
        accept(body, facts);
        assertEquals(List.of(packInt, packString, print), body.instructions());
    }

    @Test
    default void publishesEachSyntheticDirectUtilityWithoutTreatingItAsAMethod() throws IOException {
        var facts = callFacts();
        var len = callBody(INT);
        var packed = len.definition("packed", VARIANT);
        var pack = new PackVariantInsn<>(packed, len.input(0));
        var call = new CallGlobalInsn<>(len.definition("length", INT), "len", List.of(new HirUse(packed.id())));
        len.append(pack);
        len.append(call);
        accept(len, facts);
        assertEquals(List.of(pack, call), len.instructions());

        accept(global("char", STRING, INT), facts);
        accept(global("ord", INT, STRING), facts);
        accept(global("is_instance_of", BOOL, VARIANT, VARIANT), facts);
        for (var inputs : List.of(List.of(VARIANT), List.of(VARIANT, VARIANT), List.of(VARIANT, VARIANT, VARIANT))) {
            accept(global("range", new GdArrayType(VARIANT), inputs.toArray(GdType[]::new)), facts);
        }
    }

    @Test
    default void rejectsWrongUtilityNamesShapesAndUnmaterializedArguments() throws IOException {
        var facts = callFacts();
        reject(global("absf", FLOAT, FLOAT), HirInstructionFacts.empty(), "call_global", "absf");
        reject(global("absf", FLOAT), facts, "call_global", "absf");
        reject(global("absf", FLOAT, FLOAT, FLOAT), facts, "call_global", "absf");
        reject(global("absf", INT, FLOAT), facts, "call_global", "result");
        reject(global("absf", FLOAT, INT), facts, "call_global", "absf");
        reject(global("absf", FLOAT, VARIANT), facts, "call_global", "absf");
        reject(global("print", null), facts, "call_global", "print");
        reject(global("print", null, INT), facts, "call_global", "print");
        reject(global("print", null, VARIANT, INT), facts, "call_global", "print");
        reject(global("print", INT, VARIANT), facts, "call_global", "result");
        reject(global("len", INT, INT), facts, "call_global", "len");
        reject(global("is_instance_of", BOOL, VARIANT, STRING), facts, "call_global", "is_instance_of");
        reject(global("range", new GdArrayType(VARIANT)), facts, "call_global", "range");
        reject(global("range", new GdArrayType(VARIANT), VARIANT, INT), facts, "call_global", "range");
        reject(global("range", new GdArrayType(VARIANT), VARIANT, VARIANT, VARIANT, VARIANT), facts, "call_global", "range");
        for (var name : List.of("godot_absf", " absf", "missing_utility")) {
            reject(global(name, FLOAT, FLOAT), facts, "call_global", name);
        }
        reject(global("godot_len", INT, VARIANT), facts, "call_global", "godot_len");
        reject(global("load", new GdObjectType("Resource"), STRING), facts, "call_global", "load");
        reject(global("gdcc_variant_requires_writeback", BOOL, VARIANT), facts,
                "call_global", "gdcc_variant_requires_writeback");
    }

    @Test
    default void acceptsConversionsOnlyWhenTheyHaveAlreadyProducedTheCallOperand() throws IOException {
        var facts = callFacts();
        var body = callBody(INT, VARIANT);
        var converted = body.definition("converted", FLOAT);
        var unpacked = body.definition("unpacked", FLOAT);
        var intrinsic = new CallIntrinsicInsn<>(converted, "c_int_to_float", List.of(body.input(0)));
        var unpack = new UnpackVariantInsn<>(unpacked, body.input(1));
        var first = new CallGlobalInsn<>(null, "absf", List.of(new HirUse(converted.id())));
        var second = new CallGlobalInsn<>(null, "absf", List.of(new HirUse(unpacked.id())));
        body.append(intrinsic);
        body.append(first);
        body.append(unpack);
        body.append(second);
        accept(body, facts);
        assertEquals(List.of(intrinsic, first, unpack, second), body.instructions());
    }

    @Test
    default void publishesExactConstBuiltinMethodsWithoutAnObjectGuard() throws IOException {
        var facts = callFacts();
        accept(method(VECTOR3, "rotated", VECTOR3, false, VECTOR3, FLOAT), facts);
        accept(method(STRING, "substr", STRING, false, INT, INT), facts);
        accept(method(PACKED_INT32_ARRAY, "size", INT, false), facts);
        accept(method(new GdArrayType(VARIANT), "is_same_typed", BOOL, false, new GdArrayType(INT)), facts);
        accept(method(new GdSignalType(List.of(INT)), "emit", null, false, VARIANT), facts);
    }

    @Test
    default void rejectsBuiltinWritebackWrongCallRolesAndMissingFixedArguments() throws IOException {
        var facts = callFacts();
        reject(method(PACKED_INT32_ARRAY, "set", null, false, INT, INT), facts, "call_method", "set");
        reject(method(VECTOR3, "rotated", VECTOR3, false, FLOAT, VECTOR3), facts, "call_method", "rotated");
        reject(method(STRING, "substr", STRING, false, INT), facts, "call_method", "substr");
        reject(method(new GdSignalType(List.of(INT)), "emit", null, false, INT), facts, "call_method", "emit");
        reject(method(VARIANT, "get_name", STRING_NAME, false), facts, "call_method");
        reject(method(new GdObjectType("JSON"), "parse_string", VARIANT, true, STRING), facts,
                "call_method", "parse_string");
    }

    @Test
    default void publishesEngineMethodsWithInheritanceAndExplicitVariadicArguments() throws IOException {
        var facts = callFacts();
        var node = new GdObjectType("Node");
        var node2d = new GdObjectType("Node2D");
        accept(method(node2d, "get_name", STRING_NAME, true), facts);
        accept(method(node, "get_name", null, true), facts);
        accept(method(node, "is_ancestor_of", BOOL, true, node2d), facts);
        accept(method(node, "get_child", node, true, INT, BOOL), facts);
        accept(method(node, "call_deferred", VARIANT, true, STRING_NAME, VARIANT), facts);

        reject(method(node, "get_child", node, true, INT), facts, "call_method", "get_child");
        reject(method(node, "get_name", STRING, true), facts, "call_method", "result");
        reject(method(node, "queue_free", BOOL, true), facts, "call_method", "result");
        reject(method(node, "call_deferred", VARIANT, true, STRING_NAME, INT), facts, "call_method", "call_deferred");
        reject(method(node, "call_deferred", VARIANT, true, STRING, VARIANT), facts, "call_method", "call_deferred");
        reject(method(node, "not_a_member", null, true), facts, "call_method", "not_a_member");
        reject(method(node, "get_name", STRING_NAME, true), HirInstructionFacts.empty(), "call_method");
    }

    @Test
    default void publishesCanonicalStaticCallsAcrossEngineBuiltinAndGdccOwners() throws IOException {
        var facts = callFacts();
        accept(staticCall("JSON", "parse_string", VARIANT, STRING), facts);
        accept(staticCall("JSON", "parse_string", null, STRING), facts);
        accept(staticCall("Color", "from_hsv", COLOR, FLOAT, FLOAT, FLOAT, FLOAT), facts);
        accept(staticCall("FileAccess", "open", new GdObjectType("FileAccess"), STRING, INT), facts);

        var gdcc = workerFacts(false);
        accept(staticCall("CallWorker", "build", INT, INT), gdcc);
        accept(staticCall("CallWorkerChild", "build", INT, INT), gdcc);
        accept(staticCall("CallWorker", "reset", null), gdcc);

        reject(staticCall("CallWorker", "reset", INT), gdcc, "call_static_method", "result");
        reject(staticCall("CallWorker", "build", INT), gdcc, "call_static_method", "build");
        reject(staticCall("JSON", "parse_string", VARIANT, INT), facts, "call_static_method", "parse_string");
        reject(staticCall("JSON", "parse_string", STRING, STRING), facts, "call_static_method", "result");
        reject(staticCall("Color", "from_hsv", COLOR, FLOAT, FLOAT, FLOAT), facts, "call_static_method", "from_hsv");
        reject(staticCall("Node", "get_name", STRING_NAME), facts, "call_static_method", "get_name");
        reject(staticCall("MissingOwner", "parse_string", VARIANT, STRING), facts, "call_static_method", "MissingOwner");
        reject(staticCall(" JSON", "parse_string", VARIANT, STRING), facts, "call_static_method", "JSON");
        reject(staticCall("Resource", "parse_string", VARIANT, STRING), facts, "call_static_method", "parse_string");
    }

    @Test
    default void doesNotUseCoroutineDeclarationsForDirectInstanceOrStaticCalls() throws IOException {
        var owner = new GdObjectType("CallWorker");
        var ordinary = workerFacts(false);
        var suspending = workerFacts(true);
        accept(method(owner, "compute", INT, true, INT), ordinary);
        accept(staticCall("CallWorker", "build", INT, INT), ordinary);
        reject(method(owner, "compute", INT, true, INT), suspending, "call_method", "compute");
        reject(staticCall("CallWorker", "build", INT, INT), suspending, "call_static_method", "build");
    }

    @Test
    default void directGdccCallsNeedTheOrdinaryAbiRatherThanNameBasedBindability() throws IOException {
        var owner = new GdObjectType("CallWorker");
        var hidden = directWorkerFacts(function -> function.setHidden(true));
        accept(method(owner, "compute", INT, true, INT), hidden);
        accept(staticCall("CallWorker", "build", INT, INT), hidden);

        var lambda = directWorkerFacts(function -> function.setLambda(true));
        rejectMethodRoute(method(owner, "compute", INT, true, INT), lambda, "call_method", 2, "compute");
        rejectMethodRoute(staticCall("CallWorker", "build", INT, INT), lambda, "call_static_method", 1, "build");

        var capture = directWorkerFacts(function -> {
            function.setLambda(true);
            function.addCapture(new LirCaptureDef("captured", INT, new LirFunctionDef("enclosing")));
            function.setLambda(false);
            // Retain the capture but remove the flag to exercise the independent capture check.
            assertTrue(function.getCaptures().containsKey("captured"));
        });
        rejectMethodRoute(method(owner, "compute", INT, true, INT), capture, "call_method", 2, "compute");
        rejectMethodRoute(staticCall("CallWorker", "build", INT, INT), capture, "call_static_method", 1, "build");
    }

    @Test
    default void onlyTheInstanceRouteCanDispatchAnAbstractGdccDeclaration() throws IOException {
        var visibleAbstract = computeDispatchFacts(true, true, false);
        var concreteHidden = computeDispatchFacts(false, false, true);
        var hiddenAbstract = computeDispatchFacts(true, true, true);
        var concreteOwnerWithAbstractMethod = computeDispatchFacts(false, true, false);
        var abstractDeclarations = directWorkerFacts(function -> function.setAbstract(true));
        accept(callComputeThroughBase(), visibleAbstract);
        accept(callComputeThroughBase(), concreteHidden);
        rejectMethodRoute(staticCall("CallWorker", "build", INT, INT),
                abstractDeclarations, "call_static_method", 1, "build");
        assertAll(
                () -> rejectMethodRoute(callComputeThroughBase(), hiddenAbstract, "call_method", 4, "compute"),
                () -> rejectMethodRoute(
                        callComputeThroughBase(), concreteOwnerWithAbstractMethod, "call_method", 4, "compute"));
    }

    @Test
    default void directGdccCallsRejectDeclaredVarargsEvenWithAnEmptyTail() throws IOException {
        var owner = new GdObjectType("CallWorker");
        var variadic = directWorkerFacts(function -> function.setVararg(true));
        rejectMethodRoute(method(owner, "compute", INT, true, INT), variadic, "call_method", 2, "compute");
        rejectMethodRoute(method(owner, "compute", INT, true, INT, VARIANT), variadic, "call_method", 2, "compute");
        rejectMethodRoute(staticCall("CallWorker", "build", INT, INT), variadic, "call_static_method", 1, "build");
        rejectMethodRoute(staticCall("CallWorker", "build", INT, INT, VARIANT), variadic, "call_static_method", 1, "build");
    }

    @Test
    default void extensionVarargsStillAcceptEmptyAndMaterializedVariantTails() throws IOException {
        var facts = callFacts();
        var node = new GdObjectType("Node");
        var signal = new GdSignalType(List.of(INT));
        accept(method(node, "call_deferred", VARIANT, true, STRING_NAME), facts);
        accept(method(node, "call_deferred", VARIANT, true, STRING_NAME, VARIANT), facts);
        accept(method(signal, "emit", null, false), facts);
        accept(method(signal, "emit", null, false, VARIANT), facts);
        accept(global("print", null, VARIANT), facts);
        accept(global("print", null, VARIANT, VARIANT), facts);
    }

    @Test
    default void concreteBuiltinReceiverKeepsItsDomainWhenTheTextOwnerIsAmbiguous() throws IOException {
        var registry = new ClassRegistry(ExtensionApiLoader.loadDefault());
        var gdccArray = new LirClassDef("Array", "Object");
        var staticSize = new LirFunctionDef("size");
        staticSize.setStatic(true);
        staticSize.setReturnType(INT);
        gdccArray.addFunction(staticSize);
        registry.addGdccClass(gdccArray);
        var facts = HirInstructionFacts.fromClassRegistry(registry);

        accept(method(new GdArrayType(INT), "size", INT, false), facts);
        accept(method(new GdArrayType(VARIANT), "size", INT, false), facts);
        reject(staticCall("Array", "size", INT), facts, "call_static_method",
                "block 'entry'", "instruction 1", "Array.size", "ambiguous canonical static owner");
        reject(method(new GdArrayType(new GdObjectType("MissingMemberClass")), "size", INT, false),
                facts, "call_method", "block 'entry'", "instruction 1", "size", "builtin method receiver");
    }

    @Test
    default void extensionUtilityDefaultsMustBeASuffixAndNeverFillInCallOperands() {
        var fixed = new ExtensionFunctionArgument("value", "int", null, null);
        var firstDefault = new ExtensionFunctionArgument("start", "int", "0", null);
        var secondDefault = new ExtensionFunctionArgument("count", "int", "1", null);
        var blankDefault = new ExtensionFunctionArgument("count", "int", "  ", null);
        var api = new ExtensionAPI(null, List.of(), List.of(), List.of(), List.of(
                new ExtensionUtilityFunction("suffix_utility", "int", "math", true, 1,
                        List.of(fixed, firstDefault, secondDefault)),
                new ExtensionUtilityFunction("non_suffix_utility", "int", "math", true, 2,
                        List.of(firstDefault, fixed, secondDefault)),
                new ExtensionUtilityFunction("blank_default_utility", "int", "math", true, 3,
                        List.of(fixed, firstDefault, blankDefault))
        ), List.of(), List.of(), List.of(), List.of());
        var facts = HirInstructionFacts.fromClassRegistry(new ClassRegistry(api));

        var target = facts.findExtensionUtilitySignature("suffix_utility");
        assertNotNull(target);
        assertEquals(new CallSignature(List.of(INT, INT, INT), INT, 1, true), target.signature());
        accept(global("suffix_utility", INT, INT, INT, INT), facts);
        accept(global("suffix_utility", INT, INT, INT, INT, VARIANT), facts);
        reject(global("suffix_utility", INT, INT, INT), facts, "call_global",
                "block 'entry'", "instruction 1", "suffix_utility");
        for (var name : List.of("non_suffix_utility", "blank_default_utility")) {
            reject(global(name, INT, INT, INT, INT), facts, "call_global",
                    "block 'entry'", "instruction 1", name, "no exact extension utility route");
            assertNull(facts.findExtensionUtilitySignature(name));
        }
    }

    @Test
    default void declaredContainerParametersAndReturnsMustBeRepresentableAtTheCallBoundary() throws IOException {
        var registry = new ClassRegistry(ExtensionApiLoader.loadDefault());
        var owner = new LirClassDef("ContainerCalls", "Object");
        var rawArray = new GdArrayType(VARIANT);
        var typedArray = new GdArrayType(INT);
        var nestedArray = new GdArrayType(typedArray);
        var nestedDictionary = new GdDictionaryType(VARIANT, typedArray);
        var node = new GdObjectType("Node");
        var node2d = new GdObjectType("Node2D");
        addStaticDeclaration(owner, "consume_array", VOID, nestedArray);
        addStaticDeclaration(owner, "consume_dictionary", VOID, nestedDictionary);
        addStaticDeclaration(owner, "produce_array", nestedArray);
        addStaticDeclaration(owner, "produce_dictionary", nestedDictionary);
        addStaticDeclaration(owner, "regular", typedArray, new GdArrayType(rawArray));
        addStaticDeclaration(owner, "malformed_overload", nestedArray, node2d);
        addStaticDeclaration(owner, "malformed_overload", typedArray, node);
        var lambda = new LirFunctionDef("choose_container");
        lambda.setStatic(true);
        lambda.setLambda(true);
        lambda.setHidden(true);
        lambda.setReturnType(new GdDictionaryType(STRING, INT));
        lambda.addParameter(new LirParameterDef("node", node2d, null, lambda));
        owner.addFunction(lambda);
        addStaticDeclaration(owner, "choose_container", typedArray, node);
        registry.addGdccClass(owner);
        var facts = HirInstructionFacts.fromClassRegistry(registry);

        accept(staticCall("ContainerCalls", "regular", typedArray, new GdArrayType(rawArray)), facts);
        accept(staticCall("ContainerCalls", "regular", rawArray, new GdArrayType(rawArray)), facts);
        var candidates = facts.findStaticMethodCandidates("ContainerCalls", "choose_container");
        assertEquals(2, candidates.size());
        assertTrue(candidates.stream().anyMatch(candidate -> !candidate.hasDirectCallAbi() && !candidate.isCoroutine()
                && candidate.signature().fixedTypes().equals(List.of(node2d))));
        accept(staticCall("ContainerCalls", "choose_container", typedArray, node2d), facts);
        accept(staticCall("ContainerCalls", "choose_container", null, node2d), facts);
        assertTrue(facts.findStaticMethodCandidates("ContainerCalls", "malformed_overload").isEmpty());
        rejectMethodRoute(staticCall("ContainerCalls", "malformed_overload", typedArray, node2d),
                facts, "call_static_method", 1, "malformed_overload");
        for (var pair : List.of(
                new ContainerDeclaration("array", nestedArray),
                new ContainerDeclaration("dictionary", nestedDictionary))) {
            var consume = "consume_" + pair.suffix();
            var produce = "produce_" + pair.suffix();
            var member = pair.type() instanceof GdArrayType ? "array element" : "dictionary value";
            var invalidParameter = staticCall("ContainerCalls", consume, null, pair.type());
            var parameterFailure = assertThrows(InvalidHirFunctionException.class,
                    () -> invalidParameter.function().freeze(facts));
            assertContains(parameterFailure.getMessage(), "signature parameter 1", member, "directly nested typed container");
            assertFalse(invalidParameter.function().isFrozen());
            var invalidResult = staticCall("ContainerCalls", produce, pair.type());
            var resultFailure = assertThrows(InvalidHirFunctionException.class,
                    () -> invalidResult.function().freeze(facts));
            assertContains(resultFailure.getMessage(), "instruction 1 result", member, "directly nested typed container");
            assertFalse(invalidResult.function().isFrozen());

            assertTrue(facts.findStaticMethodCandidates("ContainerCalls", consume).isEmpty());
            assertTrue(facts.findStaticMethodCandidates("ContainerCalls", produce).isEmpty());
            var validArgument = pair.type() instanceof GdArrayType
                    ? typedArray : new GdDictionaryType(VARIANT, INT);
            rejectMethodRoute(staticCall("ContainerCalls", consume, null, validArgument),
                    facts, "call_static_method", 1, consume);
            rejectMethodRoute(staticCall("ContainerCalls", produce, null),
                    facts, "call_static_method", 1, produce);
        }
    }

    @Test
    default void containerWildcardsAndCallableSignaturesDoNotAddUnusedCallAbiChecks() throws IOException {
        var registry = new ClassRegistry(ExtensionApiLoader.loadDefault());
        var owner = new LirClassDef("ContainerCalls", "Object");
        var ghost = new GdObjectType("GhostClass");
        var arrayOfRawArrays = new GdArrayType(new GdArrayType(VARIANT));
        var callable = new GdCallableType();
        callable.arguments = List.of(arrayOfRawArrays);
        callable.returnType = arrayOfRawArrays;
        addStaticDeclaration(owner, "consume_array_handle", VOID, new GdArrayType(VARIANT));
        addStaticDeclaration(owner, "consume_nodes", VOID, new GdArrayType(new GdObjectType("Node")));
        addStaticDeclaration(owner, "consume_dictionary_values", VOID, new GdDictionaryType(VARIANT, INT));
        addStaticDeclaration(owner, "consume_dictionary_keys", VOID, new GdDictionaryType(INT, VARIANT));
        addStaticDeclaration(owner, "pass_callable_handle", callable, callable);
        registry.addGdccClass(owner);
        var facts = HirInstructionFacts.fromClassRegistry(registry);

        accept(staticCall("ContainerCalls", "consume_array_handle", null, new GdArrayType(ghost)), facts);
        accept(staticCall("ContainerCalls", "consume_nodes", null, new GdArrayType(new GdObjectType("Node2D"))), facts);
        rejectMethodRoute(staticCall("ContainerCalls", "consume_nodes", null, new GdArrayType(ghost)),
                facts, "call_static_method", 1, "consume_nodes");
        accept(staticCall("ContainerCalls", "consume_dictionary_values", null, new GdDictionaryType(ghost, INT)), facts);
        accept(staticCall("ContainerCalls", "consume_dictionary_keys", null, new GdDictionaryType(INT, ghost)), facts);
        rejectMethodRoute(staticCall("ContainerCalls", "consume_dictionary_values", null,
                new GdDictionaryType(ghost, FLOAT)), facts, "call_static_method", 1, "consume_dictionary_values");
        rejectMethodRoute(staticCall("ContainerCalls", "consume_dictionary_keys", null,
                new GdDictionaryType(FLOAT, ghost)), facts, "call_static_method", 1, "consume_dictionary_keys");
        var matchingCallable = new GdCallableType();
        matchingCallable.arguments = List.of(new GdArrayType(new GdArrayType(VARIANT)));
        matchingCallable.returnType = new GdArrayType(new GdArrayType(VARIANT));
        accept(staticCall("ContainerCalls", "pass_callable_handle", matchingCallable, matchingCallable), facts);
        var wrongCallable = new GdCallableType();
        wrongCallable.arguments = List.of(new GdArrayType(INT));
        wrongCallable.returnType = matchingCallable.returnType;
        rejectMethodRoute(staticCall("ContainerCalls", "pass_callable_handle", matchingCallable, wrongCallable),
                facts, "call_static_method", 1, "pass_callable_handle");
    }

    @Test
    default void aMethodFactMustProveOwnerDistanceKindHashAndUniqueSignature() throws IOException {
        var base = callFacts();
        var node2d = new GdObjectType("Node2D");
        var signature = new CallSignature(List.of(), STRING_NAME, 0, false);
        var real = new MethodCandidate(signature, "Node", ScopeOwnerKind.ENGINE, 2, false, false, true, true, 2002593661L);
        var valid = new CandidateFacts(base, "Node2D", "get_name", false, List.of(real));
        accept(method(node2d, "get_name", STRING_NAME, true), valid);

        for (var invalid : List.of(
                new MethodCandidate(signature, "Resource", ScopeOwnerKind.ENGINE, 2, false, false, true, true, real.methodHash()),
                new MethodCandidate(signature, "Node", ScopeOwnerKind.ENGINE, 1, false, false, true, true, real.methodHash()),
                new MethodCandidate(signature, "Node", ScopeOwnerKind.GDCC, 2, false, false, true, true, real.methodHash()),
                new MethodCandidate(signature, "Node", ScopeOwnerKind.ENGINE, 2, false, false, false, true, real.methodHash()),
                new MethodCandidate(signature, "Node", ScopeOwnerKind.ENGINE, 2, false, false, true, true, 0))) {
            var facts = new CandidateFacts(base, "Node2D", "get_name", false, List.of(invalid));
            reject(method(node2d, "get_name", STRING_NAME, true), facts, "call_method", "get_name");
        }
        var otherResult = new MethodCandidate(new CallSignature(List.of(), STRING, 0, false),
                real.declaringOwner(), real.ownerKind(), real.ownerDistance(),
                real.isCoroutine(), real.isBuiltinConst(), real.hasDirectCallAbi(), real.isBindable(), real.methodHash());
        var ambiguous = new CandidateFacts(base, "Node2D", "get_name", false, List.of(real, otherResult));
        reject(method(node2d, "get_name", STRING_NAME, true), ambiguous, "call_method", "get_name");
    }

    @Test
    default void staticVariadicCallsUseAllFixedArgumentsAndAnExplicitVariantTail() throws IOException {
        var signature = new CallSignature(List.of(INT, INT), VOID, 1, true);
        // A synthetic engine declaration exercises the static vararg route independently of the builtin metadata samples.
        var declaration = new MethodCandidate(signature, "JSON", ScopeOwnerKind.ENGINE, 0, false, false, true, true, 94L);
        var facts = new CandidateFacts(callFacts(), "JSON", "broadcast", true, List.of(declaration));
        accept(staticCall("JSON", "broadcast", null, INT, INT), facts);
        accept(staticCall("JSON", "broadcast", null, INT, INT, VARIANT), facts);
        reject(staticCall("JSON", "broadcast", null, INT), facts, "call_static_method", "broadcast");
        reject(staticCall("JSON", "broadcast", null, INT, INT, STRING), facts, "call_static_method", "broadcast");
    }

    @Test
    default void publishesOnlyTheFourExactConversionIntrinsics() {
        var facts = HirInstructionFacts.empty();
        for (var signature : List.of(
                new Intrinsic("c_int_to_float", INT, FLOAT),
                new Intrinsic("c_vector2i_to_vector2", VECTOR2I, VECTOR2),
                new Intrinsic("c_vector3i_to_vector3", VECTOR3I, VECTOR3),
                new Intrinsic("c_vector4i_to_vector4", VECTOR4I, VECTOR4))) {
            accept(intrinsic(signature.name(), signature.result(), signature.source()), facts);
        }
        reject(intrinsic("c_int_to_float", null, INT), facts, "call_intrinsic", "result");
        reject(intrinsic("c_int_to_float", INT, INT), facts, "call_intrinsic", "result");
        reject(intrinsic("c_int_to_float", FLOAT), facts, "call_intrinsic", "c_int_to_float");
        reject(intrinsic("c_int_to_float", FLOAT, INT, INT), facts, "call_intrinsic", "c_int_to_float");
        reject(intrinsic("c_vector3i_to_vector3", VECTOR3, VECTOR2I), facts, "call_intrinsic", "c_vector3i_to_vector3");
        reject(intrinsic("c_vector3i_to_vector3", VECTOR2, VECTOR3I), facts, "call_intrinsic", "result");
        reject(intrinsic("missing_intrinsic", FLOAT, INT), facts, "call_intrinsic", "missing_intrinsic");
        reject(intrinsic("gdcc.for_range_iter.init", INT, INT, INT, INT), facts,
                "call_intrinsic", "gdcc.for_range_iter.init");
    }

    @Test
    default void installedCallArgumentsAreIndependentOfTheCallersMutableList() throws IOException {
        var facts = callFacts();
        var global = callBody(VARIANT, VARIANT);
        var globalArgs = new ArrayList<>(global.arguments(0));
        assertCallSnapshot(global, new CallGlobalInsn<>(null, "print", globalArgs), globalArgs, facts);

        var method = callBody(VECTOR3, VECTOR3, FLOAT);
        var methodArgs = new ArrayList<>(method.arguments(1));
        assertCallSnapshot(method, new CallMethodInsn<>(method.definition("result", VECTOR3), "rotated",
                method.input(0), methodArgs), methodArgs, facts);

        var staticMethod = callBody(STRING);
        var staticArgs = new ArrayList<>(staticMethod.arguments(0));
        assertCallSnapshot(staticMethod, new CallStaticMethodInsn<>(staticMethod.definition("result", VARIANT),
                "JSON", "parse_string", staticArgs), staticArgs, facts);

        var intrinsic = callBody(INT);
        var intrinsicArgs = new ArrayList<>(intrinsic.arguments(0));
        assertCallSnapshot(intrinsic, new CallIntrinsicInsn<>(intrinsic.definition("result", FLOAT),
                "c_int_to_float", intrinsicArgs), intrinsicArgs, facts);
    }

    @Test
    default void variadicListRequiresDefinedSsaUsesAtEachPosition() throws IOException {
        var facts = callFacts();
        accept(global("print", null, VARIANT, VARIANT), facts);

        var attribute = callBody(VARIANT);
        invalidPrintTail(attribute, new AttributeOperand.IntValue<>(7), facts, "IntValue");

        var recursive = callBody(VARIANT);
        var inner = new VarargOperand<>(List.of(recursive.input(0)));
        invalidPrintTail(recursive, new VarargOperand<>(List.of(inner)), facts, "VarargOperand");

        var edge = callBody(VARIANT);
        var next = edge.function().allocateBlock("next");
        edge.function().addBlock(next, List.of());
        var jump = new HirEdge(next, List.of());
        edge.function().setTerminator(edge.entry(), new GotoInsn<>(jump));
        edge.function().setTerminator(next, new ReturnInsn<>(null));
        invalidPrintTail(edge, jump, facts, "HirEdge");

        var undefined = callBody(VARIANT);
        var unused = undefined.function().allocateValue("unplaced");
        invalidPrintTail(undefined, new HirUse(unused), facts, "undefined", "'unplaced'");
    }

    @Test
    default void objectMethodGuardMustBeAdjacentAndOnTheSameSsaReceiver() throws IOException {
        var facts = callFacts();
        var node = new GdObjectType("Node");
        accept(method(node, "get_name", STRING_NAME, true), facts);

        var missing = callBody(node);
        missing.append(getName(missing));
        assertMissingGuard(missing, facts, "entry", 1);

        var other = callBody(node, node);
        other.append(new AssertObjectLiveInsn<>(other.input(1)));
        other.append(getName(other));
        assertMissingGuard(other, facts, "entry", 2);

        var predecessor = callBody(node);
        var read = predecessor.function().allocateBlock("read");
        predecessor.function().addBlock(read, List.of());
        predecessor.append(new AssertObjectLiveInsn<>(predecessor.input(0)));
        predecessor.function().setTerminator(predecessor.entry(), new GotoInsn<>(new HirEdge(read, List.of())));
        predecessor.function().appendInstruction(read, getName(predecessor));
        predecessor.function().setTerminator(read, new ReturnInsn<>(null));
        assertMissingGuard(predecessor, facts, "read", 1);
    }

    @Test
    default void aSideEffectingCallDoesNotPreserveAnOlderReceiverGuard() throws IOException {
        var facts = callFacts();
        var body = callBody(new GdObjectType("Node"));
        var receiver = body.input(0);
        var guard = new AssertObjectLiveInsn<>(receiver);
        var release = new CallMethodInsn<>(null, "queue_free", receiver, List.of());
        var read = getName(body);
        body.append(guard);
        body.append(release);
        body.append(read);
        assertMissingGuard(body, facts, "entry", 3);

        body.function().insertInstruction(body.entry(), 2, new AssertObjectLiveInsn<>(receiver));
        accept(body, facts);
        assertEquals(List.of(guard, release, guard, read), body.instructions());
    }

    private static HirInstructionFacts callFacts() throws IOException {
        return HirInstructionFacts.fromClassRegistry(new ClassRegistry(ExtensionApiLoader.loadDefault()));
    }

    private static HirInstructionFacts workerFacts(boolean coroutine) throws IOException {
        return directWorkerFacts(function -> function.setCoroutine(coroutine));
    }

    private static HirInstructionFacts directWorkerFacts(Consumer<LirFunctionDef> configure) throws IOException {
        var registry = new ClassRegistry(ExtensionApiLoader.loadDefault());
        var owner = new LirClassDef("CallWorker", "Node");
        var instance = new LirFunctionDef("compute");
        configure.accept(instance);
        owner.setAbstract(instance.isAbstract());
        instance.setReturnType(INT);
        instance.addParameter(new LirParameterDef("self", new GdObjectType("CallWorker"), null, instance));
        instance.addParameter(new LirParameterDef("value", INT, null, instance));
        owner.addFunction(instance);

        var build = new LirFunctionDef("build");
        build.setStatic(true);
        configure.accept(build);
        build.setReturnType(INT);
        build.addParameter(new LirParameterDef("value", INT, null, build));
        owner.addFunction(build);

        var reset = new LirFunctionDef("reset");
        reset.setStatic(true);
        owner.addFunction(reset);
        registry.addGdccClass(owner);
        registry.addGdccClass(new LirClassDef("CallWorkerChild", "CallWorker"));
        return HirInstructionFacts.fromClassRegistry(registry);
    }

    private static HirInstructionFacts computeDispatchFacts(boolean abstractOwner, boolean abstractMethod,
                                                            boolean hiddenMethod) throws IOException {
        var registry = new ClassRegistry(ExtensionApiLoader.loadDefault());
        var base = new LirClassDef("DispatchBase", "Node");
        base.setAbstract(abstractOwner);
        addComputeDeclaration(base, abstractMethod, hiddenMethod);
        var child = new LirClassDef("DispatchChild", base.getName());
        addComputeDeclaration(child, false, false);
        registry.addGdccClass(base);
        registry.addGdccClass(child);
        return HirInstructionFacts.fromClassRegistry(registry);
    }

    private static void addComputeDeclaration(LirClassDef owner, boolean isAbstract, boolean isHidden) {
        var declaration = new LirFunctionDef("compute");
        declaration.setAbstract(isAbstract);
        declaration.setHidden(isHidden);
        declaration.setReturnType(INT);
        declaration.addParameter(new LirParameterDef("self", new GdObjectType(owner.getName()), null, declaration));
        declaration.addParameter(new LirParameterDef("value", INT, null, declaration));
        if (!isAbstract) {
            declaration.addBasicBlock(new LirBasicBlock("entry", List.of(ReturnInsn.lir("value"))));
            declaration.setEntryBlockId("entry");
        }
        owner.addFunction(declaration);
    }

    private static CallBody callComputeThroughBase() {
        var body = callBody(INT);
        var child = body.definition("child", new GdObjectType("DispatchChild"));
        var base = body.definition("base", new GdObjectType("DispatchBase"));
        var receiver = new HirUse(base.id());
        body.append(new ConstructObjectInsn<>(child, "DispatchChild"));
        body.append(new ObjectCastInsn<>(base, "DispatchBase", new HirUse(child.id())));
        body.append(new AssertObjectLiveInsn<>(receiver));
        body.append(new CallMethodInsn<>(body.definition("result", INT), "compute", receiver, body.arguments(0)));
        return body;
    }

    private static void addStaticDeclaration(LirClassDef owner, String name, GdType output, GdType... inputs) {
        var declaration = new LirFunctionDef(name);
        declaration.setStatic(true);
        declaration.setReturnType(output);
        for (var index = 0; index < inputs.length; index++) {
            declaration.addParameter(new LirParameterDef("arg" + index, inputs[index], null, declaration));
        }
        owner.addFunction(declaration);
    }

    private static CallBody global(String name, @Nullable GdType output, GdType... inputs) {
        var body = callBody(inputs);
        body.append(new CallGlobalInsn<>(body.result(output), name, body.arguments(0)));
        return body;
    }

    private static CallBody method(GdType receiver, String name, @Nullable GdType output,
                                   boolean guard, GdType... args) {
        var types = new ArrayList<GdType>(args.length + 1);
        types.add(receiver);
        types.addAll(List.of(args));
        var body = callBody(types.toArray(GdType[]::new));
        if (guard) {
            body.append(new AssertObjectLiveInsn<>(body.input(0)));
        }
        body.append(new CallMethodInsn<>(body.result(output), name, body.input(0), body.arguments(1)));
        return body;
    }

    private static CallBody staticCall(String owner, String name, @Nullable GdType output, GdType... inputs) {
        var body = callBody(inputs);
        body.append(new CallStaticMethodInsn<>(body.result(output), owner, name, body.arguments(0)));
        return body;
    }

    private static CallBody intrinsic(String name, @Nullable GdType output, GdType... inputs) {
        var body = callBody(inputs);
        body.append(new CallIntrinsicInsn<>(body.result(output), name, body.arguments(0)));
        return body;
    }

    private static CallBody callBody(GdType... types) {
        var function = HirFunction.create("callFixture", new HirFunctionSignature(List.of(types), VOID));
        var entry = function.allocateBlock("entry");
        var parameters = new ArrayList<HirDef>(types.length);
        for (var type : types) {
            var name = parameters.isEmpty() && type instanceof GdObjectType ? "self" : "arg" + parameters.size();
            parameters.add(new HirDef(function.allocateValue(name), type));
        }
        function.addBlock(entry, parameters);
        function.setEntryBlock(entry);
        function.setTerminator(entry, new ReturnInsn<>(null));
        return new CallBody(function, entry, parameters.stream().map(def -> new HirUse(def.id())).toList());
    }

    private static CallMethodInsn<Hir> getName(CallBody body) {
        return new CallMethodInsn<>(body.definition("name", STRING_NAME), "get_name", body.input(0), List.of());
    }

    private static void invalidPrintTail(CallBody body, Operand<Hir> tail, HirInstructionFacts facts,
                                         String... fragments) {
        body.append(new CallGlobalInsn<>(null, "print", List.of(body.input(0), tail)));
        var message = reject(body, facts, "call_global", fragments);
        assertContains(message, "block 'entry'", "instruction 1", "argument 2");
    }

    private static void assertCallSnapshot(CallBody body, HirInstruction<Hir> call, List<Operand<Hir>> mutable,
                                           HirInstructionFacts facts) {
        var expected = List.copyOf(mutable);
        body.append(call);
        mutable.clear();
        mutable.add(new AttributeOperand.IntValue<>(42));
        var installed = body.instructions().getFirst();
        var actual = switch (installed) {
            case CallGlobalInsn<Hir> global -> global.args();
            case CallMethodInsn<Hir> method -> method.args();
            case CallStaticMethodInsn<Hir> staticMethod -> staticMethod.args();
            case CallIntrinsicInsn<Hir> intrinsic -> intrinsic.args();
            default -> throw new AssertionError("Expected an installed call, got " + installed);
        };
        assertEquals(expected, actual);
        assertThrows(UnsupportedOperationException.class, actual::clear);
        accept(body, facts);
        assertEquals(List.of(installed), body.instructions());
    }

    private static void assertMissingGuard(CallBody body, HirInstructionFacts facts, String block, int instruction) {
        var message = reject(body, facts, "call_method", "assert_object_live");
        assertContains(message, "block '" + block + "'", "instruction " + instruction);
    }

    private static void rejectMethodRoute(CallBody body, HirInstructionFacts facts, String opcode,
                                          int instruction, String member) {
        reject(body, facts, opcode, "block 'entry'", "instruction " + instruction, member, "no unique exact call route");
    }

    private static void accept(CallBody body, HirInstructionFacts facts) {
        assertSame(body.function(), body.function().freeze(facts));
        assertTrue(body.function().isFrozen());
    }

    private static String reject(CallBody body, HirInstructionFacts facts, String opcode, String... fragments) {
        var failure = assertThrows(InvalidHirFunctionException.class, () -> body.function().freeze(facts));
        assertFalse(body.function().isFrozen());
        var message = failure.getMessage();
        assertNotNull(message);
        assertContains(message, "'callFixture'", opcode);
        assertContains(message, fragments);
        return message;
    }

    private static void assertContains(String message, String... fragments) {
        for (var fragment : fragments) {
            assertTrue(message.contains(fragment), () -> "Missing '" + fragment + "' in: " + message);
        }
    }

    /// @param name the canonical intrinsic name
    /// @param source the sole input type
    /// @param result the required result type
    record Intrinsic(String name, GdType source, GdType result) {
    }

    /// @param suffix the operation's container family name
    /// @param type the full declared container type
    record ContainerDeclaration(String suffix, GdType type) {
    }

    /// @param function the editable function
    /// @param entry the block that receives the call
    /// @param inputs the entry parameters in declaration order
    record CallBody(HirFunction function, BlockId entry, List<HirUse> inputs) {
        HirUse input(int index) {
            return inputs.get(index);
        }

        List<Operand<Hir>> arguments(int from) {
            return List.copyOf(inputs.subList(from, inputs.size()));
        }

        HirDef definition(String name, GdType type) {
            return new HirDef(function.allocateValue(name), type);
        }

        @Nullable HirDef result(@Nullable GdType type) {
            return type == null ? null : definition("result", type);
        }

        void append(HirInstruction<Hir> instruction) {
            function.appendInstruction(entry, instruction);
        }

        List<HirInstruction<Hir>> instructions() {
            return function.blocks().getFirst().instructions();
        }
    }

    /// @param base the complete canonical class facts
    /// @param owner the canonical name received by the overridden lookup
    /// @param member the name received by the overridden lookup
    /// @param isStatic whether the fixture supplies static instead of instance candidates
    /// @param candidates the declarations for this one test lookup
    record CandidateFacts(HirInstructionFacts base, String owner, String member, boolean isStatic,
                          List<MethodCandidate> candidates) implements HirInstructionFacts {
        @Override
        public boolean isAmbiguousTypeName(@NotNull String canonicalName) {
            return base.isAmbiguousTypeName(canonicalName);
        }

        @Override
        public @Nullable String findObjectSuperclass(@NotNull String canonicalName) {
            return base.findObjectSuperclass(canonicalName);
        }

        @Override
        public @Nullable ObjectClass findObjectClass(@NotNull String canonicalName) {
            return base.findObjectClass(canonicalName);
        }

        @Override
        public @NotNull List<MethodCandidate> findInstanceMethodCandidates(@NotNull GdType receiver, @NotNull String name) {
            if (!isStatic && receiver instanceof GdObjectType(var className) && owner.equals(className) && member.equals(name)) {
                return candidates;
            }
            return base.findInstanceMethodCandidates(receiver, name);
        }

        @Override
        public @NotNull List<MethodCandidate> findStaticMethodCandidates(@NotNull String canonicalOwner,
                                                                        @NotNull String name) {
            return isStatic && owner.equals(canonicalOwner) && member.equals(name)
                    ? candidates : base.findStaticMethodCandidates(canonicalOwner, name);
        }

        @Override
        public @Nullable GdType resolveUnaryOperatorReturnType(@NotNull GodotOperator op, @NotNull GdType operand) {
            return base.resolveUnaryOperatorReturnType(op, operand);
        }

        @Override
        public @Nullable GdType resolveBinaryOperatorReturnType(
                @NotNull GodotOperator op, @NotNull GdType left, @NotNull GdType right) {
            return base.resolveBinaryOperatorReturnType(op, left, right);
        }
    }
}
