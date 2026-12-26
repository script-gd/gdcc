package gd.script.gdcc.backend.c.gen.binding;

import gd.script.gdcc.enums.GodotVersion;
import gd.script.gdcc.gdextension.ExtensionAPI;
import gd.script.gdcc.gdextension.ExtensionGdClass;
import org.jetbrains.annotations.NotNull;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

final class FixedGodotBindings {
    private static final @NotNull List<FixedFunction> FUNCTIONS = List.of(
            new FixedFunction("Engine", "singleton", "godot_Engine_singleton", "godot_Engine *", List.of()),
            new FixedFunction("Engine", "is_editor_hint", "godot_Engine_is_editor_hint", "godot_bool",
                    List.of(new FixedParam("self", "godot_Engine *", GodotBindingSymbol.Abi.MUTABLE_TYPE_PTR))),
            new FixedFunction("ClassDB", "singleton", "godot_ClassDB_singleton", "godot_ClassDB *", List.of()),
            new FixedFunction("ClassDB", "class_exists", "godot_ClassDB_class_exists", "godot_bool",
                    List.of(
                            new FixedParam("self", "godot_ClassDB *", GodotBindingSymbol.Abi.MUTABLE_TYPE_PTR),
                            new FixedParam("class_name", "const godot_StringName *", GodotBindingSymbol.Abi.CONST_TYPE_PTR)
                    )),
            new FixedFunction("ClassDB", "is_parent_class", "godot_ClassDB_is_parent_class", "godot_bool",
                    List.of(
                            new FixedParam("self", "godot_ClassDB *", GodotBindingSymbol.Abi.MUTABLE_TYPE_PTR),
                            new FixedParam("class_name", "const godot_StringName *",
                                    GodotBindingSymbol.Abi.CONST_TYPE_PTR),
                            new FixedParam("inherits", "const godot_StringName *",
                                    GodotBindingSymbol.Abi.CONST_TYPE_PTR)
                    )),
            memberQuery("class_has_method", "godot_bool", true),
            memberQuery("class_has_signal", "godot_bool", false),
            memberQuery("class_has_integer_constant", "godot_bool", false),
            memberQuery("class_has_enum", "godot_bool", true),
            memberQuery("class_get_property_getter", "godot_StringName", false),
            new FixedFunction("Object", "call", "godot_Object_call", "godot_Variant",
                    List.of(
                            new FixedParam("self", "GDExtensionObjectPtr", GodotBindingSymbol.Abi.VALUE),
                            new FixedParam("method", "const godot_StringName *",
                                    GodotBindingSymbol.Abi.CONST_TYPE_PTR),
                            new FixedParam("argv", "const godot_Variant **", GodotBindingSymbol.Abi.VARIANT_VARARG),
                            new FixedParam("argc", "godot_int", GodotBindingSymbol.Abi.VALUE)
                    )),
            new FixedFunction("Object", "get", "godot_Object_get", "godot_Variant",
                    List.of(
                            new FixedParam("self", "GDExtensionConstObjectPtr", GodotBindingSymbol.Abi.VALUE),
                            new FixedParam("property", "const godot_StringName *",
                                    GodotBindingSymbol.Abi.CONST_TYPE_PTR)
                    )),
            new FixedFunction("Object", "set", "godot_Object_set", "void",
                    List.of(
                            new FixedParam("self", "GDExtensionObjectPtr", GodotBindingSymbol.Abi.VALUE),
                            new FixedParam("property", "const godot_StringName *",
                                    GodotBindingSymbol.Abi.CONST_TYPE_PTR),
                            new FixedParam("value", "const godot_Variant *", GodotBindingSymbol.Abi.CONST_TYPE_PTR)
                    )),
            new FixedFunction("Object", "get_instance_id", "godot_Object_get_instance_id", "godot_int",
                    List.of(new FixedParam("self", "GDExtensionConstObjectPtr", GodotBindingSymbol.Abi.VALUE))),
            new FixedFunction("Object", "notification", "godot_Object_notification", "void",
                    List.of(
                            new FixedParam("self", "GDExtensionObjectPtr", GodotBindingSymbol.Abi.VALUE),
                            new FixedParam("what", "godot_int", GodotBindingSymbol.Abi.VALUE),
                            new FixedParam("reversed", "godot_bool", GodotBindingSymbol.Abi.VALUE)
                    )),
            new FixedFunction("Object", "NOTIFICATION_POSTINITIALIZE", "godot_Object_NOTIFICATION_POSTINITIALIZE",
                    "godot_int", List.of()),
            new FixedFunction("Object", "NOTIFICATION_PREDELETE", "godot_Object_NOTIFICATION_PREDELETE",
                    "godot_int", List.of()),
            new FixedFunction("RefCounted", "reference", "godot_RefCounted_reference", "godot_bool",
                    List.of(new FixedParam("self", "godot_RefCounted *", GodotBindingSymbol.Abi.MUTABLE_TYPE_PTR))),
            new FixedFunction("RefCounted", "unreference", "godot_RefCounted_unreference", "godot_bool",
                    List.of(new FixedParam("self", "godot_RefCounted *", GodotBindingSymbol.Abi.MUTABLE_TYPE_PTR))),
            new FixedFunction("RefCounted", "init_ref", "godot_RefCounted_init_ref", "godot_bool",
                    List.of(new FixedParam("self", "godot_RefCounted *", GodotBindingSymbol.Abi.MUTABLE_TYPE_PTR)))
    );

