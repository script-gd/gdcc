package gd.script.gdcc.backend.c.gen.binding;

import gd.script.gdcc.enums.GodotVersion;
import gd.script.gdcc.gdextension.ExtensionAPI;
import gd.script.gdcc.gdextension.ExtensionApiLoader;
import gd.script.gdcc.gdextension.ExtensionHeader;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FixedGodotBindingsTest {
    private static final @NotNull List<String> REQUIRED_FIXED_NAMES = List.of(
            "godot_Engine_singleton",
            "godot_Engine_is_editor_hint",
            "godot_ClassDB_singleton",
            "godot_ClassDB_class_exists",
            "godot_ClassDB_is_parent_class",
            "godot_ClassDB_class_has_method",
            "godot_ClassDB_class_has_signal",
            "godot_ClassDB_class_has_integer_constant",
            "godot_ClassDB_class_has_enum",
            "godot_ClassDB_class_get_property_getter",
            "godot_Object_call",
            "godot_Object_get",
            "godot_Object_set",
            "godot_Object_get_instance_id",
            "godot_Object_notification",
            "godot_Object_NOTIFICATION_POSTINITIALIZE",
            "godot_Object_NOTIFICATION_PREDELETE",
            "godot_RefCounted_reference",
            "godot_RefCounted_unreference",
            "godot_RefCounted_init_ref"
    );

    @ParameterizedTest
    @EnumSource(GodotVersion.class)
    void fixedSymbolsShouldBeValidatedVersionedSourceList(GodotVersion version) throws IOException {
        var symbols = GodotBindingSymbolHelper.validate(FixedGodotBindings.symbols(ExtensionApiLoader.loadVersion(version)));
        var names = symbols.stream().map(GodotBindingSymbol::cFunctionName).toList();

        assertAll(
                () -> assertTrue(names.containsAll(REQUIRED_FIXED_NAMES)),
                () -> assertEquals(REQUIRED_FIXED_NAMES.size(), names.size()),
                () -> assertEquals(names.size(), Set.copyOf(names).size())
        );
    }

    @ParameterizedTest
    @EnumSource(GodotVersion.class)
    void generateFixedSupportShouldWriteStableStage2Files(GodotVersion version, @TempDir Path tempDir) throws IOException {
        var api = ExtensionApiLoader.loadVersion(version);

        FixedGodotBindings.generateFixedSupport(api, tempDir);
        var firstSnapshot = snapshot(tempDir);
        FixedGodotBindings.generateFixedSupport(api, tempDir);
        var secondSnapshot = snapshot(tempDir);
        var root = Path.of("src/main/c/codegen/include_" + version.getShortVersion(), "godot");
        for (var file : firstSnapshot.entrySet()) {
            assertEquals(Files.readString(root.resolve(file.getKey())).replace("\r\n", "\n"), file.getValue().replace("\r\n", "\n"), file.getKey());
        }

        assertEquals(firstSnapshot, secondSnapshot);
        assertEquals(
                Map.of(
                        "godot_fixed_binding.h", firstSnapshot.get("godot_fixed_binding.h"),
                        "godot_fixed_binding.c", firstSnapshot.get("godot_fixed_binding.c")
                ),
                firstSnapshot
        );
    }

    @Test
    void renderFixedSupportShouldUseFixedRuntimeWrappersWithoutEngineConstructors() throws IOException {
        var files = FixedGodotBindings.renderFixedSupport(ExtensionApiLoader.loadVersion(GodotVersion.V451));
        var header = files.get("godot_fixed_binding.h");
        var source = files.get("godot_fixed_binding.c");

        assertAll(
                () -> assertTrue(header.contains("#include <godot_utility.h>")),
                () -> assertTrue(header.contains("godot_Engine * godot_Engine_singleton(void);")),
                () -> assertTrue(header.contains("godot_Variant godot_Object_call(")),
                () -> assertFalse(header.contains("godot_Node * godot_new_Node(void);")),
                () -> assertFalse(header.contains("godot_RefCounted * godot_new_RefCounted(void);")),
                () -> assertFalse(header.contains("godot_new_Node")),
                () -> assertFalse(header.contains("godot_new_RefCounted")),
                () -> assertFalse(header.contains("godot_new_gdcc_Object_with_Variant")),
                () -> assertFalse(header.contains("godot_print(")),
                () -> assertTrue(source.contains("GDCC_DEFINE_FIXED_SINGLETON(godot_Engine")),
                () -> assertTrue(source.contains("GDCC_RESOLVE_FIXED_METHOD_CACHE(")),
                () -> assertTrue(source.contains("GDCC_DEFINE_FIXED_CONSTANT(")),
                () -> assertTrue(source.contains("static GDExtensionMethodBindPtr gdcc_fixed_resolve_method(")),
                () -> assertTrue(source.contains(".kind = \"fixed_method_bind\"")),
                () -> assertTrue(source.contains("godot_Object_call(")),
                () -> assertFalse(source.contains("static GDExtensionObjectPtr gdcc_fixed_construct_object(")),
                () -> assertFalse(source.contains("godot_new_StringName_with_latin1_chars(\"Node\")")),
                () -> assertFalse(source.contains("godot_Node *godot_new_Node(void)")),
                () -> assertFalse(source.contains("gdcc_fixed_construct_object(\"Node\")")),
                () -> assertFalse(source.contains("gdcc_fixed_construct_object(\"RefCounted\")")),
                () -> assertTrue(source.contains("GDExtensionConstVariantPtr args[1 + argc];")),
                () -> assertTrue(source.contains("GDExtensionUninitializedVariantPtr")),
                () -> assertFalse(source.contains("godot_new_gdcc_Object_with_Variant")),
                () -> assertFalse(source.contains("FixedGodotBindings451")),
                () -> assertFalse(source.contains("Godot451FixedBindings"))
        );
        assertFixedPtrcallReturnCarrierInitialized(source, "godot_Variant godot_Object_get(", "godot_Variant");
        assertFixedPtrcallReturnCarrierInitialized(source, "godot_int godot_Object_get_instance_id(", "uint64_t");
        assertObjectCallDestroysConstructedReturnOnError(source);
    }

    @Test
    void fixedBindingsShouldRejectUnsupportedApiVersion() {
        var api = new ExtensionAPI(
                new ExtensionHeader(4, 4, 0, "stable", "", "Godot 4.4.0", "single"),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of()
        );

        var failure = assertThrows(IllegalArgumentException.class, () -> FixedGodotBindings.symbols(api));

        assertTrue(failure.getMessage().contains("Unsupported Godot version for fixed binding generation: 4.4.0"));
    }

    @Test
    void bindingToolShouldRejectUnsupportedFixedGenerationVersion() {
        var failure = assertThrows(IllegalArgumentException.class, () -> GodotBindingTool.run(new String[]{
                "generate-fixed",
                "--gde",
                "4.4.0",
                "--out",
                "/tmp/gdcc-unsupported-fixed"
        }));

        assertTrue(failure.getMessage().contains("Unsupported Godot version for fixed binding generation: 4.4.0"));
    }

    @Test
    void scannerShouldAcceptProvidedFixedCallsAndRejectMissingWrappers(@TempDir Path tempDir) throws IOException {
        var helperRoot = tempDir.resolve("gdcc");
        var templateRoot = tempDir.resolve("templates");
        Files.createDirectories(helperRoot);
        Files.createDirectories(templateRoot);
        Files.writeString(helperRoot.resolve("ok.h"), """
                static inline godot_int godot_local_helper(void) {
                    return 0;
                }
                
                static inline void use_fixed(GDExtensionObjectPtr self) {
                    godot_Object_call(self, 0, 0, 0);
                    godot_local_helper();
                }
                """);

        assertTrue(GdccHelperBindingScanner.scan(
                helperRoot,
                templateRoot,
                Set.of("godot_Object_call")
        ).isEmpty());

        Files.writeString(templateRoot.resolve("missing.ftl"), """
                ${"godot_Missing_fixed"}();
                """);

        var failure = assertThrows(
                IllegalStateException.class,
                () -> GdccHelperBindingScanner.checkFixedCoverage(
                        helperRoot,
                        templateRoot,
                        Set.of("godot_Object_call")
                )
        );

        assertTrue(failure.getMessage().contains("godot_Missing_fixed"));
    }

    @ParameterizedTest
    @EnumSource(GodotVersion.class)
    void checkFixedCoversRuntimeAndTemplatesWithInferredHeader(GodotVersion version) throws IOException {
        var root = Path.of("src/main/c/codegen");
        GodotBindingTool.run(new String[]{"check-fixed", "--gde", version.version,
                "--helper-root", root.resolve("include_common/gdcc").toString(),
                "--template-root", root.resolve("template").toString()});
    }

    @ParameterizedTest
    @EnumSource(GodotVersion.class)
    void checkFixedRejectsMissingScanRootsEvenWithAValidHeader(GodotVersion version) {
        var root = Path.of("src/main/c/codegen");
        var header = root.resolve("include_" + version.getShortVersion()).resolve("godot/gdextension/gdextension_interface.h");
        for (var option : List.of("--helper-root", "--template-root")) {
            var helper = root.resolve(option.equals("--helper-root") ? "include_451/gdcc" : "include_common/gdcc");
            var template = root.resolve(option.equals("--template-root") ? "template_451" : "template");
            var error = assertThrows(IllegalArgumentException.class, () -> GodotBindingTool.run(new String[]{
                    "check-fixed", "--gde", version.version, "--header", header.toString(),
                    "--helper-root", helper.toString(), "--template-root", template.toString()}));
            assertTrue(error.getMessage().contains(option), error::getMessage);
        }
    }

    @ParameterizedTest
    @EnumSource(GodotVersion.class)
    void checkFixedShouldUseInterfaceProvidedSetAndRejectInterfaceTypos(GodotVersion version, @TempDir Path tempDir) throws IOException {
        var includeRoot = tempDir.resolve("include_common");
        var helperRoot = includeRoot.resolve("gdcc");
        var templateRoot = tempDir.resolve("templates");
        var interfaceHeader = tempDir.resolve("include_" + version.getShortVersion()).resolve("godot").resolve("gdextension").resolve("gdextension_interface.h");
        Files.createDirectories(helperRoot);
        Files.createDirectories(templateRoot);
        Files.createDirectories(interfaceHeader.getParent());
        Files.writeString(interfaceHeader, """
                /**
                 * @name object_method_bind_call
                 */
                typedef void (*GDExtensionInterfaceObjectMethodBindCall)(
                        GDExtensionMethodBindPtr p_method_bind,
                        GDExtensionObjectPtr p_instance,
                        const GDExtensionConstVariantPtr *p_args,
                        GDExtensionInt p_arg_count,
                        GDExtensionUninitializedVariantPtr r_ret,
                        GDExtensionCallError *r_error);
                """);
        Files.writeString(helperRoot.resolve("ok.h"), """
                static inline void use_interface_wrapper(
                        GDExtensionMethodBindPtr bind,
                        GDExtensionObjectPtr object,
                        GDExtensionCallError *error
                ) {
                    godot_object_method_bind_call(bind, object, 0, 0, 0, error);
                }
                """);

        GodotBindingTool.run(new String[]{
                "check-fixed",
                "--gde",
                version.version,
                "--helper-root",
                helperRoot.toString(),
                "--template-root",
                templateRoot.toString()
        });

        Files.writeString(templateRoot.resolve("typo.ftl"), """
                ${"godot_object_method_bind_calll"}();
                """);

        var failure = assertThrows(IllegalStateException.class, () -> GodotBindingTool.run(new String[]{
                "check-fixed",
                "--gde",
                version.version,
                "--helper-root",
                helperRoot.toString(),
                "--template-root",
                templateRoot.toString()
        }));

        assertTrue(failure.getMessage().contains("godot_object_method_bind_calll"));
    }

    @Test
    void dumpFixedManifestShouldRenderNormalizedReviewSnapshot(@TempDir Path tempDir) throws IOException {
        var out = tempDir.resolve("fixed-manifest.json");

        GodotBindingTool.run(new String[]{
                "dump-fixed-manifest",
                "--gde",
                "4.5.1",
                "--out",
                out.toString()
        });

        var manifest = Files.readString(out);
        assertAll(
                () -> assertTrue(manifest.contains("\"family\": \"FIXED\"")),
                () -> assertTrue(manifest.contains("\"cFunctionName\": \"godot_Object_call\"")),
                () -> assertTrue(manifest.contains("\"signature\": \"godot_Variant(")),
                () -> assertFalse(manifest.contains("godot_print")),
                () -> assertFalse(manifest.contains("godot_new_")),
                () -> assertFalse(manifest.contains("gdcc_fixed_construct_object"))
        );
    }

    @Test
    void symbolSignatureKeyShouldPreservePointerAbiShape() {
        var constSlot = new GodotBindingSymbol.Parameter(
                "slot",
                "void *",
                GodotBindingSymbol.Abi.CONST_TYPE_PTR
        );
        var uninitializedSlot = new GodotBindingSymbol.Parameter(
                "slot",
                "void *",
                GodotBindingSymbol.Abi.UNINITIALIZED_DESTINATION
        );
        var constSymbol = new GodotBindingSymbol(
                GodotBindingSymbol.Family.FIXED,
                "Variant",
                "slot",
                "godot_signature_probe",
                "void",
                List.of(constSlot),
                false,
                null,
                List.of()
        );
        var uninitializedSymbol = new GodotBindingSymbol(
                GodotBindingSymbol.Family.FIXED,
                "Variant",
                "slot",
                "godot_signature_probe",
                "void",
                List.of(uninitializedSlot),
                false,
                null,
                List.of()
        );

        assertAll(
                () -> assertNotEquals(constSymbol.signatureKey(), uninitializedSymbol.signatureKey()),
                () -> assertTrue(constSymbol.signatureKey().contains("CONST_TYPE_PTR")),
                () -> assertTrue(uninitializedSymbol.signatureKey().contains("UNINITIALIZED_DESTINATION"))
        );
    }

    @Test
    void symbolHelperShouldRejectDuplicateCanonicalSymbols() {
        var symbol = new GodotBindingSymbol(
                GodotBindingSymbol.Family.FIXED,
                "Object",
                "call",
                "godot_Object_call",
                "godot_Variant",
                List.of(new GodotBindingSymbol.Parameter(
                        "self",
                        "GDExtensionObjectPtr",
                        GodotBindingSymbol.Abi.VALUE
                )),
                false,
                null,
                List.of()
        );

        var failure = assertThrows(
                IllegalStateException.class,
                () -> GodotBindingSymbolHelper.validate(List.of(symbol, symbol))
        );

        assertTrue(failure.getMessage().contains("Duplicate Godot binding symbol for 'godot_Object_call'"));
    }

    private static void assertObjectCallDestroysConstructedReturnOnError(@NotNull String source) {
        var body = functionBody(source, "godot_Variant godot_Object_call(");
        var call = body.indexOf("godot_object_method_bind_call(");
        var errorCheck = body.indexOf("if (error.error != GDEXTENSION_CALL_OK)", call);
        var nilReturn = body.indexOf("return godot_new_Variant_nil();", errorCheck);
        var successReturn = body.indexOf("return result;", nilReturn);
        assertAll(
                () -> assertTrue(call >= 0, "missing Object.call method bind invocation"),
                () -> assertTrue(errorCheck > call, "missing call error branch"),
                () -> assertTrue(nilReturn > errorCheck, "error branch must return an initialized nil Variant"),
                () -> assertTrue(successReturn > nilReturn, "success branch must return the call result"),
                () -> assertTrue(body.contains("godot_Variant result;"), body),
                () -> assertTrue(body.contains("(GDExtensionUninitializedVariantPtr)&result"), body),
                () -> assertFalse(body.contains("godot_Variant result = godot_new_Variant_nil();"), body)
        );

        // gdextension_object_method_bind_call placement-constructs `result` even on call errors
        // (4.5 gdextension_interface.cpp), so the error branch must destroy it exactly once and
        // the success branch must not destroy it at all.
        var errorPath = body.substring(errorCheck, nilReturn);
        var destroy = "godot_Variant_destroy(&result)";
        var firstDestroy = errorPath.indexOf(destroy);
        assertTrue(firstDestroy >= 0, "failed Object.call must destroy the engine-constructed return Variant");
        assertEquals(firstDestroy, errorPath.lastIndexOf(destroy),
                "failed Object.call must destroy the engine-constructed return Variant exactly once");
        assertFalse(
                body.substring(nilReturn).contains(destroy),
                "successful Object.call must hand the return Variant to the caller untouched"
        );
    }

    private static void assertFixedPtrcallReturnCarrierInitialized(
            @NotNull String source,
            @NotNull String functionSignature,
            @NotNull String cType
    ) {
        var body = functionBody(source, functionSignature);
        assertAll(
                () -> assertTrue(body.contains(cType + " result = { 0 };"), body),
                () -> assertTrue(body.contains("godot_object_method_bind_ptrcall("), body),
                () -> assertFalse(body.contains(cType + " result;\n"), body),
                () -> assertFalse(body.contains("GDExtensionUninitializedVariantPtr"), body)
        );
    }

    private static @NotNull String functionBody(@NotNull String source, @NotNull String functionSignature) {
        var functionStart = source.indexOf(functionSignature);
        assertTrue(functionStart >= 0, "missing generated function: " + functionSignature);
        var functionEnd = source.indexOf("\n}\n\n", functionStart);
        assertTrue(functionEnd > functionStart, "missing generated function end: " + functionSignature);
        return source.substring(functionStart, functionEnd);
    }

    private static @NotNull Map<String, String> snapshot(@NotNull Path dir) throws IOException {
        var files = new LinkedHashMap<String, String>();
        try (var stream = Files.list(dir)) {
            for (var path : stream.sorted().toList()) {
                files.put(path.getFileName().toString(), Files.readString(path));
            }
        }
        return files;
    }
}
