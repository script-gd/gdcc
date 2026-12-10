package gd.script.gdcc.hir;

import gd.script.gdcc.exception.InvalidHirModuleException;
import gd.script.gdcc.gdextension.ExtensionApiLoader;
import gd.script.gdcc.insn.ConstructObjectInsn;
import gd.script.gdcc.insn.HirDef;
import gd.script.gdcc.insn.HirUse;
import gd.script.gdcc.insn.LiteralIntInsn;
import gd.script.gdcc.insn.ReturnInsn;
import gd.script.gdcc.scope.ClassRegistry;
import gd.script.gdcc.type.GdIntType;
import gd.script.gdcc.type.GdObjectType;
import gd.script.gdcc.type.GdType;
import gd.script.gdcc.type.GdVoidType;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class HirModuleDeclarationFixtures {
    private HirModuleDeclarationFixtures() {
    }

    static ClassRegistry externalRegistry() throws IOException {
        return new ClassRegistry(ExtensionApiLoader.loadDefault());
    }

    static HirInstructionFacts externalFacts() throws IOException {
        var registry = externalRegistry();
        registry.freeze();
        return HirInstructionFacts.fromClassRegistry(registry);
    }

    static HirClass hirClass(String name, String parent, boolean isAbstract, HirFunctionDecl... functions) {
        return new HirClass(name, parent, isAbstract, false, null, null, List.of(), List.of(), List.of(),
                List.of(functions));
    }

    static HirFunctionDecl function(String name, boolean isStatic, boolean isAbstract, boolean isVararg,
                                    boolean isHidden, GdType result, HirParameter... parameters) {
        return new HirFunctionDecl(name, isStatic, isAbstract, isVararg, isHidden, List.of(), List.of(parameters),
                result, null);
    }

    static HirParameter parameter(String name, GdType type) {
        return new HirParameter(name, type, null);
    }

    static HirParameter receiver(String owner) {
        return parameter("receiver", new GdObjectType(owner));
    }

    static HirProperty property(String name, GdType type, boolean isStatic,
                                @Nullable String init, @Nullable String getter, @Nullable String setter) {
        return new HirProperty(name, type, isStatic, List.of(), init, getter, setter);
    }

    static HirModuleBuilder withSimpleBodies(String name, HirClass... classes) {
        var builder = new HirModuleBuilder(name);
        for (var owner : classes) {
            builder.addClass(owner);
        }
        for (var owner : classes) {
            for (var function : owner.functions()) {
                if (!function.isAbstract() && function.body() == null) {
                    builder.defineBody(owner.name(), function.name(), editor -> writeSimpleBody(editor, function));
                }
            }
        }
        return builder;
    }

    static HirClass requireClass(HirModule module, String name) {
        var owner = module.findClass(name);
        assertNotNull(owner, name);
        return owner;
    }

    static HirFunctionDecl requireFunction(HirClass owner, String name) {
        return owner.functions().stream().filter(function -> function.name().equals(name)).findFirst().orElseThrow();
    }

    static void rejectModule(HirModuleBuilder builder, HirInstructionFacts facts, String... fragments) {
        var error = assertThrows(InvalidHirModuleException.class, () -> builder.finish(facts));
        var message = error.getMessage();
        assertNotNull(message);
        for (var fragment : fragments) {
            assertTrue(message.toLowerCase(Locale.ROOT).contains(fragment.toLowerCase(Locale.ROOT)),
                    () -> "Missing '" + fragment + "' in: " + message);
        }
    }

    private static void writeSimpleBody(HirModuleBuilder.BodyEditor editor, HirFunctionDecl function) {
        var entry = editor.allocateBlock("entry");
        var parameters = new ArrayList<HirDef>();
        for (var parameter : function.parameters()) {
            parameters.add(new HirDef(editor.allocateValue(parameter.name()), parameter.type()));
        }
        var result = function.returnType();
        var definition = result instanceof GdVoidType ? null : new HirDef(editor.allocateValue("result"), result);
        editor.addBlock(entry, parameters);
        editor.setEntryBlock(entry);
        if (definition == null) {
            editor.setTerminator(entry, new ReturnInsn<>(null));
            return;
        }
        switch (result) {
            case GdIntType _ -> editor.appendInstruction(entry, new LiteralIntInsn<>(definition, 7));
            case GdObjectType(var name) -> editor.appendInstruction(entry, new ConstructObjectInsn<>(definition, name));
            default -> throw new AssertionError("No simple body for " + result);
        }
        editor.setTerminator(entry, new ReturnInsn<>(new HirUse(definition.id())));
    }
}