    private static FixedFunction memberQuery(String name, String result, boolean inheritanceFlag) {
        var parameters = new ArrayList<FixedParam>();
        parameters.add(new FixedParam("self", "godot_ClassDB *", GodotBindingSymbol.Abi.MUTABLE_TYPE_PTR));
        parameters.add(new FixedParam("class_name", "const godot_StringName *", GodotBindingSymbol.Abi.CONST_TYPE_PTR));
        parameters.add(new FixedParam("member", "const godot_StringName *", GodotBindingSymbol.Abi.CONST_TYPE_PTR));
        if (inheritanceFlag) {
            parameters.add(new FixedParam("no_inheritance", "godot_bool", GodotBindingSymbol.Abi.VALUE));
        }
        return new FixedFunction("ClassDB", name, "godot_ClassDB_" + name, result, List.copyOf(parameters));
    }

    private FixedGodotBindings() {
    }

    private static void appendDefinitions(@NotNull FixedRenderer renderer, @NotNull StringBuilder out) {
        renderer.appendSingletonDefinition(out, "Engine");
        renderer.appendSingletonDefinition(out, "ClassDB");
        renderer.appendClassMethodDefinition(out, "Engine", "is_editor_hint", "godot_Engine_is_editor_hint",
                "godot_bool", "godot_Engine *self", List.of());
        renderer.appendClassMethodDefinition(out, "ClassDB", "is_parent_class", "godot_ClassDB_is_parent_class",
                "godot_bool",
                "godot_ClassDB *self, const godot_StringName *class_name, const godot_StringName *inherits",
                List.of(new FixedMethodArg("StringName", "class_name"),
                        new FixedMethodArg("StringName", "inherits")));
        for (var query : FUNCTIONS) {
            if (!query.owner().equals("ClassDB") || !query.name().startsWith("class_")) {
                continue;
            }
            var args = query.parameters().stream().skip(1)
                    .map(param -> new FixedMethodArg(param.cType().equals("godot_bool") ? "bool" : "StringName", param.name()))
                    .toList();
            renderer.appendClassMethodDefinition(out, query.owner(), query.name(), query.cFunctionName(), query.returnType(),
                    FixedRenderer.renderParameters(query.parameters()), args);
        }
        renderer.appendObjectCall(out);
        renderer.appendClassMethodDefinition(out, "Object", "get", "godot_Object_get", "godot_Variant",
                "GDExtensionConstObjectPtr self, const godot_StringName *property",
                List.of(new FixedMethodArg("StringName", "property")));
        renderer.appendClassMethodDefinition(out, "Object", "set", "godot_Object_set", "void",
                "GDExtensionObjectPtr self, const godot_StringName *property, const godot_Variant *value",
                List.of(new FixedMethodArg("StringName", "property"), new FixedMethodArg("Variant", "value")));
        renderer.appendClassMethodDefinition(out, "Object", "get_instance_id", "godot_Object_get_instance_id",
                "godot_int", "GDExtensionConstObjectPtr self", List.of());
        renderer.appendClassMethodDefinition(out, "Object", "notification", "godot_Object_notification", "void",
                "GDExtensionObjectPtr self, godot_int what, godot_bool reversed",
                List.of(new FixedMethodArg("int", "what"), new FixedMethodArg("bool", "reversed")));
        renderer.appendObjectConstant(out, "NOTIFICATION_POSTINITIALIZE");
        renderer.appendObjectConstant(out, "NOTIFICATION_PREDELETE");
        renderer.appendClassMethodDefinition(out, "RefCounted", "reference", "godot_RefCounted_reference",
                "godot_bool", "godot_RefCounted *self", List.of());
        renderer.appendClassMethodDefinition(out, "RefCounted", "unreference", "godot_RefCounted_unreference",
                "godot_bool", "godot_RefCounted *self", List.of());
        renderer.appendClassMethodDefinition(out, "RefCounted", "init_ref", "godot_RefCounted_init_ref",
                "godot_bool", "godot_RefCounted *self", List.of());
    }

