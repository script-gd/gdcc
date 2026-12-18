package gd.script.gdcc.frontend.sema.analyzer.support;

import gd.script.gdcc.enums.GodotOperator;
import gd.script.gdcc.gdextension.ExtensionAPI;
import gd.script.gdcc.gdextension.ExtensionBuiltinClass;
import gd.script.gdcc.gdextension.ExtensionBuiltinClass.ClassOperator;
import gd.script.gdcc.scope.ClassRegistry;
import gd.script.gdcc.type.GdIntType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;

class FrontendBuiltinOperatorMetadataPolicyTest {
    @ParameterizedTest(name = "{0} then {1}: frontend resolves {2}")
    @CsvSource({"int, float, int", "float, int, float", "UnresolvedType, int, int"})
    void frontendKeepsFirstResolvableEntry(
            String firstReturnType, String secondReturnType, String frontendReturnType) {
        var registry = registryWithIntOperators(List.of(intAdd(firstReturnType), intAdd(secondReturnType)));
        var operand = GdIntType.INT;
        var frontendResult = FrontendBuiltinOperatorSupport.resolveBinaryExactReturnType(
                registry, GodotOperator.ADD, operand, operand);

        assertNotNull(frontendResult);
        assertEquals(frontendReturnType, frontendResult.getTypeName());
    }

    @Test
    void acceptsOneMatchingSignatureAmongDifferentOperatorAndOperandKeys() {
        var registry = registryWithIntOperators(List.of(
                new ClassOperator("unary+", null, "int"),
                new ClassOperator("+", "float", "float"),
                intAdd("int")
        ));
        var operand = GdIntType.INT;

        assertInstanceOf(GdIntType.class, FrontendBuiltinOperatorSupport.resolveBinaryExactReturnType(
                registry, GodotOperator.ADD, operand, operand));
    }

    private static ClassOperator intAdd(String returnType) {
        return new ClassOperator("+", "int", returnType);
    }

    private static ClassRegistry registryWithIntOperators(List<ClassOperator> operators) {
        var builtin = new ExtensionBuiltinClass(
                "int", false, operators, List.of(), List.of(), List.of(), List.of(), List.of());
        return new ClassRegistry(new ExtensionAPI(
                null, List.of(), List.of(), List.of(), List.of(), List.of(builtin), List.of(), List.of(), List.of()));
    }
}
