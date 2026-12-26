package gd.script.gdcc.backend.c.build;

import gd.script.gdcc.backend.CodegenContext;
import gd.script.gdcc.backend.c.gen.CCodegen;
import gd.script.gdcc.backend.c.gen.binding.GodotBindingProvidedSymbols;
import gd.script.gdcc.enums.GodotVersion;
import gd.script.gdcc.frontend.diagnostic.DiagnosticManager;
import gd.script.gdcc.frontend.diagnostic.FrontendDiagnosticSeverity;
import gd.script.gdcc.frontend.lowering.FrontendLoweringPassManager;
import gd.script.gdcc.frontend.parse.FrontendModule;
import gd.script.gdcc.frontend.parse.GdScriptParserService;
import gd.script.gdcc.gdextension.ExtensionApiLoader;
import gd.script.gdcc.gdextension.ExtensionUnionTypeMappings;
import gd.script.gdcc.scope.ClassRegistry;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GodotTargetBuildTest {
    @Test
    void versionNamesAndHeadersResolveOnlySupportedTargets() throws IOException {
        assertEquals(GodotVersion.V480, GodotVersion.find("4.8"));
        assertNull(GodotVersion.find("4.5"));
        assertNull(GodotVersion.find("4.5.2"));
        assertNull(GodotVersion.find("4.8.1"));
        assertNull(GodotVersion.find("V480"));
        for (var version : GodotVersion.values()) {
            assertEquals(version, GodotVersion.find(version.version));
            assertEquals(version, GodotVersion.find(ExtensionApiLoader.loadVersion(version).header()));
        }
        assertEquals("4.5", GodotVersion.V451.compatibilityMinimum);
        assertEquals("4.8", GodotVersion.V480.compatibilityMinimum);
        assertFalse(GodotVersion.V451.uniqueClassMemberNames);
        assertTrue(GodotVersion.V480.uniqueClassMemberNames);
    }

    @Test
    void mixedApiLoadsKeepRegistryAndWrapperAvailabilitySeparate() throws IOException {
        var oldApi = ExtensionApiLoader.loadDefault();
        var oldRegistry = new ClassRegistry(oldApi);
        var newApi = ExtensionApiLoader.loadVersion(GodotVersion.V480);
        var newRegistry = new ClassRegistry(newApi);
        assertSame(oldApi, ExtensionApiLoader.loadVersion(GodotVersion.V451));
        var mappings = ExtensionUnionTypeMappings.compute(newApi);
        ExtensionUnionTypeMappings.compute(oldApi).forEach((name, type) -> {
            if (mappings.containsKey(name)) {
                assertEquals(type, mappings.get(name), name);
            }
        });
        for (var registry : List.of(oldRegistry, newRegistry, oldRegistry)) {
            var modern = registry == newRegistry;
            assertEquals(modern ? GodotVersion.V480 : GodotVersion.V451, registry.godotVersion());
            assertEquals(modern, registry.isSingleton("AccessibilityServer"));
            assertEquals("Material", registry.findPropertyInHierarchy("CanvasItem", "material").property().getType().getTypeName());
            var symbols = GodotBindingProvidedSymbols.forRegistry(registry);
            assertEquals(modern, symbols.contains("godot_Vector2_inverse"));
            // Unlike builtins, interface wrappers cannot come from the registry's API overlay.
            assertEquals(modern, symbols.contains("godot_mem_alloc2"));
        }
    }

    @ParameterizedTest
    @CsvSource({
            "Vector2, v.inverse(), inverse",
            "bool, b.is_orthonormal(), is_orthonormal",
            "bool, AccessibilityServer.is_supported(), AccessibilityServer"
    })
    void oldTargetRejectsUnavailableSymbolsBeforeCodegen(String type, String expression, String symbol) throws IOException {
        var diagnostics = new DiagnosticManager();
        var module = parse("func probe(v: Vector2, b: Basis) -> " + type + ":\n    return " + expression + "\n", diagnostics);
        var registry = new ClassRegistry(ExtensionApiLoader.loadVersion(GodotVersion.V451));
        assertNull(new FrontendLoweringPassManager().lower(module, registry, diagnostics));
        assertTrue(diagnostics.snapshot().asList().stream().anyMatch(d -> d.severity() == FrontendDiagnosticSeverity.ERROR
                && d.message().contains(symbol)), () -> diagnostics.snapshot().toString());
    }

    @Test
    void nativeBuildUsesModernBuiltinsAndSingleton() throws IOException {
        Assumptions.assumeTrue(ZigUtil.findZig() != null, "Zig is unavailable");
        var diagnostics = new DiagnosticManager();
        var module = parse("""
                func inverse(v: Vector2) -> Vector2:
                    return v.inverse()
                
                func orthonormal(b: Basis) -> bool:
                    return b.is_orthonormal()
                
                func accessible() -> bool:
                    return AccessibilityServer.is_supported()
                """, diagnostics);
        var registry = new ClassRegistry(ExtensionApiLoader.loadVersion(GodotVersion.V480));
        var lowered = new FrontendLoweringPassManager().lower(module, registry, diagnostics);
        assertNotNull(lowered, () -> diagnostics.snapshot().toString());
        var project = new CProjectInfo("target480", GodotVersion.V480,
                Files.createDirectories(Path.of("tmp/test/target480")), COptimizationLevel.DEBUG, TargetPlatform.getNativePlatform());
        var codegen = new CCodegen();
        codegen.prepare(new CodegenContext(project, registry), lowered);
        var result = new CProjectBuilder().buildProject(project, codegen);
        assertTrue(result.success(), result::buildLog);
        assertFalse(result.artifacts().isEmpty());
    }

    private static FrontendModule parse(String functions, DiagnosticManager diagnostics) {
        var unit = new GdScriptParserService().parseUnit(Path.of("target.gd"),
                "class_name TargetProbe\nextends Node\n" + functions, diagnostics);
        assertFalse(diagnostics.hasErrors(), () -> diagnostics.snapshot().toString());
        return new FrontendModule("target480", List.of(unit));
    }
}
