package gd.script.gdcc.frontend.lowering.pass;

import gd.script.gdcc.frontend.lowering.FrontendLoweringContext;
import gd.script.gdcc.frontend.lowering.FrontendLoweringPass;
import gd.script.gdcc.frontend.lowering.FunctionLoweringContext;
import gd.script.gdcc.frontend.lowering.cfg.FrontendCfgGraphBuilder;
import gd.script.gdcc.lir.LirModule;
import dev.superice.gdparser.frontend.ast.Block;
import dev.superice.gdparser.frontend.ast.ConstructorDeclaration;
import dev.superice.gdparser.frontend.ast.Expression;
import dev.superice.gdparser.frontend.ast.FunctionDeclaration;
import dev.superice.gdparser.frontend.ast.LambdaExpression;
import dev.superice.gdparser.frontend.ast.Parameter;
import dev.superice.gdparser.frontend.ast.PropertyBlockAccessor;
import dev.superice.gdparser.frontend.ast.VariableDeclaration;
import org.jetbrains.annotations.NotNull;

/// Frontend CFG graph publication pass.
///
/// The current implementation materializes compile-ready executable bodies into the new frontend CFG
/// graph, including structured `if` / `elif` / `while` / `match` regions and loop-control edges for
/// `break` / `continue` plus explicit short-circuit `and` / `or` condition/value subgraphs.
public final class FrontendLoweringBuildCfgPass implements FrontendLoweringPass {
    @Override
    public void run(@NotNull FrontendLoweringContext context) {
        var analysisData = context.requireAnalysisData();
        var lirModule = context.requireLirModule();
        var functionLoweringContexts = context.requireFunctionLoweringContexts();

        for (var functionContext : functionLoweringContexts) {
            if (functionContext.analysisData() != analysisData) {
                throw new IllegalStateException("Function lowering context must reuse the published analysis snapshot");
            }
            validateTargetFunctionMembership(functionContext, lirModule);
            switch (functionContext.kind()) {
                case EXECUTABLE_BODY -> publishStraightLineExecutableGraph(functionContext);
                case LAMBDA_BODY -> publishLambdaBodyGraph(functionContext);
                case PROPERTY_INIT -> publishPropertyInitializerGraph(functionContext);
                case PARAMETER_DEFAULT_INIT -> publishParameterDefaultGraph(functionContext);
            }
        }
    }

    private void publishStraightLineExecutableGraph(@NotNull FunctionLoweringContext functionContext) {
        if (!(functionContext.sourceOwner() instanceof FunctionDeclaration)
                && !(functionContext.sourceOwner() instanceof PropertyBlockAccessor)
                && !(functionContext.sourceOwner() instanceof ConstructorDeclaration)) {
            throw new IllegalStateException(describeContext(functionContext) + " must keep a callable declaration as sourceOwner");
        }
        publishExecutableBlockGraph(functionContext);
    }

    /// Lambda bodies reuse the executable-block CFG build verbatim: the
    /// lowering root is the lambda's own `Block`, captures/parameters are ordinary published scope
    /// facts by this point, and the synthetic shell stays the graph's only owner.
    private void publishLambdaBodyGraph(@NotNull FunctionLoweringContext functionContext) {
        if (!(functionContext.sourceOwner() instanceof LambdaExpression)) {
            throw new IllegalStateException(
                    describeContext(functionContext) + " must keep a lambda expression as sourceOwner"
            );
        }
        publishExecutableBlockGraph(functionContext);
    }

    private void publishExecutableBlockGraph(@NotNull FunctionLoweringContext functionContext) {
        if (!(functionContext.loweringRoot() instanceof Block rootBlock)) {
            throw new IllegalStateException(describeContext(functionContext) + " must expose a Block loweringRoot");
        }
        validateShellOnlyTarget(functionContext);
        var build = new FrontendCfgGraphBuilder().buildExecutableBody(rootBlock, functionContext.analysisData(), functionContext);
        functionContext.publishFrontendCfgGraph(build.graph());
        build.regions().forEach(functionContext::publishFrontendCfgRegion);
        build.forSourceIteratorSlots().forEach(functionContext::publishForSourceIteratorSlot);
        build.forIteratorStateSlots().forEach(functionContext::publishForIteratorStateSlot);
        build.matchBindSlots().forEach(functionContext::publishMatchBindSlot);
    }

