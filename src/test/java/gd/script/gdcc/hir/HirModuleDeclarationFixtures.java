package gd.script.gdcc.hir;

import gd.script.gdcc.exception.InvalidHirModuleException;
import gd.script.gdcc.insn.ConstructObjectInsn;
import gd.script.gdcc.insn.HirDef;
import gd.script.gdcc.insn.HirOwnership;
import gd.script.gdcc.insn.HirUse;
import gd.script.gdcc.insn.LiteralIntInsn;
import gd.script.gdcc.insn.ReturnInsn;
import gd.script.gdcc.type.GdCallableType;
import gd.script.gdcc.type.GdContainerType;
import gd.script.gdcc.type.GdIntType;
import gd.script.gdcc.type.GdObjectType;
import gd.script.gdcc.type.GdSignalType;
import gd.script.gdcc.type.GdStringLikeType;
import gd.script.gdcc.type.GdType;
import gd.script.gdcc.type.GdVariantType;
import gd.script.gdcc.type.GdVoidType;
import gd.script.gdcc.type.GdccCoroStateType;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class HirModuleDeclarationFixtures {
    private HirModuleDeclarationFixtures() {
    }


    // These defaults describe test inputs only. HIR definitions carry explicit ownership.
    static @Nullable HirOwnership ownership(GdType type) {
        return switch (type) {
            case GdVoidType _ -> null;
            case GdObjectType _, GdStringLikeType _, GdContainerType _, GdCallableType _, GdSignalType _,
                 GdVariantType _, GdccCoroStateType _ -> HirOwnership.OWNED;
            default -> HirOwnership.TRIVIAL;
        };
    }

    static HirClass hirClass(String name, String parent, boolean isAbstract, HirFunctionDecl... functions) {
        return new HirClass(name, parent, isAbstract, false, null, null, List.of(), List.of(), List.of(),
                List.of(functions));
    }

    static HirFunctionDecl function(String name, boolean isStatic, boolean isAbstract, boolean isVararg,
                                    boolean isHidden, GdType result, HirParameter... parameters) {
        return new HirFunctionDecl(name, isStatic, isAbstract, isVararg, isHidden, List.of(), List.of(parameters),
                result, ownership(result), null);
    }

    static HirParameter parameter(String name, GdType type) {
        return new HirParameter(name, type, Objects.requireNonNull(ownership(type)), null);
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

    static void rejectModule(HirModuleBuilder builder, String... fragments) {
        var error = assertThrows(InvalidHirModuleException.class, builder::finish);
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
        for (var capture : function.captures()) {
            parameters.add(new HirDef(editor.allocateValue(capture.name()), capture.type(), capture.ownership()));
        }
        for (var parameter : function.parameters()) {
            parameters.add(new HirDef(editor.allocateValue(parameter.name()), parameter.type(), parameter.ownership()));
        }
        var result = function.returnType();
        var definition = result instanceof GdVoidType ? null :
                new HirDef(editor.allocateValue("result"), result, Objects.requireNonNull(function.returnOwnership()));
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
