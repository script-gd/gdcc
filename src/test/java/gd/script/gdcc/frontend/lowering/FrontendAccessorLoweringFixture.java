package gd.script.gdcc.frontend.lowering;

import gd.script.gdcc.frontend.diagnostic.DiagnosticManager;
import gd.script.gdcc.frontend.lowering.pass.FrontendLoweringBodyInsnPass;
import gd.script.gdcc.frontend.lowering.pass.FrontendLoweringBuildCfgPass;
import gd.script.gdcc.frontend.lowering.pass.FrontendLoweringClassSkeletonPass;
import gd.script.gdcc.frontend.lowering.pass.FrontendLoweringFunctionPreparationPass;
import gd.script.gdcc.frontend.parse.FrontendModule;
import gd.script.gdcc.frontend.parse.GdScriptParserService;
import gd.script.gdcc.frontend.sema.analyzer.FrontendSemanticAnalyzer;
import gd.script.gdcc.gdextension.ExtensionApiLoader;
import gd.script.gdcc.scope.ClassRegistry;

import java.nio.file.Path;
import java.util.List;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertFalse;

/// Exercise lowering independently of compile-only restrictions without ignoring semantic errors.
final class FrontendAccessorLoweringFixture {
    private FrontendAccessorLoweringFixture() {
    }

    static FrontendLoweringContext skeleton(String... sources) throws Exception {
        var diagnostics = new DiagnosticManager();
        var parser = new GdScriptParserService();
        var units = IntStream.range(0, sources.length)
                .mapToObj(i -> parser.parseUnit(Path.of("tmp", "accessors_" + i + ".gd"), sources[i], diagnostics))
                .toList();
        assertFalse(diagnostics.hasErrors(), () -> diagnostics.snapshot().toString());
        var module = new FrontendModule("test_module", units);
        var registry = new ClassRegistry(ExtensionApiLoader.loadDefault());
        var data = new FrontendSemanticAnalyzer().analyze(module, registry, diagnostics);
        assertFalse(diagnostics.hasErrors(), () -> diagnostics.snapshot().toString());
        var context = new FrontendLoweringContext(module, registry, diagnostics);
        context.publishAnalysisData(data);
        new FrontendLoweringClassSkeletonPass().run(context);
        return context;
    }

    static FrontendLoweringContext cfg(String... sources) throws Exception {
        var context = skeleton(sources);
        new FrontendLoweringFunctionPreparationPass().run(context);
        new FrontendLoweringBuildCfgPass().run(context);
        return context;
    }

    static List<FunctionLoweringContext> lower(String... sources) throws Exception {
        var context = cfg(sources);
        new FrontendLoweringBodyInsnPass().run(context);
        assertFalse(context.diagnosticManager().hasErrors(), () -> context.diagnosticManager().snapshot().toString());
        return context.requireFunctionLoweringContexts();
    }
}