    static void generateFixedSupport(@NotNull ExtensionAPI api, @NotNull Path out) throws IOException {
        Files.createDirectories(out);
        for (var entry : renderFixedSupport(api).entrySet()) {
            Files.writeString(out.resolve(entry.getKey()), entry.getValue());
        }
    }

    static @NotNull Map<String, String> renderFixedSupport(@NotNull ExtensionAPI api) {
        symbols(api);
        var renderer = new FixedRenderer(api);
        var files = new LinkedHashMap<String, String>();
        files.put("godot_fixed_binding.h", renderer.renderHeader());
        files.put("godot_fixed_binding.c", renderer.renderSource());
        return files;
    }

    static @NotNull List<GodotBindingSymbol> symbols(@NotNull ExtensionAPI api) {
        if (GodotVersion.find(api.header()) == null) {
            throw new IllegalArgumentException("Unsupported Godot version for fixed binding generation: "
                    + GodotBindingSupport.versionLabel(api));
        }
        var symbols = new ArrayList<GodotBindingSymbol>();
        for (var function : FUNCTIONS) {
            var params = function.parameters().stream()
                    .map(parameter -> new GodotBindingSymbol.Parameter(
                            parameter.name(), parameter.cType(), parameter.abi()
                    ))
                    .toList();
            symbols.add(GodotBindingSupport.symbol(
                    GodotBindingSymbol.Family.FIXED,
                    function.owner(),
                    function.name(),
                    function.cFunctionName(),
                    function.returnType(),
                    params,
                    params.stream().anyMatch(parameter -> parameter.abi() == GodotBindingSymbol.Abi.VARIANT_VARARG),
                    null,
                    List.of()
            ));
        }
        return GodotBindingSymbolHelper.validate(symbols);
    }

    private record FixedRenderer(@NotNull ExtensionAPI api) {
        private @NotNull String renderHeader() {
            var out = new StringBuilder(GodotBindingSupport.headerPreamble("GDCC_GODOT_FIXED_BINDING_H"));
            out.append("""
                    
                    #include <godot_utility.h>
                    
                    #ifdef __cplusplus
                    extern "C" {
                    #endif
                    
                    """);
            for (var function : FUNCTIONS) {
                out.append("GDCC_GODOT_DECL ")
                        .append(function.returnType())
                        .append(' ')
                        .append(function.cFunctionName())
                        .append('(')
                        .append(renderParameters(function.parameters()))
                        .append(");\n");
            }
            out.append("""
                    
                    #ifdef __cplusplus
                    }
                    #endif
                    
                    #endif
                    """);
            return out.toString();
        }

        private @NotNull String renderSource() {
            var out = new StringBuilder("""
                    /* This file was generated by FixedGodotBindings for Godot %s. */
                    /* Do not edit by hand. */
                    #include "godot_fixed_binding.h"
                    
                    """.formatted(GodotBindingSupport.versionLabel(api)));
            out.append(GodotBindingSupport.sourceBindingMacros());
            out.append("""
                    static GDExtensionMethodBindPtr gdcc_fixed_resolve_method(
                            const char *class_name_text,
                            const char *method_name_text,
                            GDExtensionInt hash,
                            const char *function_name
                    ) {
                        godot_StringName class_name;
                        godot_StringName method_name;
                        godot_string_name_new_with_utf8_chars((GDExtensionUninitializedStringNamePtr)&class_name, class_name_text);
                        godot_string_name_new_with_utf8_chars((GDExtensionUninitializedStringNamePtr)&method_name, method_name_text);
                        GDExtensionMethodBindPtr resolved = godot_classdb_get_method_bind(&class_name, &method_name, hash);
                        godot_StringName_destroy(&method_name);
                        godot_StringName_destroy(&class_name);
                        if (resolved == NULL) {
                            gdcc_binding_lookup_fail(&(gdcc_binding_lookup_context){
                                    .kind = "fixed_method_bind",
                                    .function_name = function_name,
                                    .lookup_name = method_name_text,
                                    .owner = class_name_text,
                                    .has_primary_hash = true,
                                    .primary_hash = hash,
                            });
                        }
                        return resolved;
                    }
                    
                    """);
            appendDefinitions(this, out);
            return out.toString().stripTrailing() + "\n";
        }

