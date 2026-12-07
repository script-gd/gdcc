package gd.script.gdcc.frontend.sema.analyzer.support;

import gd.script.gdcc.enums.GodotOperator;
import gd.script.gdcc.exception.InvalidHirFunctionException;
import gd.script.gdcc.gdextension.ExtensionAPI;
import gd.script.gdcc.gdextension.ExtensionApiLoader;
import gd.script.gdcc.gdextension.ExtensionBuiltinClass;
import gd.script.gdcc.gdextension.ExtensionBuiltinClass.ClassOperator;
import gd.script.gdcc.gdextension.ExtensionGdClass;
import gd.script.gdcc.hir.HirFunction;
import gd.script.gdcc.hir.HirFunctionBuilder;
import gd.script.gdcc.hir.HirFunctionSignature;
import gd.script.gdcc.hir.HirInstructionFacts;
import gd.script.gdcc.insn.BinaryOpInsn;
import gd.script.gdcc.insn.HirDef;
import gd.script.gdcc.insn.HirUse;
import gd.script.gdcc.insn.ReturnInsn;
import gd.script.gdcc.lir.LirClassDef;
import gd.script.gdcc.scope.ClassRegistry;
import gd.script.gdcc.type.GdArrayType;
import gd.script.gdcc.type.GdFloatVectorType;
import gd.script.gdcc.type.GdIntType;
import gd.script.gdcc.type.GdObjectType;
import gd.script.gdcc.type.GdVariantType;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.io.IOException;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FrontendBuiltinOperatorMetadataPolicyTest {
    @ParameterizedTest(name = "{0} then {1}: frontend resolves {2}, HIR rejects")
    @CsvSource({"int, float, int", "float, int, float", "UnresolvedType, int, int"})
    void frontendKeepsFirstResolvableEntryButHirRequiresUniqueSignature(
            String firstReturnType, String secondReturnType, String frontendReturnType) {
        var registry = registryWithIntOperators(List.of(intAdd(firstReturnType), intAdd(secondReturnType)));
        var operand = GdIntType.INT;
        var frontendResult = FrontendBuiltinOperatorSupport.resolveBinaryExactReturnType(
                registry, GodotOperator.ADD, operand, operand);

        assertNotNull(frontendResult);
        assertEquals(frontendReturnType, frontendResult.getTypeName());
        assertNull(HirInstructionFacts.fromClassRegistry(registry)
                .resolveBinaryOperatorReturnType(GodotOperator.ADD, operand, operand));
    }

    @Test
    void bothAcceptOneMatchingSignatureAmongDifferentOperatorAndOperandKeys() {
        var registry = registryWithIntOperators(List.of(
                new ClassOperator("unary+", null, "int"),
                new ClassOperator("+", "float", "float"),
                intAdd("int")
        ));
        var operand = GdIntType.INT;

        assertInstanceOf(GdIntType.class, FrontendBuiltinOperatorSupport.resolveBinaryExactReturnType(
                registry, GodotOperator.ADD, operand, operand));
        assertInstanceOf(GdIntType.class, HirInstructionFacts.fromClassRegistry(registry)
                .resolveBinaryOperatorReturnType(GodotOperator.ADD, operand, operand));
    }

    @ParameterizedTest
    @CsvSource({"Node2D, CanvasItem", "Error,"})
    void classFactsRejectEngineOrEnumNamesSharedWithAScriptClass(String name, @Nullable String engineParent)
            throws IOException {
        var registry = new ClassRegistry(ExtensionApiLoader.loadDefault());
        var facts = HirInstructionFacts.fromClassRegistry(registry);
        assertEquals(engineParent != null, registry.isGdClass(name));
        assertEquals(engineParent == null, registry.isGlobalEnum(name));
        assertFalse(facts.isAmbiguousTypeName(name));
        assertEquals(engineParent, facts.findObjectSuperclass(name));

        registry.addGdccClass(new LirClassDef(name, "Object"));

        assertTrue(registry.isGdccClass(name));
        assertTrue(facts.isAmbiguousTypeName(name));
        assertNull(facts.findObjectSuperclass(name));
        assertFalse(facts.isAmbiguousTypeName("UnregisteredHirTestClass"));
        assertNull(facts.findObjectSuperclass("UnregisteredHirTestClass"));
    }

    @Test
    void freezesRawArrayResultFromShippedOperatorMetadata() throws IOException {
        var facts = HirInstructionFacts.fromClassRegistry(new ClassRegistry(ExtensionApiLoader.loadDefault()));
        assertTrue(freezeArrayAdd(new GdArrayType(GdVariantType.VARIANT), facts).isFrozen());
    }

    @Test
    void freezesAnExactStructuredReturnWithAKnownLeafChain() throws IOException {
        var classes = ExtensionApiLoader.loadDefault().classes();
        var facts = HirInstructionFacts.fromClassRegistry(registryWithArrayAdd("Array[Node]", classes));
        var arrayOfNode = new GdArrayType(new GdObjectType("Node"));
        assertTrue(freezeArrayAdd(arrayOfNode, facts).isFrozen());

        var noncanonical = HirInstructionFacts.fromClassRegistry(registryWithArrayAdd("Array[ Node ]", classes));
        assertUnsupportedArrayAdd(arrayOfNode, noncanonical);
    }

    @ParameterizedTest
    @CsvSource({"Vector2, Object", "Object,", "BrokenLeaf, MissingParent"})
    void rejectsStructuredReturnsWithAmbiguousOrUnverifiedLeaves(String name, @Nullable String parent) {
        var registry = registryWithArrayAdd("Array[" + name + "]", List.of());
        if (parent != null) {
            registry.addGdccClass(new LirClassDef(name, parent));
        }
        var facts = HirInstructionFacts.fromClassRegistry(registry);
        var collidesWithBuiltin = name.equals("Vector2");
        if (collidesWithBuiltin) {
            assertTrue(facts.isAmbiguousTypeName(name));
        } else {
            assertEquals(parent, facts.findObjectSuperclass(name));
            if (parent != null) {
                assertNull(facts.findObjectSuperclass(parent));
            }
        }
        var element = collidesWithBuiltin ? GdFloatVectorType.VECTOR2 : new GdObjectType(name);
        assertUnsupportedArrayAdd(new GdArrayType(element), facts);
    }

    private static void assertUnsupportedArrayAdd(GdArrayType resultType, HirInstructionFacts facts) {
        var failure = assertThrows(InvalidHirFunctionException.class, () -> freezeArrayAdd(resultType, facts));
        assertTrue(failure.getMessage().contains("instruction 1 (binary_op): unsupported static signature"
                + " for binary operator ADD on Array[Variant] and Array[Variant]"), failure::getMessage);
    }

    private static HirFunction freezeArrayAdd(GdArrayType resultType, HirInstructionFacts facts) {
        var operandType = new GdArrayType(GdVariantType.VARIANT);
        var builder = new HirFunctionBuilder("arrayAdd", new HirFunctionSignature(
                List.of(operandType, operandType), resultType));
        var entry = builder.allocateBlock("entry");
        var left = builder.allocateValue("left");
        var right = builder.allocateValue("right");
        var result = builder.allocateValue("result");
        builder.addBlock(entry, List.of(new HirDef(left, operandType), new HirDef(right, operandType)));
        builder.setEntryBlock(entry);
        builder.appendInstruction(entry, new BinaryOpInsn<>(
                new HirDef(result, resultType), GodotOperator.ADD, new HirUse(left), new HirUse(right)));
        builder.setTerminator(entry, new ReturnInsn<>(new HirUse(result)));
        return builder.finish(facts);
    }

    private static ClassOperator intAdd(String returnType) {
        return new ClassOperator("+", "int", returnType);
    }

    private static ClassRegistry registryWithIntOperators(List<ClassOperator> operators) {
        return registryWithOperatorTable("int", operators, List.of());
    }

    private static ClassRegistry registryWithArrayAdd(String returnType, List<ExtensionGdClass> classes) {
        return registryWithOperatorTable("Array", List.of(new ClassOperator("+", "Array", returnType)), classes);
    }

    private static ClassRegistry registryWithOperatorTable(
            String owner, List<ClassOperator> operators, List<ExtensionGdClass> classes) {
        var builtin = new ExtensionBuiltinClass(
                owner, false, operators, List.of(), List.of(), List.of(), List.of(), List.of());
        return new ClassRegistry(new ExtensionAPI(
                null, List.of(), List.of(), List.of(), List.of(), List.of(builtin), classes, List.of(), List.of()));
    }
}
