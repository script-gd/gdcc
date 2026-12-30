package gd.script.gdcc.backend.c.gen;

import gd.script.gdcc.backend.CodegenContext;
import gd.script.gdcc.backend.ProjectInfo;
import gd.script.gdcc.enums.GodotVersion;
import gd.script.gdcc.gdextension.ExtensionApiLoader;
import gd.script.gdcc.insn.AssertObjectLiveInsn;
import gd.script.gdcc.insn.LirInstruction;
import gd.script.gdcc.insn.Phase.Lir;
import gd.script.gdcc.insn.ReturnInsn;
import gd.script.gdcc.lir.LirBasicBlock;
import gd.script.gdcc.lir.LirClassDef;
import gd.script.gdcc.lir.LirFunctionDef;
import gd.script.gdcc.lir.LirModule;
import gd.script.gdcc.lir.LirParameterDef;
import gd.script.gdcc.lir.LirPropertyDef;
import gd.script.gdcc.scope.ClassRegistry;
import gd.script.gdcc.type.GdFloatType;
import gd.script.gdcc.type.GdFloatVectorType;
import gd.script.gdcc.type.GdIntType;
import gd.script.gdcc.type.GdObjectType;
import gd.script.gdcc.type.GdType;
import gd.script.gdcc.type.GdVariantType;
import gd.script.gdcc.type.GdVoidType;
import org.junit.jupiter.params.provider.Arguments;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

final class PropertyAccessFixtures {
    private PropertyAccessFixtures() {
    }

    static Stream<Arguments> invalidRawMembers() {
        return Stream.of(
                Arguments.of(new GdObjectType("AccessRoot"), "shared_count", GdIntType.INT),
                Arguments.of(new GdObjectType("AccessRoot"), "process_mode", GdIntType.INT),
                Arguments.of(new GdObjectType("Node"), "process_mode", GdIntType.INT),
                Arguments.of(GdFloatVectorType.VECTOR2, "x", GdFloatType.FLOAT),
                Arguments.of(new GdObjectType("UnknownReceiver"), "score", GdIntType.INT),
                Arguments.of(GdVariantType.VARIANT, "score", GdIntType.INT));
    }

    /// The intermediate override and its sibling both inherit the root slot. Only the
    /// intermediate receiver has a more derived override and needs indirect dispatch.
    static String generateAccess(GdType receiverType, GdType valueType, LirInstruction<Lir> operation) throws IOException {
        return generateAccess(receiverType, valueType, operation, GdIntType.INT, GdIntType.INT,
                GdIntType.INT, GdVoidType.VOID);
    }

    static String generateAccess(GdType receiverType, GdType valueType, LirInstruction<Lir> operation,
                                 GdType propertyType, GdType getterResult, GdType setterParam,
                                 GdType setterResult) throws IOException {
        var root = new LirClassDef("AccessRoot", "Node");
        root.addProperty(new LirPropertyDef("score", propertyType, false, null, "read_score", "write_score", Map.of()));
        root.addProperty(new LirPropertyDef("missing", GdIntType.INT, false, null, "missing_get", "missing_set", Map.of()));
        root.addProperty(new LirPropertyDef("shared_count", GdIntType.INT, true, null, null, null, Map.of()));
        var mid = new LirClassDef("AccessMid", "AccessRoot");
        var leaf = new LirClassDef("AccessLeaf", "AccessMid");
        var sibling = new LirClassDef("AccessSibling", "AccessRoot");
        var child = new LirClassDef("AccessChild", "AccessLeaf");
        for (var owner : List.of(root, mid, leaf)) {
            var getter = new LirFunctionDef("read_score");
            getter.setReturnType(getterResult);
            getter.addParameter(new LirParameterDef("self", new GdObjectType(owner.getName()), null, getter));
            owner.addFunction(getter);
            var setter = new LirFunctionDef("write_score");
            setter.setReturnType(setterResult);
            setter.addParameter(new LirParameterDef("self", new GdObjectType(owner.getName()), null, setter));
            setter.addParameter(new LirParameterDef("value", setterParam, null, setter));
            owner.addFunction(setter);
        }

        var probe = new LirFunctionDef("probe", "entry");
        probe.setStatic(true);
        probe.setReturnType(GdVoidType.VOID);
        probe.addParameter(new LirParameterDef("obj", receiverType, null, probe));
        probe.addParameter(new LirParameterDef("value", valueType, null, probe));
        probe.createAndAddVariable("result", valueType);
        var entry = new LirBasicBlock("entry");
        if (receiverType instanceof GdObjectType) {
            entry.appendInstruction(AssertObjectLiveInsn.lir("obj"));
        }
        entry.appendInstruction(operation);
        entry.appendInstruction(ReturnInsn.lir(null));
        probe.addBasicBlock(entry);
        root.addFunction(probe);

        var codegen = new CCodegen();
        var project = new ProjectInfo("access", GodotVersion.V451, Path.of(".")) {
        };
        codegen.prepare(new CodegenContext(project, new ClassRegistry(ExtensionApiLoader.loadDefault())),
                new LirModule("access", List.of(root, mid, leaf, sibling, child)));
        return codegen.generateFuncBody(root, probe);
    }
}
