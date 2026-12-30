package gd.script.gdcc.frontend.lowering.pass.body;

import dev.superice.gdparser.frontend.ast.FunctionDeclaration;
import dev.superice.gdparser.frontend.ast.IdentifierExpression;
import dev.superice.gdparser.frontend.ast.LambdaExpression;
import dev.superice.gdparser.frontend.ast.Parameter;
import dev.superice.gdparser.frontend.ast.PropertyBlockAccessor;
import gd.script.gdcc.frontend.lowering.FrontendBodyLoweringSupport;
import gd.script.gdcc.frontend.lowering.FrontendCallMutabilitySupport;
import gd.script.gdcc.frontend.lowering.FrontendWritableTypeWritebackSupport;
import gd.script.gdcc.frontend.lowering.FrontendWritableTypeWritebackSupport.WritebackRouteProvenance;
import gd.script.gdcc.frontend.lowering.FunctionLoweringContext;
import gd.script.gdcc.frontend.lowering.cfg.FrontendCfgGraph;
import gd.script.gdcc.frontend.lowering.cfg.item.AssignmentItem;
import gd.script.gdcc.frontend.lowering.cfg.item.CallItem;
import gd.script.gdcc.frontend.lowering.cfg.item.FrontendWritableRoutePayload;
import gd.script.gdcc.frontend.lowering.cfg.item.LocalDeclarationItem;
import gd.script.gdcc.frontend.sema.FrontendBindingKind;
import gd.script.gdcc.frontend.sema.analyzer.support.FrontendInlineAccessorSupport;
import gd.script.gdcc.lir.LirCaptureDef;
import gd.script.gdcc.util.IdentityHashSet;
import org.jetbrains.annotations.NotNull;

import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/// Source names stay in the CFG. Only parameters that need local storage and captures
/// of those declarations have a different physical slot in the function body.
public final class FrontendParameterStoragePlan {
    private final Map<FunctionLoweringContext, Map<String, String>> parameters = new LinkedHashMap<>();
    private final Map<FunctionLoweringContext, Map<String, String>> captures = new LinkedHashMap<>();

    private FrontendParameterStoragePlan() {
    }

    public static @NotNull FrontendParameterStoragePlan plan(@NotNull List<FunctionLoweringContext> contexts) {
        var plan = new FrontendParameterStoragePlan();
        var written = new IdentityHashSet<Parameter>();
        for (var context : contexts) {
            written.addAll(collectWritableParameters(context));
        }
        if (written.isEmpty()) {
            return plan;
        }

        var reserved = collectReservedNames(contexts);
        var copies = new IdentityHashMap<Parameter, String>();
        var nextId = 0;
        for (var context : contexts) {
            // Allocate in declaration order, not in the order of first write or identity-set iteration.
            var declarations = switch (context.sourceOwner()) {
                case FunctionDeclaration function -> function.parameters();
                case PropertyBlockAccessor accessor -> FrontendInlineAccessorSupport.parameters(accessor);
                case LambdaExpression lambda -> lambda.parameters();
                default -> List.<Parameter>of();
            };
            var slots = new LinkedHashMap<String, String>();
            for (var parameter : declarations) {
                if (!written.contains(parameter)) {
                    continue;
                }
                String id;
                do {
                    id = "cfg_param_" + nextId++;
                } while (!reserved.add(id));
                copies.put(parameter, id);
                slots.put(parameter.name().trim(), id);
            }
            if (!slots.isEmpty()) {
                plan.parameters.put(context, Collections.unmodifiableMap(slots));
            }
        }

        for (var context : contexts) {
            if (!(context.sourceOwner() instanceof LambdaExpression lambda)) {
                continue;
            }
            var slots = new LinkedHashMap<String, String>();
            var lambdaPlan = Objects.requireNonNull(context.analysisData().lambdaPlans().get(lambda));
            for (var capture : lambdaPlan.captures()) {
                // A transitive capture is sourced from another capture, but retains the
                // original declaration. A same-named lambda parameter is a different object.
                if (capture.sourceDeclaration() instanceof Parameter parameter) {
                    var id = copies.get(parameter);
                    if (id != null) {
                        slots.put(capture.name(), id);
                    }
                }
            }
            if (!slots.isEmpty()) {
                plan.captures.put(context, Collections.unmodifiableMap(slots));
            }
        }
        return plan;
    }

    @NotNull Map<String, String> parameterSlots(@NotNull FunctionLoweringContext context) {
        return parameters.getOrDefault(context, Map.of());
    }

    @NotNull Map<String, String> captureSlots(@NotNull FunctionLoweringContext context) {
        return captures.getOrDefault(context, Map.of());
    }