    private void publishPropertyInitializerGraph(@NotNull FunctionLoweringContext functionContext) {
        if (!(functionContext.sourceOwner() instanceof VariableDeclaration propertyDeclaration)) {
            throw new IllegalStateException(
                    describeContext(functionContext) + " must keep a property declaration as sourceOwner"
            );
        }
        if (!(functionContext.loweringRoot() instanceof Expression initializerExpression)) {
            throw new IllegalStateException(
                    describeContext(functionContext) + " must expose an Expression loweringRoot"
            );
        }
        if (propertyDeclaration.value() != initializerExpression) {
            throw new IllegalStateException(
                    describeContext(functionContext) + " must lower the published property initializer expression directly"
            );
        }
        validateShellOnlyTarget(functionContext);
        functionContext.publishFrontendCfgGraph(
                new FrontendCfgGraphBuilder()
                        .buildPropertyInitializer(initializerExpression, functionContext.analysisData())
                        .graph()
        );
    }

    /// Parameter-default shells lower through the exact property-initializer paradigm: the default
    /// expression is the only lowering root and the graph is one value sequence closed by a
    /// synthesized RETURN stop. The context must keep the AST identities the sema island published
    /// its facts under — the `Parameter` as `sourceOwner` and `parameter.defaultValue()` itself as
    /// `loweringRoot` — otherwise the expression build cannot find the island's bindings/types.
    private void publishParameterDefaultGraph(@NotNull FunctionLoweringContext functionContext) {
        if (!(functionContext.sourceOwner() instanceof Parameter parameter)) {
            throw new IllegalStateException(
                    describeContext(functionContext) + " must keep a parameter declaration as sourceOwner"
            );
        }
        if (!(functionContext.loweringRoot() instanceof Expression defaultExpression)) {
            throw new IllegalStateException(
                    describeContext(functionContext) + " must expose an Expression loweringRoot"
            );
        }
        if (parameter.defaultValue() != defaultExpression) {
            throw new IllegalStateException(
                    describeContext(functionContext) + " must lower the published parameter default expression directly"
            );
        }
        validateShellOnlyTarget(functionContext);
        functionContext.publishFrontendCfgGraph(
                new FrontendCfgGraphBuilder()
                        .buildPropertyInitializer(defaultExpression, functionContext.analysisData())
                        .graph()
        );
    }

    private void validateTargetFunctionMembership(
            @NotNull FunctionLoweringContext functionContext,
            @NotNull LirModule lirModule
    ) {
        if (lirModule.getClassDefs().stream().noneMatch(classDef -> classDef == functionContext.owningClass())) {
            throw new IllegalStateException(
                    describeContext(functionContext) + " references an owningClass outside the published LIR module"
            );
        }
        if (functionContext.owningClass().getFunctions().stream().noneMatch(function -> function == functionContext.targetFunction())) {
            throw new IllegalStateException(
                    describeContext(functionContext) + " references a targetFunction outside the owning LIR class"
            );
        }
    }

    private void validateShellOnlyTarget(@NotNull FunctionLoweringContext functionContext) {
        if (functionContext.targetFunction().getBasicBlockCount() != 0
                || !functionContext.targetFunction().getEntryBlockId().isEmpty()) {
            throw new IllegalStateException(
                    describeContext(functionContext) + " must remain shell-only before frontend CFG materialization"
            );
        }
    }

    private static @NotNull String describeContext(@NotNull FunctionLoweringContext functionContext) {
        return "Function lowering context "
                + functionContext.kind()
                + " "
                + functionContext.owningClass().getName()
                + "."
                + functionContext.targetFunction().getName();
    }
}