        private void appendSingletonDefinition(@NotNull StringBuilder out, @NotNull String className) {
            var functionName = "godot_" + className + "_singleton";
            var cacheName = "gdcc_fixed_singleton_" + className;
            out.append("GDCC_DEFINE_FIXED_SINGLETON(godot_")
                    .append(className)
                    .append(", \"")
                    .append(GodotBindingSupport.escapeCString(className))
                    .append("\", ")
                    .append(functionName)
                    .append(", ")
                    .append(cacheName)
                    .append(")\n\n");
        }

        private void appendClassMethodDefinition(
                @NotNull StringBuilder out,
                @NotNull String className,
                @NotNull String methodName,
                @NotNull String functionName,
                @NotNull String returnType,
                @NotNull String parameters,
                @NotNull List<FixedMethodArg> args
        ) {
            var method = requireClassMethod(className, methodName);
            var cacheName = "gdcc_fixed_method_" + className + "_" + methodName;
            out.append("static _Atomic(GDExtensionMethodBindPtr) ").append(cacheName).append(" = NULL;\n\n");
            out.append(returnType).append(' ').append(functionName).append('(').append(parameters).append(") {\n")
                    .append("    GDCC_RESOLVE_FIXED_METHOD_CACHE(")
                    .append(cacheName)
                    .append(", \"")
                    .append(GodotBindingSupport.escapeCString(className))
                    .append("\", \"")
                    .append(GodotBindingSupport.escapeCString(methodName))
                    .append("\", ")
                    .append(GodotBindingSupport.renderUnsignedInt(method.hash()))
                    .append(", \"")
                    .append(GodotBindingSupport.escapeCString(functionName))
                    .append("\", ");
            if (returnType.equals("void")) {
                out.append("return");
            } else {
                out.append("return ").append(GodotBindingSupport.zeroReturnByCType(returnType));
            }
            out.append(");\n");
            appendFixedPtrcallArgs(out, args);
            if (!returnType.equals("void")) {
                if (functionName.equals("godot_Object_get_instance_id")) {
                    out.append("    ").append(GodotBindingSupport.initializedCarrierDeclaration("uint64_t", "result"))
                            .append(";\n");
                } else {
                    out.append("    ").append(GodotBindingSupport.initializedCarrierDeclaration(returnType, "result"))
                            .append(";\n");
                }
            }
            out.append("    godot_object_method_bind_ptrcall(")
                    .append("GDCC_BINDING_CACHE(").append(cacheName).append("), (GDExtensionObjectPtr)self, ")
                    .append(args.isEmpty() ? "NULL" : "args")
                    .append(", ")
                    .append(returnType.equals("void") ? "NULL" : "(GDExtensionTypePtr)&result")
                    .append(");\n");
            if (!returnType.equals("void")) {
                if (functionName.equals("godot_Object_get_instance_id")) {
                    out.append("    return (godot_int)result;\n");
                } else {
                    out.append("    return result;\n");
                }
            }
            out.append("}\n\n");
        }