    /// A capture and its source must have the same LIR id. Even an inner lambda's
    /// local declaration can therefore rule out an id for an enclosing parameter.
    private static @NotNull Set<String> collectReservedNames(@NotNull List<FunctionLoweringContext> contexts) {
        var names = new HashSet<String>();
        for (var context : contexts) {
            names.addAll(context.targetFunction().getVariables().keySet());
            for (var node : context.requireFrontendCfgGraph().nodes().values()) {
                if (node instanceof FrontendCfgGraph.SequenceNode(_, var items, _)) {
                    for (var item : items) {
                        if (item instanceof LocalDeclarationItem(var declaration, _)) {
                            names.add(FrontendBodyLoweringSupport.sourceLocalSlotId(declaration));
                        }
                    }
                }
            }
            for (var slot : context.forSourceIteratorSlots().values()) {
                names.add(slot.sourceIteratorSlotId());
            }
            for (var slot : context.forIteratorStateSlots().values()) {
                names.add(slot.slotId());
                names.add(slot.nextTempSlotId());
            }
            for (var slot : context.matchBindSlots().values()) {
                names.add(slot.bindSlotId());
            }
        }
        return names;
    }

    public void applyCaptureSlots() {
        // Validate the entire batch before clearing anything. Rebuilding a drifted shell from
        // the published plan would silently erase a capture count or ordering violation.
        for (var context : captures.keySet()) {
            checkCaptureShell(context);
        }
        captures.forEach((context, slots) -> {
            var shell = context.targetFunction();
            var original = List.copyOf(shell.getCaptures().values());
            shell.clearCaptures();
            for (var capture : original) {
                var id = slots.getOrDefault(capture.name(), capture.name());
                shell.addCapture(new LirCaptureDef(id, capture.type(), shell));
            }
        });
    }

    private static void checkCaptureShell(@NotNull FunctionLoweringContext context) {
        var shell = context.targetFunction();
        if (!shell.isLambda()) {
            throw new IllegalStateException("Capture remapping requires a synthesized lambda shell named '"
                    + shell.getName() + "' on the owning class");
        }
        if (shell.getBasicBlockCount() != 0 || !shell.getEntryBlockId().isEmpty()) {
            throw new IllegalStateException("Lambda '" + shell.getName() + "' must remain shell-only before capture remapping");
        }
        var lambda = (LambdaExpression) context.sourceOwner();
        var expected = Objects.requireNonNull(context.analysisData().lambdaPlans().get(lambda)).captures();
        var actual = shell.getCaptureList();
        if (actual.size() != expected.size()) {
            throw new IllegalStateException("Lambda '" + shell.getName() + "' capture count mismatch: expected "
                    + expected.size() + " but got " + actual.size());
        }
        for (var i = 0; i < expected.size(); i++) {
            if (!expected.get(i).name().equals(actual.get(i).getName())) {
                throw new IllegalStateException("Lambda '" + shell.getName() + "' capture order mismatch at index "
                        + i + ": expected '" + expected.get(i).name() + "' but got '" + actual.get(i).getName() + "'");
            }
        }
    }

    static @NotNull Set<Parameter> collectWritableParameters(@NotNull FunctionLoweringContext context) {
        var analysis = context.analysisData();
        var function = context.targetFunction();
        if (analysis.coroutineFunctions().contains(function)) {
            // A coroutine already owns writable parameter fields in its frame.
            return Set.of();
        }

        var written = new IdentityHashSet<Parameter>();
        for (var node : context.requireFrontendCfgGraph().nodes().values()) {
            if (!(node instanceof FrontendCfgGraph.SequenceNode(_, var items, _))) {
                continue;
            }
            for (var item : items) {
                var route = switch (item) {
                    case AssignmentItem assignment -> assignment.writableRoutePayload();
                    case CallItem call -> call.writableRoutePayloadOrNull();
                    default -> null;
                };
                if (route == null || route.root().kind() != FrontendWritableRoutePayload.RootKind.DIRECT_SLOT
                        || !(route.root().anchor() instanceof IdentifierExpression root)) {
                    continue;
                }

                var binding = Objects.requireNonNull(analysis.symbolBindings().get(root));
                if (binding.kind() != FrontendBindingKind.PARAMETER) {
                    continue;
                }
                if (item instanceof CallItem call && !FrontendCallMutabilitySupport.mayMutateReceiver(
                        Objects.requireNonNull(analysis.resolvedCalls().get(call.callAnchor())))) {
                    continue;
                }

                // Rebinding always writes the slot. A field, index or receiver mutation can change
                // a value root even when there is no explicit reverse-commit step.
                var rebind = item instanceof AssignmentItem
                        && route.leaf().kind() == FrontendWritableRoutePayload.LeafKind.DIRECT_SLOT;
                var parameter = Objects.requireNonNull(function.getParameter(binding.symbolName()));
                if (rebind || FrontendWritableTypeWritebackSupport.requiresReverseCommitForCarrierType(
                        parameter.type(), WritebackRouteProvenance.DIRECT_SLOT)) {
                    written.add((Parameter) Objects.requireNonNull(binding.declarationSite()));
                }
            }
        }
        return Collections.unmodifiableSet(written);
    }
}