        private void appendObjectCall(@NotNull StringBuilder out) {
            var method = requireClassMethod("Object", "call");
            out.append("static _Atomic(GDExtensionMethodBindPtr) gdcc_fixed_method_Object_call = NULL;\n\n")
                    .append("""
                            godot_Variant godot_Object_call(
                                    GDExtensionObjectPtr self,
                                    const godot_StringName *method,
                                    const godot_Variant **argv,
                                    godot_int argc
                            ) {
                            """)
                    .append("    GDCC_RESOLVE_FIXED_METHOD_CACHE(gdcc_fixed_method_Object_call, \"Object\", \"call\", ")
                    .append(GodotBindingSupport.renderUnsignedInt(method.hash()))
                    .append(", \"godot_Object_call\", return godot_new_Variant_nil());\n")
                    .append("    godot_Variant method_variant = godot_new_Variant_with_StringName(method);\n")
                    .append("    GDExtensionConstVariantPtr args[1 + argc];\n")
                    .append("    args[0] = (GDExtensionConstVariantPtr)&method_variant;\n")
                    .append("    for (godot_int index = 0; index < argc; index++) {\n")
                    .append("        args[1 + index] = (GDExtensionConstVariantPtr)argv[index];\n")
                    .append("    }\n")
                    .append("    godot_Variant result;\n")
                    .append("    GDExtensionCallError error = { 0 };\n")
                    .append("    godot_object_method_bind_call(GDCC_BINDING_CACHE(gdcc_fixed_method_Object_call), self, args, 1 + argc, ")
                    .append("(GDExtensionUninitializedVariantPtr)&result, &error);\n")
                    .append("    godot_Variant_destroy(&method_variant);\n")
                    .append("    if (error.error != GDEXTENSION_CALL_OK) {\n")
                    .append("        // gdextension_object_method_bind_call placement-constructs `result` even on call\n")
                    .append("        // errors (4.5 gdextension_interface.cpp), so it must be destroyed before returning\n")
                    .append("        // the nil fallback.\n")
                    .append("        godot_Variant_destroy(&result);\n")
                    .append("        return godot_new_Variant_nil();\n")
                    .append("    }\n")
                    .append("    return result;\n")
                    .append("}\n\n");
        }

        private void appendObjectConstant(@NotNull StringBuilder out, @NotNull String constantName) {
            var value = requireObjectConstant(constantName);
            out.append("GDCC_DEFINE_FIXED_CONSTANT(godot_Object_")
                    .append(constantName)
                    .append(", ")
                    .append(value)
                    .append(")\n\n");
        }

        private @NotNull ExtensionGdClass requireClass(@NotNull String className) {
            return api.classes().stream()
                    .filter(candidate -> candidate.name().equals(className))
                    .findFirst()
                    .orElseThrow(() -> new IllegalStateException("Missing fixed class metadata: " + className));
        }

        private @NotNull ExtensionGdClass.ClassMethod requireClassMethod(
                @NotNull String className,
                @NotNull String methodName
        ) {
            return GodotBindingSupport.list(requireClass(className).methods()).stream()
                    .filter(method -> method.name().equals(methodName))
                    .findFirst()
                    .orElseThrow(() -> new IllegalStateException(
                            "Missing fixed class method metadata: " + className + "." + methodName
                    ));
        }

        private @NotNull String requireObjectConstant(@NotNull String constantName) {
            return GodotBindingSupport.list(requireClass("Object").constants()).stream()
                    .filter(constant -> constant.name().equals(constantName))
                    .findFirst()
                    .orElseThrow(() -> new IllegalStateException(
                            "Missing fixed class constant metadata: Object." + constantName
                    ))
                    .value();
        }

        private static void appendFixedPtrcallArgs(
                @NotNull StringBuilder out,
                @NotNull List<FixedMethodArg> args
        ) {
            if (args.isEmpty()) {
                return;
            }
            out.append("    const GDExtensionConstTypePtr args[] = { ");
            var rendered = new ArrayList<String>();
            for (var arg : args) {
                rendered.add(GodotBindingSupport.typePtrArgument(arg.type(), arg.name()));
            }
            out.append(String.join(", ", rendered)).append(" };\n");
        }

        private static @NotNull String renderParameters(@NotNull List<FixedParam> parameters) {
            return parameters.stream()
                    .map(parameter -> parameter.cType() + " " + parameter.name())
                    .reduce((left, right) -> left + ", " + right)
                    .orElse("void");
        }
    }

    private record FixedFunction(
            @NotNull String owner,
            @NotNull String name,
            @NotNull String cFunctionName,
            @NotNull String returnType,
            @NotNull List<FixedParam> parameters
    ) {
    }

    private record FixedParam(
            @NotNull String name,
            @NotNull String cType,
            @NotNull GodotBindingSymbol.Abi abi
    ) {
    }

    private record FixedMethodArg(@NotNull String type, @NotNull String name) {
    }
}
