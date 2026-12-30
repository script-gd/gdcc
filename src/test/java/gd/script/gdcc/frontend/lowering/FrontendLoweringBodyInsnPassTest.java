package gd.script.gdcc.frontend.lowering;

import gd.script.gdcc.enums.GodotOperator;
import gd.script.gdcc.frontend.constant.Evaluation;
import gd.script.gdcc.frontend.constant.GdConstantValue;
import gd.script.gdcc.frontend.diagnostic.DiagnosticManager;
import gd.script.gdcc.frontend.diagnostic.FrontendDiagnostic;
import gd.script.gdcc.frontend.diagnostic.FrontendDiagnosticSeverity;
import gd.script.gdcc.frontend.diagnostic.FrontendPoint;
import gd.script.gdcc.frontend.diagnostic.FrontendRange;
import gd.script.gdcc.frontend.lowering.cfg.FrontendCfgGraph;
import gd.script.gdcc.frontend.lowering.cfg.item.AssignmentItem;
import gd.script.gdcc.frontend.lowering.cfg.item.CallItem;
import gd.script.gdcc.frontend.lowering.cfg.item.CompoundAssignmentBinaryOpItem;
import gd.script.gdcc.frontend.lowering.cfg.item.ConstantValueItem;
import gd.script.gdcc.frontend.lowering.cfg.item.FrontendWritableRoutePayload;
import gd.script.gdcc.frontend.lowering.cfg.item.IntConstantItem;
import gd.script.gdcc.frontend.lowering.cfg.item.MemberLoadItem;
import gd.script.gdcc.frontend.lowering.cfg.item.MergeValueItem;
import gd.script.gdcc.frontend.lowering.cfg.item.OpaqueExprValueItem;
import gd.script.gdcc.frontend.lowering.cfg.item.SequenceItem;
import gd.script.gdcc.frontend.lowering.cfg.item.SubscriptLoadItem;
import gd.script.gdcc.frontend.lowering.cfg.item.ValueOpItem;
import gd.script.gdcc.frontend.lowering.cfg.region.FrontendForRegion;
import gd.script.gdcc.frontend.lowering.cfg.region.FrontendIfRegion;
import gd.script.gdcc.frontend.lowering.cfg.region.FrontendMatchRegion;
import gd.script.gdcc.frontend.lowering.cfg.region.FrontendWhileRegion;
import gd.script.gdcc.frontend.lowering.pass.body.FrontendBodyLoweringSession;
import gd.script.gdcc.frontend.lowering.pass.FrontendLoweringAnalysisPass;
import gd.script.gdcc.frontend.lowering.pass.FrontendLoweringBodyInsnPass;
import gd.script.gdcc.frontend.lowering.pass.FrontendLoweringBuildCfgPass;
import gd.script.gdcc.frontend.lowering.pass.FrontendLoweringClassSkeletonPass;
import gd.script.gdcc.frontend.lowering.pass.FrontendLoweringFunctionPreparationPass;
import gd.script.gdcc.frontend.parse.FrontendModule;
import gd.script.gdcc.frontend.parse.GdScriptParserService;
import gd.script.gdcc.frontend.sema.FrontendAnalysisData;
import gd.script.gdcc.frontend.sema.FrontendBinding;
import gd.script.gdcc.frontend.sema.FrontendBindingKind;
import gd.script.gdcc.frontend.sema.FrontendExpressionType;
import gd.script.gdcc.frontend.sema.FrontendInterfaceSurface;
import gd.script.gdcc.frontend.sema.FrontendReceiverKind;
import gd.script.gdcc.frontend.sema.FrontendResolvedCall;
import gd.script.gdcc.frontend.sema.FrontendResolvedMember;
import gd.script.gdcc.frontend.sema.FrontendSemanticStage;
import gd.script.gdcc.frontend.sema.analyzer.FrontendBodyOwnerProcedures;
import gd.script.gdcc.frontend.sema.analyzer.FrontendInterfacePhase;
import gd.script.gdcc.frontend.sema.analyzer.FrontendSemanticAnalyzer;
import gd.script.gdcc.frontend.sema.analyzer.FrontendStatementResolver;
import gd.script.gdcc.frontend.sema.analyzer.FrontendSuiteContext;
import gd.script.gdcc.frontend.sema.analyzer.FrontendSuiteResolver;
import gd.script.gdcc.gdextension.ExtensionAPI;
import gd.script.gdcc.gdextension.ExtensionApiLoader;
import gd.script.gdcc.gdextension.ExtensionGlobalConstant;
import gd.script.gdcc.lir.LirBasicBlock;
import gd.script.gdcc.lir.LirFunctionDef;
import gd.script.gdcc.insn.LirEdge;
import gd.script.gdcc.insn.LirInstruction;
import gd.script.gdcc.insn.LirSlot;
import gd.script.gdcc.insn.Operand;
import gd.script.gdcc.insn.Phase.Lir;
import gd.script.gdcc.lir.LirInstructionOps;
import gd.script.gdcc.lir.LirParameterDef;
import gd.script.gdcc.insn.AssertObjectLiveInsn;
import gd.script.gdcc.insn.AssignInsn;
import gd.script.gdcc.insn.AwaitInsn;
import gd.script.gdcc.insn.BinaryOpInsn;
import gd.script.gdcc.insn.BuiltinCastInsn;
import gd.script.gdcc.insn.CallGlobalInsn;
import gd.script.gdcc.insn.CallIntrinsicInsn;
import gd.script.gdcc.insn.CallMethodInsn;
import gd.script.gdcc.insn.CallStaticMethodInsn;
import gd.script.gdcc.insn.ConstructBuiltinInsn;
import gd.script.gdcc.insn.ConstructContainerLiteralInsn;
import gd.script.gdcc.insn.ConstructLambdaInsn;
import gd.script.gdcc.insn.ConstructObjectInsn;
import gd.script.gdcc.insn.ConstructCallableInsn;
import gd.script.gdcc.insn.ConstructSignalInsn;
import gd.script.gdcc.insn.ConstructStandaloneCallableInsn;
import gd.script.gdcc.insn.StandaloneCallableKind;
import gd.script.gdcc.insn.GetVariantTypeInsn;
import gd.script.gdcc.insn.GoIfInsn;
import gd.script.gdcc.insn.GotoInsn;
import gd.script.gdcc.insn.IsInstanceOfInsn;
import gd.script.gdcc.insn.VariantIsNilInsn;
import gd.script.gdcc.insn.LineNumberInsn;
import gd.script.gdcc.insn.LiteralBoolInsn;
import gd.script.gdcc.insn.LiteralFloatInsn;
import gd.script.gdcc.insn.LiteralIntInsn;
import gd.script.gdcc.insn.LiteralNilInsn;
import gd.script.gdcc.insn.LiteralNodePathInsn;
import gd.script.gdcc.insn.LiteralNullInsn;
import gd.script.gdcc.insn.LiteralStringInsn;
import gd.script.gdcc.insn.LiteralStringNameInsn;
import gd.script.gdcc.insn.LoadStaticInsn;
import gd.script.gdcc.insn.LoadPropertyInsn;
import gd.script.gdcc.insn.PackVariantInsn;
import gd.script.gdcc.insn.PropertyAccessMode;
import gd.script.gdcc.insn.ReturnInsn;
import gd.script.gdcc.insn.StorePropertyInsn;
import gd.script.gdcc.insn.StoreStaticInsn;
import gd.script.gdcc.insn.UnaryOpInsn;
import gd.script.gdcc.insn.UnpackVariantInsn;
import gd.script.gdcc.insn.VariantGetInsn;
import gd.script.gdcc.insn.VariantGetIndexedInsn;
import gd.script.gdcc.insn.VariantGetKeyedInsn;
import gd.script.gdcc.insn.VariantGetNamedInsn;
import gd.script.gdcc.insn.VariantSetInsn;
import gd.script.gdcc.insn.VariantSetIndexedInsn;
import gd.script.gdcc.insn.VariantSetKeyedInsn;
import gd.script.gdcc.insn.VariantSetNamedInsn;
import gd.script.gdcc.scope.ClassRegistry;
import gd.script.gdcc.scope.ScopeOwnerKind;
import gd.script.gdcc.type.GdArrayType;
import gd.script.gdcc.type.GdBoolType;
import gd.script.gdcc.type.GdDictionaryType;
import gd.script.gdcc.type.GdExtensionTypeEnum;
import gd.script.gdcc.type.GdccForArrayIterType;
import gd.script.gdcc.type.GdccForDictionaryIterType;
import gd.script.gdcc.type.GdccForFloatIterType;
import gd.script.gdcc.type.GdccForPackedArrayIterType;
import gd.script.gdcc.type.GdccForRangeIterType;
import gd.script.gdcc.type.GdccForStringIterType;
import gd.script.gdcc.type.GdccForVariantIterType;
import gd.script.gdcc.type.GdFloatType;
import gd.script.gdcc.type.GdFloatVectorType;
import gd.script.gdcc.type.GdCallableType;
import gd.script.gdcc.type.GdObjectType;
import gd.script.gdcc.type.GdSignalType;
import gd.script.gdcc.type.GdType;
import gd.script.gdcc.type.GdIntType;
import gd.script.gdcc.type.GdIntVectorType;
import gd.script.gdcc.type.GdNodePathType;
import gd.script.gdcc.type.GdStringNameType;
import gd.script.gdcc.type.GdStringType;
import gd.script.gdcc.type.GdVariantType;
import dev.superice.gdparser.frontend.ast.ArrayExpression;
import dev.superice.gdparser.frontend.ast.AssignmentExpression;
import dev.superice.gdparser.frontend.ast.AttributeExpression;
import dev.superice.gdparser.frontend.ast.AttributeSubscriptStep;
import dev.superice.gdparser.frontend.ast.Block;
import dev.superice.gdparser.frontend.ast.CallExpression;
import dev.superice.gdparser.frontend.ast.DictionaryExpression;
import dev.superice.gdparser.frontend.ast.ExpressionStatement;
import dev.superice.gdparser.frontend.ast.ForStatement;
import dev.superice.gdparser.frontend.ast.FunctionDeclaration;
import dev.superice.gdparser.frontend.ast.SubscriptExpression;
import dev.superice.gdparser.frontend.ast.IdentifierExpression;
import dev.superice.gdparser.frontend.ast.IfStatement;
import dev.superice.gdparser.frontend.ast.LiteralExpression;
import dev.superice.gdparser.frontend.ast.MatchStatement;
import dev.superice.gdparser.frontend.ast.Node;
import dev.superice.gdparser.frontend.ast.Point;
import dev.superice.gdparser.frontend.ast.Range;
import dev.superice.gdparser.frontend.ast.ReturnStatement;
import dev.superice.gdparser.frontend.ast.UnaryExpression;
import dev.superice.gdparser.frontend.ast.VariableDeclaration;
import dev.superice.gdparser.frontend.ast.WhileStatement;
import dev.superice.gdparser.frontend.gdscript.DiagnosticCodes;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;

import static gd.script.gdcc.insn.PropertyAccessMode.DEFAULT;
import static gd.script.gdcc.insn.PropertyAccessMode.RAW;
import static org.junit.jupiter.api.Assertions.*;

class FrontendLoweringBodyInsnPassTest {
    private static final @NotNull Range SYNTHETIC_RANGE = new Range(0, 0, new Point(0, 0), new Point(0, 0));

    @Test
    void inlineAccessIsDirectionalAndDoesNotSpreadToPeersOrLambdas() throws Exception {
        var functions = FrontendAccessorLoweringFixture.lower("""
                class_name AccessorModes
                extends RefCounted

                var other: AccessorModes
                var x: int = 1:
                    get:
                        x += 1
                        self.x += 2
                        var read: Callable = func() -> int: return x
                        var me: AccessorModes = self
                        return x + me.x + other.x
                    set(v):
                        v += 1
                        x = v
                        x += v
                        var write: Callable = func() -> void: x = v
                        other.x = v
                        var me: AccessorModes = self
                        me.x = v
                func helper() -> int:
                    x += 1
                    return x
                """);
        var kind = FunctionLoweringContext.Kind.EXECUTABLE_BODY;
        var getter = requireContext(functions, kind, "AccessorModes", "_field_getter_x");
        var setter = requireContext(functions, kind, "AccessorModes", "_field_setter_x");
        var helper = requireContext(functions, kind, "AccessorModes", "helper");
        var lambda = FunctionLoweringContext.Kind.LAMBDA_BODY;
        var read = requireContext(functions, lambda, "AccessorModes", "_lambda_0");
        var write = requireContext(functions, lambda, "AccessorModes", "_lambda_1");
        assertPropertyModes(getter, "x", List.of(RAW, DEFAULT, RAW, DEFAULT, DEFAULT), List.of(DEFAULT, DEFAULT));
        assertPropertyModes(setter, "x", List.of(DEFAULT), List.of(RAW, RAW, DEFAULT, DEFAULT));
        assertPropertyModes(helper, "x", List.of(DEFAULT, DEFAULT), List.of(DEFAULT));
        assertPropertyModes(read, "x", List.of(DEFAULT), List.of());
        assertPropertyModes(write, "x", List.of(), List.of(DEFAULT));

        var local = requireParameterCopies(setter, "v").get("v");
        var closure = requireOnlyInstruction(setter.targetFunction(), ConstructLambdaInsn.class, ConstructLambdaInsn.class::cast);
        assertTrue(closure.captures().contains(new LirSlot(local)));
        assertNotNull(write.targetFunction().getCapture(local));
        assertNull(write.targetFunction().getCapture("v"));
    }

    @Test
    void staticAccessorModesFollowTheBareIdentifierAndDirectionAcrossCommits() throws Exception {
        var functions = FrontendAccessorLoweringFixture.lower("""
                class_name StaticModes
                extends RefCounted
                static var p: Vector2:
                    get:
                        p.x += 2.0
                        StaticModes.p.x += 1.0
                        return p
                    set(v):
                        p.y = v.y if v.x > 0.0 else 0.0
                        StaticModes.p.x = v.x
                static var x: int: get = fetch, set = put
                static var y: int: get = fetch, set = put
                static var z: int
                static func fetch() -> int:
                    var read: Callable = func() -> int: return x
                    x += 1
                    return x + y + z + StaticModes.x
                static func put(v: int) -> void:
                    var write: Callable = func() -> void: x = v
                    x += v
                    y = v
                    z = v
                    StaticModes.x = v
                """, """
                class_name StaticChild
                extends StaticModes
                func change(other: StaticModes) -> void:
                    x += 1
                    StaticChild.x += 1
                    self.x += 1
                    other.x += 1
                """);
        var body = FunctionLoweringContext.Kind.EXECUTABLE_BODY;
        var owner = "StaticModes";
        assertStaticModes(requireContext(functions, body, owner, "_field_getter_p"), "p",
                List.of(RAW, DEFAULT, RAW), List.of(DEFAULT, DEFAULT));
        assertStaticModes(requireContext(functions, body, owner, "_field_setter_p"), "p",
                List.of(DEFAULT, DEFAULT), List.of(RAW, DEFAULT));
        var fetch = requireContext(functions, body, owner, "fetch");
        var put = requireContext(functions, body, owner, "put");
        assertStaticModes(fetch, "x", List.of(RAW, RAW, DEFAULT), List.of(DEFAULT));
        assertStaticModes(put, "x", List.of(DEFAULT), List.of(RAW, DEFAULT));
        assertStaticModes(fetch, "y", List.of(RAW), List.of());
        assertStaticModes(put, "y", List.of(), List.of(RAW));
        assertStaticModes(fetch, "z", List.of(DEFAULT), List.of());
        assertStaticModes(put, "z", List.of(), List.of(DEFAULT));
        var lambda = FunctionLoweringContext.Kind.LAMBDA_BODY;
        assertStaticModes(requireContext(functions, lambda, owner, "_lambda_0"), "x", List.of(DEFAULT), List.of());
        assertStaticModes(requireContext(functions, lambda, owner, "_lambda_1"), "x", List.of(), List.of(DEFAULT));
        var defaults = List.of(DEFAULT, DEFAULT, DEFAULT, DEFAULT);
        assertStaticModes(requireContext(functions, body, "StaticChild", "change"), "x", defaults, defaults);
    }

    @Test
    void staticGetterSnapshotsItsRawContainerBeforeAKeyRebindsIt() throws Exception {
        var functions = FrontendAccessorLoweringFixture.lower("""
                class_name StaticSnapshot
                extends RefCounted
                static var data: Array[int] = [1]:
                    get:
                        var previous: int = data[key()]
                        return [previous]
                static func key() -> int:
                    data = [2]
                    return 0
                """);
        var getter = requireContext(functions, FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "StaticSnapshot", "_field_getter_data").targetFunction();
        var events = allInstructions(getter).stream().map(instruction -> switch (instruction) {
            case LoadStaticInsn<Lir> read -> read.staticName() + ":" + read.mode();
            case CallStaticMethodInsn<Lir> call -> call.methodName();
            default -> null;
        }).filter(Objects::nonNull).toList();
        assertEquals(List.of("data:" + RAW, "key"), events);
    }

    private static void assertStaticModes(
            FunctionLoweringContext context, String property, List<PropertyAccessMode> reads, List<PropertyAccessMode> writes
    ) {
        var actualReads = new ArrayList<PropertyAccessMode>();
        var actualWrites = new ArrayList<PropertyAccessMode>();
        for (var instruction : allInstructions(context.targetFunction())) {
            if (instruction instanceof LoadStaticInsn<?> load && property.equals(load.staticName())) {
                actualReads.add(load.mode());
            } else if (instruction instanceof StoreStaticInsn<?> store && property.equals(store.staticName())) {
                actualWrites.add(store.mode());
            }
        }
        var location = context.targetFunction().getName() + ": " + property;
        assertEquals(reads, actualReads, location + " reads");
        assertEquals(writes, actualWrites, location + " writes");
    }

    @Test
    void resolvedVariantPropertiesKeepTheirAccessModesAcrossIndexedWrites() throws Exception {
        var functions = FrontendAccessorLoweringFixture.lower("""
                class_name VariantModes
                extends RefCounted
                var p: Variant:
                    get:
                        p[0] = 1.0
                        return p
                    set(v):
                        p[0] = v
                func read(other: VariantModes) -> Variant: return other.p[0]
                func write(other: VariantModes) -> void: other.p[0] += 2.0
                func nested() -> void: self.p["position"].x = 3.0
                func mutate() -> void: self.p[0].append(7)
                func dynamic(other: Variant) -> void: other.p[0] = 3.0
                """);
        var kind = FunctionLoweringContext.Kind.EXECUTABLE_BODY;
        var getter = requireContext(functions, kind, "VariantModes", "_field_getter_p");
        var setter = requireContext(functions, kind, "VariantModes", "_field_setter_p");
        assertPropertyModes(getter, "p", List.of(RAW, RAW), List.of(DEFAULT));
        assertPropertyModes(setter, "p", List.of(DEFAULT), List.of(RAW));
        for (var name : List.of("read", "mutate", "write", "nested")) {
            var function = requireContext(functions, kind, "VariantModes", name);
            var writesBack = name.equals("write") || name.equals("nested");
            assertPropertyModes(function, "p", List.of(DEFAULT), writesBack ? List.of(DEFAULT) : List.of());
            if (name.equals("write")) {
                var instructions = allInstructions(function.targetFunction());
                assertEquals(1, instructions.stream().filter(VariantGetIndexedInsn.class::isInstance).count());
                assertEquals(1, instructions.stream().filter(VariantSetIndexedInsn.class::isInstance).count());
            }
        }
        var dynamic = requireContext(functions, kind, "VariantModes", "dynamic");
        assertPropertyModes(dynamic, "p", List.of(), List.of());
        var instructions = allInstructions(dynamic.targetFunction());
        assertEquals(1, instructions.stream().filter(VariantGetNamedInsn.class::isInstance).count());
        assertEquals(1, instructions.stream().filter(VariantSetNamedInsn.class::isInstance).count());
    }

    @Test
    void sharedNamedAccessorsAndOverridesUseEachDeclaringProperty() throws Exception {
        var functions = FrontendAccessorLoweringFixture.lower("""
                class_name AccessorChild
                extends AccessorBase
                func fetch() -> int: return x + y + z
                func put(v: int) -> void:
                    x = v
                    y = v
                    z = v
                """, """
                class_name AccessorBase
                extends RefCounted
                var x: int: get = fetch, set = put
                var y: int: get = fetch, set = put
                var z: int
                func fetch() -> int: return x + y + z
                func put(v: int) -> void:
                    x = v
                    y = v
                    z = v
                """);
        for (var owner : List.of("AccessorBase", "AccessorChild")) {
            var getter = requireContext(functions, FunctionLoweringContext.Kind.EXECUTABLE_BODY, owner, "fetch");
            var setter = requireContext(functions, FunctionLoweringContext.Kind.EXECUTABLE_BODY, owner, "put");
            for (var name : List.of("x", "y", "z")) {
                var mode = name.equals("z") ? DEFAULT : RAW;
                assertPropertyModes(getter, name, List.of(mode), List.of());
                assertPropertyModes(setter, name, List.of(), List.of(mode));
            }
        }
    }

    @Test
    void onlyTheBareRootUsesRawWhenWritingComponentsAndRefreshingLiveStorage() throws Exception {
        var functions = FrontendAccessorLoweringFixture.lower("""
                class_name ComponentModes
                extends RefCounted
                var other: ComponentModes
                var p: Vector2:
                    get:
                        p.x = 1.0
                        return p
                    set(v):
                        p.y = v.y
                        self.p.x = v.x
                        other.p.y = v.y
                var bounds: Rect2:
                    set(v):
                        bounds.position.x = v.position.x
                var t: Transform3D:
                    get:
                        t.origin.x += 2.0
                        return t
                    set(v):
                        t.origin.x = v.origin.x
                """);
        var kind = FunctionLoweringContext.Kind.EXECUTABLE_BODY;
        var getPoint = requireContext(functions, kind, "ComponentModes", "_field_getter_p");
        var setPoint = requireContext(functions, kind, "ComponentModes", "_field_setter_p");
        assertPropertyModes(getPoint, "p", List.of(RAW, RAW), List.of(DEFAULT));
        assertPropertyModes(getPoint, "x", List.of(), List.of(DEFAULT));
        assertPropertyModes(setPoint, "p", List.of(DEFAULT, DEFAULT, DEFAULT), List.of(RAW, DEFAULT, DEFAULT));
        var setBounds = requireContext(functions, kind, "ComponentModes", "_field_setter_bounds");
        assertRootAccessModes(setBounds, "bounds", DEFAULT, RAW);
        var getter = requireContext(functions, kind, "ComponentModes", "_field_getter_t");
        var setter = requireContext(functions, kind, "ComponentModes", "_field_setter_t");
        assertRootAccessModes(getter, "t", RAW, DEFAULT);
        assertPropertyModes(getter, "origin", List.of(DEFAULT), List.of(DEFAULT));
        assertPropertyModes(getter, "x", List.of(DEFAULT), List.of(DEFAULT));
        assertPropertyModes(setter, "t", List.of(DEFAULT), List.of(RAW));
    }

    @Test
    void bareArrayGetterReadsStorageForKeysAndCallsButNeverRebindsTheSharedArray() throws Exception {
        var functions = FrontendAccessorLoweringFixture.lower("""
                class_name ArrayModes
                extends RefCounted
                var items: Array[int]:
                    get:
                        items[0] += 1
                        items.append(items.size())
                        return items
                    set(v):
                        items[0] = 3
                        items = v
                """);
        var kind = FunctionLoweringContext.Kind.EXECUTABLE_BODY;
        var getter = requireContext(functions, kind, "ArrayModes", "_field_getter_items");
        var setter = requireContext(functions, kind, "ArrayModes", "_field_setter_items");
        assertPropertyModes(getter, "items", List.of(RAW, RAW, RAW, RAW), List.of());
        assertPropertyModes(setter, "items", List.of(DEFAULT), List.of(RAW));
        assertEquals(1, countInstructions(allInstructions(getter.targetFunction()), VariantSetIndexedInsn.class));
        assertEquals(1, countInstructions(allInstructions(setter.targetFunction()), VariantSetIndexedInsn.class));
    }

    private static void assertRootAccessModes(
            FunctionLoweringContext context, String property, PropertyAccessMode read, PropertyAccessMode write
    ) {
        var instructions = allInstructions(context.targetFunction());
        assertEquals(Set.of(read), instructions.stream()
                .filter(i -> i instanceof LoadPropertyInsn<?> load && property.equals(load.propertyName()))
                .map(i -> ((LoadPropertyInsn<?>) i).mode())
                .collect(Collectors.toSet()), property + " reads");
        assertEquals(List.of(write), instructions.stream()
                .filter(i -> i instanceof StorePropertyInsn<?> store && property.equals(store.propertyName()))
                .map(i -> ((StorePropertyInsn<?>) i).mode()).toList(), property + " writes");
    }

    private static void assertPropertyModes(
            FunctionLoweringContext context, String property, List<PropertyAccessMode> reads, List<PropertyAccessMode> writes
    ) {
        var actualReads = new ArrayList<PropertyAccessMode>();
        var actualWrites = new ArrayList<PropertyAccessMode>();
        for (var instruction : allInstructions(context.targetFunction())) {
            if (instruction instanceof LoadPropertyInsn<?> load && property.equals(load.propertyName())) {
                actualReads.add(load.mode());
            } else if (instruction instanceof StorePropertyInsn<?> store && property.equals(store.propertyName())) {
                actualWrites.add(store.mode());
            }
        }
        var location = context.owningClass().getName() + "." + context.targetFunction().getName() + ": " + property;
        assertEquals(reads, actualReads, location + " reads");
        assertEquals(writes, actualWrites, location + " writes");
    }

    @Test
    void copiesWritableParametersOnce() throws Exception {
        var prepared = prepareContext("parameter_loop.gd", """
                class_name ParameterLoop
                extends RefCounted

                func count_down(n: int, total: int = 3) -> int:
                    while n > 0:
                        total += n
                        if total > 20:
                            return total
                        n = n - 1
                        continue
                    return total
                """, Map.of("ParameterLoop", "RuntimeParameterLoop"), true);
        var context = requireContext(prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY, "RuntimeParameterLoop", "count_down");
        var function = context.targetFunction();
        var parameters = List.copyOf(function.getParameters());
        var defaultFunc = function.getParameter("total").defaultValueFunc();
        assertNotNull(defaultFunc);

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        assertFalse(prepared.diagnostics().hasErrors(), () -> prepared.diagnostics().snapshot().toString());
        assertEquals(parameters, function.getParameters());
        assertEquals(defaultFunc, function.getParameter("total").defaultValueFunc());
        var copies = requireParameterCopies(context, "n", "total");
        var instructions = allInstructions(function);
        var header = context.requireFrontendCfgGraph().entryNodeId();
        assertEquals(2, instructions.stream().filter(insn -> insn instanceof GotoInsn(var target)
                && header.equals(LirEdge.labelOf(target))).count(), "Both the prelude and continue enter the loop header");
        assertTrue(assignSourcesByTarget(requireBlock(function, header).getInstructions()).containsValue(copies.get("n")));
        assertEquals(2, countInstructions(instructions, ReturnInsn.class));
        var reads = assignSourcesByTarget(instructions);
        for (var insn : instructions) {
            if (insn instanceof ReturnInsn(var result)) {
                assertEquals(copies.get("total"), reads.get(LirSlot.useId(result)));
            }
        }
        for (var slot : copies.values()) {
            var writes = instructions.stream().filter(insn -> slot.equals(LirInstructionOps.resultId(insn))).toList();
            assertEquals(2, writes.size(), () -> "Expected initialization and one loop write to " + slot);
            assertTrue(writes.stream().anyMatch(insn -> insn instanceof AssignInsn(_, var source)
                    && instructions.stream().anyMatch(op -> op instanceof BinaryOpInsn<Lir>
                    && LirSlot.useId(source).equals(LirInstructionOps.resultId(op)))));
        }
    }

    @Test
    void bareRootIsRefreshedOnlyWhenTheElementActuallyCommits() throws Exception {
        var prepared = prepareContext("live_element_commit.gd", """
                class_name LiveElementCommit
                extends RefCounted
                var items: Array
                func replace() -> float:
                    items = [Vector2(7, 8)]
                    return 2.0
                func change() -> void:
                    items[0].x = replace()
                """, Map.of("LiveElementCommit", "RuntimeLiveElementCommit"), true);
        new FrontendLoweringBodyInsnPass().run(prepared.context());
        assertFalse(prepared.diagnostics().hasErrors(), () -> prepared.diagnostics().snapshot().toString());
        var function = requireContext(prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY, "RuntimeLiveElementCommit", "change").targetFunction();
        var source = requireSingleGoIfBlock(function);
        var branch = assertLirType(GoIfInsn.class, source.getTerminator(), insn -> (GoIfInsn<Lir>) insn);
        var apply = requireBlock(function, LirEdge.labelOf(branch.yes()));
        var skip = requireBlock(function, LirEdge.labelOf(branch.no()));
        var before = requireOnlyBlockInstruction(source, LoadPropertyInsn.class, insn -> (LoadPropertyInsn<Lir>) insn);
        var read = requireOnlyBlockInstruction(source, VariantGetIndexedInsn.class, insn -> (VariantGetIndexedInsn<Lir>) insn);
        var after = requireOnlyBlockInstruction(apply, LoadPropertyInsn.class, insn -> (LoadPropertyInsn<Lir>) insn);
        var write = requireOnlyBlockInstruction(apply, VariantSetIndexedInsn.class, insn -> (VariantSetIndexedInsn<Lir>) insn);
        assertEquals("items", before.propertyName());
        assertEquals("items", after.propertyName());
        assertEquals(LirInstructionOps.resultId(before), LirSlot.useId(read.variant()));
        assertEquals(LirInstructionOps.resultId(after), LirSlot.useId(write.variant()));
        assertNotEquals(requireResultId(before), LirInstructionOps.resultId(after));
        assertEquals(LirSlot.useId(read.index()), LirSlot.useId(write.index()));
        assertEquals(LirInstructionOps.resultId(read), LirSlot.useId(write.value()));
        assertTrue(skip.getNonTerminatorInstructions().stream().noneMatch(LoadPropertyInsn.class::isInstance));
        assertEquals(gotoTarget(apply), gotoTarget(skip));
    }

    @Test
    void namedDictionaryReadConvertsTheKeyBeforeTheKeyedLookup() throws Exception {
        var prepared = prepareContext("named_dictionary_read.gd", """
                class_name NamedDictionaryRead
                extends RefCounted
                var table: Dictionary[float, int]
                func read(h: NamedDictionaryRead, k: int) -> int:
                    return h.table[k]
                """, Map.of("NamedDictionaryRead", "RuntimeNamedDictionaryRead"), true);
        new FrontendLoweringBodyInsnPass().run(prepared.context());
        assertFalse(prepared.diagnostics().hasErrors(), () -> prepared.diagnostics().snapshot().toString());
        var function = requireContext(prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY, "RuntimeNamedDictionaryRead", "read").targetFunction();
        var instructions = allInstructions(function);
        var table = requireOnlyInstruction(function, LoadPropertyInsn.class, insn -> (LoadPropertyInsn<Lir>) insn);
        var cast = requireOnlyInstruction(function, CallIntrinsicInsn.class, insn -> (CallIntrinsicInsn<Lir>) insn);
        var lookup = requireOnlyInstruction(function, VariantGetKeyedInsn.class, insn -> (VariantGetKeyedInsn<Lir>) insn);
        var sources = assignSourcesByTarget(instructions);
        assertEquals("h", sources.get(LirSlot.useId(table.object())));
        assertEquals("table", table.propertyName());
        assertEquals("k", sources.get(onlyVariableOperandId(cast.args())));
        assertEquals("c_int_to_float", cast.intrinsicName());
        assertEquals(GdFloatType.FLOAT, requireIntrinsicResultType(function, cast));
        assertEquals(LirInstructionOps.resultId(cast), LirSlot.useId(lookup.key()));
        assertEquals(LirInstructionOps.resultId(table), LirSlot.useId(lookup.keyedVariant()));
        assertEquals(LirInstructionOps.resultId(lookup), LirSlot.useId(requireOnlyReturnInsn(function).returnValue()));
    }

    @Test
    void routesNestedParameterWritesWithoutRepeatingKeyOrValue() throws Exception {
        var prepared = prepareContext("parameter_fields.gd", """
                class_name ParameterFields
                extends RefCounted

                func next_key() -> int:
                    return 0

                func next_value() -> Variant:
                    return 9

                func change(t: Transform2D, indexed: Variant) -> void:
                    t.origin.x += 1.0
                    indexed[next_key()] = next_value()
                """, Map.of("ParameterFields", "RuntimeParameterFields"), true);
        var context = requireContext(prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY, "RuntimeParameterFields", "change");

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        assertFalse(prepared.diagnostics().hasErrors(), () -> prepared.diagnostics().snapshot().toString());
        var copies = requireParameterCopies(context, "t", "indexed");
        var function = context.targetFunction();
        var instructions = allInstructions(function);
        var stores = instructions.stream().filter(StorePropertyInsn.class::isInstance)
                .map(insn -> (StorePropertyInsn<Lir>) insn).toList();
        assertEquals(List.of("x", "origin"), stores.stream().map(StorePropertyInsn::propertyName).toList());
        assertEquals(LirSlot.useId(stores.getFirst().object()), LirSlot.useId(stores.getLast().value()));
        assertEquals(copies.get("t"), LirSlot.useId(stores.getLast().object()));
        var key = requireCallNamed(function, "next_key");
        var value = requireCallNamed(function, "next_value");
        var set = requireOnlyInstruction(function, VariantSetIndexedInsn.class, insn -> (VariantSetIndexedInsn<Lir>) insn);
        assertEquals(copies.get("indexed"), LirSlot.useId(set.variant()));
        assertEquals(LirInstructionOps.resultId(key), LirSlot.useId(set.index()));
        assertEquals(LirInstructionOps.resultId(value), LirSlot.useId(set.value()));
        assertTrue(instructionIndex(instructions, value) < instructionIndex(instructions, key));
        assertTrue(instructionIndex(instructions, key) < instructionIndex(instructions, set));
    }

    @Test
    void keepsReadOnlyParametersBorrowed() throws Exception {
        var prepared = prepareContext("parameter_borrow.gd", """
                class_name ParameterBorrow
                extends RefCounted

                func read(n: int) -> int:
                    return n

                func shared(a: Array[int], r: Resource, p: PackedInt32Array) -> int:
                    a.push_back(7)
                    r.resource_name = "changed"
                    p.append(9)
                    return a.size()
                """, Map.of("ParameterBorrow", "RuntimeParameterBorrow"), true);
        var contexts = prepared.context().requireFunctionLoweringContexts();
        var read = requireContext(contexts, FunctionLoweringContext.Kind.EXECUTABLE_BODY, "RuntimeParameterBorrow", "read");
        var shared = requireContext(contexts, FunctionLoweringContext.Kind.EXECUTABLE_BODY, "RuntimeParameterBorrow", "shared");
        var readSlots = new LinkedHashSet<>(read.targetFunction().getVariables().keySet());

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        assertFalse(prepared.diagnostics().hasErrors(), () -> prepared.diagnostics().snapshot().toString());
        for (var context : List.of(read, shared)) {
            var function = context.targetFunction();
            assertEquals(context.requireFrontendCfgGraph().entryNodeId(), function.getEntryBlockId());
            assertFalse(function.getVariables().keySet().stream().anyMatch(id -> id.startsWith("cfg_param_")));
        }
        var result = LirSlot.useId(requireOnlyReturnInsn(read.targetFunction()).returnValue());
        assertTrue(readSlots.add(result));
        assertEquals(readSlots, read.targetFunction().getVariables().keySet());
        assertTrue(read.targetFunction().getVariableById("n").ref());
        assertEquals("n", assignSourcesByTarget(allInstructions(read.targetFunction())).get(result));
        assertEquals("a", LirSlot.useId(requireCallNamed(shared.targetFunction(), "push_back").object()));
        assertEquals("p", LirSlot.useId(requireCallNamed(shared.targetFunction(), "append").object()));
        var store = requireOnlyInstruction(shared.targetFunction(), StorePropertyInsn.class, insn -> (StorePropertyInsn<Lir>) insn);
        assertEquals("r", LirSlot.useId(store.object()));
    }

    @Test
    void routesParameterReceiverThroughLocal() throws Exception {
        var prepared = prepareContext("parameter_receiver.gd", """
                class_name ParameterReceiver
                extends Node

                signal tick

                func next_item(seed: int) -> int:
                    return seed

                func direct(p: Variant, seed: int) -> void:
                    p.append(seed)

                func snapshot(p: Variant, seed: int) -> void:
                    p.append(next_item(seed))

                func suspended(p: Variant, seed: int) -> void:
                    var resumed = await tick
                    p.append(next_item(seed))

                func await_argument(p: Variant) -> void:
                    p.append(await tick)
                """, Map.of("ParameterReceiver", "RuntimeParameterReceiver"), true);
        var contexts = prepared.context().requireFunctionLoweringContexts();
        var direct = requireContext(contexts, FunctionLoweringContext.Kind.EXECUTABLE_BODY, "RuntimeParameterReceiver", "direct");
        var snapshot = requireContext(contexts, FunctionLoweringContext.Kind.EXECUTABLE_BODY, "RuntimeParameterReceiver", "snapshot");
        var suspended = requireContext(contexts, FunctionLoweringContext.Kind.EXECUTABLE_BODY, "RuntimeParameterReceiver", "suspended");
        var awaitArgument = requireContext(contexts, FunctionLoweringContext.Kind.EXECUTABLE_BODY, "RuntimeParameterReceiver", "await_argument");

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        assertFalse(prepared.diagnostics().hasErrors(), () -> prepared.diagnostics().snapshot().toString());
        var aliasSlot = requireParameterCopies(direct, "p").get("p");
        assertEquals(aliasSlot, LirSlot.useId(requireCallNamed(direct.targetFunction(), "append").object()));
        var aliasInstructions = allInstructions(direct.targetFunction());
        assertEquals(0, countInstructions(aliasInstructions, GoIfInsn.class));
        assertEquals(1, aliasInstructions.stream().filter(insn -> aliasSlot.equals(LirInstructionOps.resultId(insn))).count());
        assertFalse(assignSourcesByTarget(aliasInstructions).containsValue(aliasSlot));

        assertSnapshotReceiver(snapshot.targetFunction(), requireParameterCopies(snapshot, "p").get("p"),
                requireCallNamed(snapshot.targetFunction(), "next_item"));
        var frame = suspended.targetFunction();
        assertTrue(frame.isCoroutine());
        assertTrue(frame.getVariableById("p").ref());
        assertEquals(suspended.requireFrontendCfgGraph().entryNodeId(), frame.getEntryBlockId());
        assertSnapshotReceiver(frame, "p", requireCallNamed(frame, "next_item"));

        var awaiting = awaitArgument.targetFunction();
        assertTrue(awaiting.isCoroutine());
        assertTrue(awaiting.getVariableById("p").ref());
        assertEquals(awaitArgument.requireFrontendCfgGraph().entryNodeId(), awaiting.getEntryBlockId());
        var await = requireOnlyInstruction(awaiting, AwaitInsn.class, AwaitInsn.class::cast);
        assertEquals(LirInstructionOps.resultId(await), onlyVariableOperandId(requireCallNamed(awaiting, "append").args()));
        assertSnapshotReceiver(awaiting, "p", await);
    }

    private static void assertSnapshotReceiver(
            @NotNull LirFunctionDef function, @NotNull String slot, @NotNull LirInstruction<Lir> argument
    ) {
        var instructions = allInstructions(function);
        var call = requireCallNamed(function, "append");
        var snapshot = LirSlot.useId(call.object());
        assertNotEquals(slot, snapshot);
        var reads = instructions.stream().filter(insn -> snapshot.equals(LirInstructionOps.resultId(insn))).toList();
        assertEquals(List.of(AssignInsn.lir(snapshot, slot)), reads);
        assertTrue(instructionIndex(instructions, reads.getFirst()) < instructionIndex(instructions, argument));
        assertTrue(instructionIndex(instructions, argument) < instructionIndex(instructions, call));
        assertFalse(instructions.contains(AssignInsn.lir(slot, snapshot)));
        assertNoReceiverWriteback(instructions);
    }

    private static void assertNoReceiverWriteback(@NotNull List<LirInstruction<Lir>> instructions) {
        assertTrue(instructions.stream().noneMatch(i -> i instanceof CallGlobalInsn<?> call
                && call.functionName().equals("gdcc_variant_requires_writeback")));
        assertEquals(0, countInstructions(instructions, GoIfInsn.class));
        assertEquals(0, countInstructions(instructions, StorePropertyInsn.class));
        assertEquals(0, countInstructions(instructions, StoreStaticInsn.class));
    }

    private static @NotNull Map<String, String> requireParameterCopies(
            @NotNull FunctionLoweringContext context, String... names
    ) {
        var function = context.targetFunction();
        var entry = requireBlock(function, function.getEntryBlockId());
        var graphEntry = context.requireFrontendCfgGraph().entryNodeId();
        assertNotEquals(graphEntry, entry.id());
        assertEquals(graphEntry, gotoTarget(entry));
        var initializers = entry.getNonTerminatorInstructions();
        assertEquals(names.length, initializers.size());
        var copies = new LinkedHashMap<String, String>();
        for (var i = 0; i < names.length; i++) {
            var name = names[i];
            var init = assertInstanceOf(AssignInsn.class, initializers.get(i));
            assertEquals(name, LirSlot.useId(init.source()));
            var target = requireResultId(init);
            assertTrue(function.getVariableById(name).ref());
            assertFalse(function.getVariableById(target).ref());
            assertEquals(function.getParameter(name).type(), requireVariableType(function, target));
            assertFalse(copies.containsValue(target));
            copies.put(name, target);
        }
        for (var block : function) {
            if (block == entry) {
                continue;
            }
            for (var insn : block.getInstructions()) {
                assertFalse(copies.containsKey(LirInstructionOps.resultId(insn)), insn::toString);
                for (var operand : LirInstructionOps.operands(insn)) {
                    if (operand instanceof LirSlot(var id)) {
                        assertFalse(copies.containsKey(id), insn::toString);
                    }
                    assertNotEquals(new LirEdge(entry.id()), operand, "No CFG edge may repeat parameter initialization");
                }
            }
        }
        return Map.copyOf(copies);
    }

    @Test
    void runLowersCompoundAssignmentOnLocalIntoBinaryOpAndFinalAssign() throws Exception {
        var prepared = prepareContext(
                "body_insn_compound_local.gd",
                """
                        class_name BodyInsnCompoundLocal
                        extends RefCounted
                        
                        func ping(seed: int) -> int:
                            var count := seed
                            count += 1
                            return count
                        """,
                Map.of("BodyInsnCompoundLocal", "RuntimeBodyInsnCompoundLocal"),
                true
        );
        var pingContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnCompoundLocal",
                "ping"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var instructions = allInstructions(pingContext.targetFunction());
        var compoundInsn = requireOnlyInstruction(pingContext.targetFunction(), BinaryOpInsn.class, typedInstruction -> (BinaryOpInsn<Lir>) typedInstruction);
        var assignSources = assignSourcesByTarget(instructions);

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertEquals(GodotOperator.ADD, compoundInsn.op()),
                () -> assertEquals(LirInstructionOps.resultId(compoundInsn), assignSources.get("count")),
                () -> assertEquals(0, countInstructions(instructions, PackVariantInsn.class)),
                () -> assertEquals(0, countInstructions(instructions, UnpackVariantInsn.class))
        );
    }

    @Test
    void runLowersStringFormatBinaryIntoModuleInsnAfterContainerConstruction() throws Exception {
        var prepared = prepareContext(
                "body_insn_string_format.gd",
                """
                        class_name BodyInsnStringFormat
                        extends RefCounted
                        
                        func ping(name: String, hp: int) -> String:
                            return "%s=%d" % [name, hp]
                        """,
                Map.of("BodyInsnStringFormat", "RuntimeBodyInsnStringFormat"),
                true
        );
        var pingContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnStringFormat",
                "ping"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var formatInsn = requireOnlyInstruction(pingContext.targetFunction(), BinaryOpInsn.class, typedInstruction -> (BinaryOpInsn<Lir>) typedInstruction);
        var containerInsn = requireOnlyInstruction(pingContext.targetFunction(), ConstructContainerLiteralInsn.class, typedInstruction -> (ConstructContainerLiteralInsn<Lir>) typedInstruction);
        var literalInsn = requireOnlyInstruction(pingContext.targetFunction(), LiteralStringInsn.class, typedInstruction -> (LiteralStringInsn<Lir>) typedInstruction);
        var returnInsn = requireOnlyInstruction(pingContext.targetFunction(), ReturnInsn.class, typedInstruction -> (ReturnInsn<Lir>) typedInstruction);
        var function = pingContext.targetFunction();

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertEquals(GodotOperator.MODULE, formatInsn.op()),
                () -> assertEquals(2, containerInsn.elements().size()),
                // The array literal is built first and consumed as the right operand of MODULE.
                () -> assertEquals(LirInstructionOps.resultId(literalInsn), LirSlot.useId(formatInsn.left())),
                () -> assertEquals(LirInstructionOps.resultId(containerInsn), LirSlot.useId(formatInsn.right())),
                () -> assertEquals(LirInstructionOps.resultId(formatInsn), LirSlot.useId(returnInsn.returnValue())),
                // Slot types keep the MODULE(String, Array) -> String contract the backend relies on.
                () -> assertEquals(GdStringType.STRING, requireVariableType(function, LirSlot.useId(formatInsn.left()))),
                () -> assertEquals(
                        new GdArrayType(GdVariantType.VARIANT),
                        requireVariableType(function, LirSlot.useId(formatInsn.right()))
                ),
                () -> assertEquals(GdStringType.STRING, requireVariableType(function, LirInstructionOps.resultId(formatInsn)))
        );
    }

    @Test
    void runLowersStringFormatCompoundAssignmentOnLocalIntoModuleAndAssign() throws Exception {
        var prepared = prepareContext(
                "body_insn_string_format_compound.gd",
                """
                        class_name BodyInsnStringFormatCompound
                        extends RefCounted
                        
                        func ping(args: Array) -> String:
                            var label := "hp=%s"
                            label %= args
                            return label
                        """,
                Map.of("BodyInsnStringFormatCompound", "RuntimeBodyInsnStringFormatCompound"),
                true
        );
        var pingContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnStringFormatCompound",
                "ping"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var instructions = allInstructions(pingContext.targetFunction());
        var compoundInsn = requireOnlyInstruction(pingContext.targetFunction(), BinaryOpInsn.class, typedInstruction -> (BinaryOpInsn<Lir>) typedInstruction);
        var assignSources = assignSourcesByTarget(instructions);

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertEquals(GodotOperator.MODULE, compoundInsn.op()),
                () -> assertEquals(LirInstructionOps.resultId(compoundInsn), assignSources.get("label"))
        );
    }

    /// An untyped function is Variant-returning, so an implicit fallthrough without an explicit
    /// return must not emit a value-less terminator (the backend rejects those for non-void
    /// functions): the stop block materializes a Variant nil slot and returns it.
    @Test
    void runMaterializesReturnNilForUntypedFunctionFallthrough() throws Exception {
        var prepared = prepareContext(
                "body_insn_implicit_return_nil.gd",
                """
                        class_name BodyInsnImplicitReturnNil
                        extends RefCounted
                        
                        func ping():
                            pass
                        """,
                Map.of("BodyInsnImplicitReturnNil", "RuntimeBodyInsnImplicitReturnNil"),
                true
        );
        var pingContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnImplicitReturnNil",
                "ping"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var nilInsn = requireOnlyInstruction(pingContext.targetFunction(), LiteralNilInsn.class, typedInstruction -> (LiteralNilInsn<Lir>) typedInstruction);
        var returnInsn = requireOnlyInstruction(pingContext.targetFunction(), ReturnInsn.class, typedInstruction -> (ReturnInsn<Lir>) typedInstruction);
        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertInstanceOf(GdVariantType.class, pingContext.targetFunction().getReturnType()),
                () -> assertEquals(LirInstructionOps.resultId(nilInsn), LirSlot.useId(returnInsn.returnValue()))
        );
    }

    @Test
    void runLowersCompoundAssignmentOnPropertyThroughLoadBinaryOpAndStore() throws Exception {
        var prepared = prepareContext(
                "body_insn_compound_property.gd",
                """
                        class_name BodyInsnCompoundProperty
                        extends RefCounted
                        
                        var hp: int = 10
                        
                        func ping(seed: int) -> int:
                            hp -= seed
                            return hp
                        """,
                Map.of("BodyInsnCompoundProperty", "RuntimeBodyInsnCompoundProperty"),
                true
        );
        var pingContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnCompoundProperty",
                "ping"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var instructions = allInstructions(pingContext.targetFunction());
        var compoundInsn = requireOnlyInstruction(pingContext.targetFunction(), BinaryOpInsn.class, typedInstruction -> (BinaryOpInsn<Lir>) typedInstruction);
        var propertyLoads = instructions.stream()
                .filter(LoadPropertyInsn.class::isInstance)
                .map(typedInstruction -> (LoadPropertyInsn<Lir>) typedInstruction)
                .filter(instruction -> instruction.propertyName().equals("hp"))
                .toList();
        var propertyStores = instructions.stream()
                .filter(StorePropertyInsn.class::isInstance)
                .map(typedInstruction -> (StorePropertyInsn<Lir>) typedInstruction)
                .filter(instruction -> instruction.propertyName().equals("hp"))
                .toList();

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertEquals(GodotOperator.SUBTRACT, compoundInsn.op()),
                () -> assertEquals(2, propertyLoads.size()),
                () -> assertEquals(1, propertyStores.size()),
                () -> assertEquals(LirInstructionOps.resultId(compoundInsn), LirSlot.useId(propertyStores.getFirst().value()))
        );
    }

    /// Bare read/write/compound assignment on a static var must lower through `LoadStaticInsn` /
    /// `StoreStaticInsn` (guards the `PropertyDef`-based staticness check in
    /// `FrontendBodyLoweringSession.isStaticPropertyBinding`), never through instance property
    /// instructions.
    ///
    /// This test drives the shared-semantic harness directly (same shape as the cast integration
    /// test) instead of `prepareContext`.
    @Test
    void runLowersBareStaticPropertyAccessThroughStaticInstructions() throws Exception {
        var diagnostics = new DiagnosticManager();
        var unit = new GdScriptParserService().parseUnit(
                Path.of("tmp", "body_insn_static_property.gd"),
                """
                        class_name BodyInsnStaticProperty
                        extends RefCounted
                        
                        static var counter: int = 0
                        var instance_field: int = 0
                        
                        func bump() -> int:
                            counter += 1
                            instance_field = counter
                            return instance_field
                        """,
                diagnostics
        );
        assertTrue(diagnostics.isEmpty(), () -> "Unexpected parse diagnostics: " + diagnostics.snapshot());
        var classRegistry = new ClassRegistry(ExtensionApiLoader.loadDefault());
        var module = new FrontendModule(
                "test_module",
                List.of(unit),
                Map.of("BodyInsnStaticProperty", "RuntimeBodyInsnStaticProperty")
        );
        var analysisData = new FrontendSemanticAnalyzer().analyze(module, classRegistry, diagnostics);
        assertFalse(diagnostics.hasErrors(), () -> "Unexpected semantic errors: " + diagnostics.snapshot());

        var context = new FrontendLoweringContext(module, classRegistry, diagnostics);
        context.publishAnalysisData(analysisData);
        new FrontendLoweringClassSkeletonPass().run(context);
        new FrontendLoweringFunctionPreparationPass().run(context);
        new FrontendLoweringBuildCfgPass().run(context);
        var bumpContext = requireContext(
                context.requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnStaticProperty",
                "bump"
        );

        new FrontendLoweringBodyInsnPass().run(context);

        var instructions = allInstructions(bumpContext.targetFunction());
        var staticLoads = instructions.stream()
                .filter(LoadStaticInsn.class::isInstance)
                .map(typedInstruction -> (LoadStaticInsn<Lir>) typedInstruction)
                .filter(instruction -> instruction.staticName().equals("counter"))
                .toList();
        var staticStores = instructions.stream()
                .filter(StoreStaticInsn.class::isInstance)
                .map(typedInstruction -> (StoreStaticInsn<Lir>) typedInstruction)
                .filter(instruction -> instruction.staticName().equals("counter"))
                .toList();
        var instanceLoadsForCounter = instructions.stream()
                .filter(LoadPropertyInsn.class::isInstance)
                .map(typedInstruction -> (LoadPropertyInsn<Lir>) typedInstruction)
                .filter(instruction -> instruction.propertyName().equals("counter"))
                .toList();
        var instanceStoresForCounter = instructions.stream()
                .filter(StorePropertyInsn.class::isInstance)
                .map(typedInstruction -> (StorePropertyInsn<Lir>) typedInstruction)
                .filter(instruction -> instruction.propertyName().equals("counter"))
                .toList();
        var instanceLoadsForField = instructions.stream()
                .filter(LoadPropertyInsn.class::isInstance)
                .map(typedInstruction -> (LoadPropertyInsn<Lir>) typedInstruction)
                .filter(instruction -> instruction.propertyName().equals("instance_field"))
                .toList();

        assertAll(
                () -> assertFalse(diagnostics.hasErrors()),
                () -> assertEquals(2, staticLoads.size()),
                () -> assertEquals(1, staticStores.size()),
                () -> assertTrue(instanceLoadsForCounter.isEmpty(),
                        "static var must not lower to instance property loads"),
                () -> assertTrue(instanceStoresForCounter.isEmpty(),
                        "static var must not lower to instance property stores"),
                () -> assertEquals(1, instanceLoadsForField.size(),
                        "instance property access must stay on instance instructions")
        );
    }

    /// Method calls on a bare static container member (`names.append(...)` in statement position,
    /// `names.size()` in value position) must lower with the receiver loaded through
    /// `LoadStaticInsn` and never emit a post-call `StoreStaticInsn` receiver write-back: the
    /// static property leaf is the terminal storage boundary and `Array` is a reference carrier
    /// mutated in place.
    @Test
    void runLowersStaticContainerMethodCallsWithoutReceiverWriteback() throws Exception {
        var diagnostics = new DiagnosticManager();
        var unit = new GdScriptParserService().parseUnit(
                Path.of("tmp", "body_insn_static_container_call.gd"),
                """
                        class_name BodyInsnStaticContainerCall
                        extends RefCounted
                        
                        static var names: Array[String]
                        
                        func ping() -> int:
                            names.append("x")
                            return names.size()
                        """,
                diagnostics
        );
        assertTrue(diagnostics.isEmpty(), () -> "Unexpected parse diagnostics: " + diagnostics.snapshot());
        var classRegistry = new ClassRegistry(ExtensionApiLoader.loadDefault());
        var module = new FrontendModule(
                "test_module",
                List.of(unit),
                Map.of("BodyInsnStaticContainerCall", "RuntimeBodyInsnStaticContainerCall")
        );
        var analysisData = new FrontendSemanticAnalyzer().analyze(module, classRegistry, diagnostics);
        assertFalse(diagnostics.hasErrors(), () -> "Unexpected semantic errors: " + diagnostics.snapshot());

        var context = new FrontendLoweringContext(module, classRegistry, diagnostics);
        context.publishAnalysisData(analysisData);
        new FrontendLoweringClassSkeletonPass().run(context);
        new FrontendLoweringFunctionPreparationPass().run(context);
        new FrontendLoweringBuildCfgPass().run(context);
        var pingContext = requireContext(
                context.requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnStaticContainerCall",
                "ping"
        );

        new FrontendLoweringBodyInsnPass().run(context);

        var instructions = allInstructions(pingContext.targetFunction());
        var staticLoads = instructions.stream()
                .filter(LoadStaticInsn.class::isInstance)
                .map(typedInstruction -> (LoadStaticInsn<Lir>) typedInstruction)
                .filter(instruction -> instruction.staticName().equals("names"))
                .toList();
        var staticStores = instructions.stream()
                .filter(StoreStaticInsn.class::isInstance)
                .map(typedInstruction -> (StoreStaticInsn<Lir>) typedInstruction)
                .filter(instruction -> instruction.staticName().equals("names"))
                .toList();
        var methodCalls = instructions.stream()
                .filter(CallMethodInsn.class::isInstance)
                .map(typedInstruction -> (CallMethodInsn<Lir>) typedInstruction)
                .toList();

        assertAll(
                () -> assertFalse(diagnostics.hasErrors()),
                () -> assertEquals(2, methodCalls.size()),
                () -> assertEquals("append", methodCalls.getFirst().methodName()),
                () -> assertEquals("size", methodCalls.get(1).methodName()),
                // Each call loads the shared container exactly once as its receiver.
                () -> assertEquals(2, staticLoads.size()),
                () -> assertEquals(LirInstructionOps.resultId(staticLoads.getFirst()), LirSlot.useId(methodCalls.getFirst().object())),
                () -> assertEquals(LirInstructionOps.resultId(staticLoads.get(1)), LirSlot.useId(methodCalls.get(1).object())),
                () -> assertTrue(staticStores.isEmpty(),
                        "reference-carrier receiver mutation must not write back to static storage")
        );
    }

    /// A named (instance-receiver) subscript read on a static container (`peer.table["k"]`) must
    /// load the named base from shared storage into a scratch slot typed with the declared
    /// container type — never Variant — so the backend static load/store assignability checks
    /// hold. The receiver expression is still evaluated for side effects, but no Variant named
    /// route may appear.
    @Test
    void runLowersNamedStaticContainerSubscriptReadWithTypedScratch() throws Exception {
        var diagnostics = new DiagnosticManager();
        var unit = new GdScriptParserService().parseUnit(
                Path.of("tmp", "body_insn_named_static_subscript.gd"),
                """
                        class_name BodyInsnNamedStaticSubscript
                        extends RefCounted
                        
                        static var table: Dictionary = {"k": 1}
                        
                        func read_via(peer: BodyInsnNamedStaticSubscript) -> int:
                            return peer.table["k"]
                        """,
                diagnostics
        );
        assertTrue(diagnostics.isEmpty(), () -> "Unexpected parse diagnostics: " + diagnostics.snapshot());
        var classRegistry = new ClassRegistry(ExtensionApiLoader.loadDefault());
        var module = new FrontendModule(
                "test_module",
                List.of(unit),
                Map.of("BodyInsnNamedStaticSubscript", "RuntimeBodyInsnNamedStaticSubscript")
        );
        var analysisData = new FrontendSemanticAnalyzer().analyze(module, classRegistry, diagnostics);
        assertFalse(diagnostics.hasErrors(), () -> "Unexpected semantic errors: " + diagnostics.snapshot());

        var context = new FrontendLoweringContext(module, classRegistry, diagnostics);
        context.publishAnalysisData(analysisData);
        new FrontendLoweringClassSkeletonPass().run(context);
        new FrontendLoweringFunctionPreparationPass().run(context);
        new FrontendLoweringBuildCfgPass().run(context);
        var readContext = requireContext(
                context.requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnNamedStaticSubscript",
                "read_via"
        );

        new FrontendLoweringBodyInsnPass().run(context);

        var instructions = allInstructions(readContext.targetFunction());
        var staticLoads = instructions.stream()
                .filter(LoadStaticInsn.class::isInstance)
                .map(typedInstruction -> (LoadStaticInsn<Lir>) typedInstruction)
                .filter(instruction -> instruction.staticName().equals("table"))
                .toList();

        assertAll(
                () -> assertFalse(diagnostics.hasErrors()),
                () -> assertEquals(1, staticLoads.size()),
                () -> assertInstanceOf(
                        GdDictionaryType.class,
                        readContext.targetFunction().getVariableById(requireResultId(staticLoads.getFirst())).type(),
                        "named static container scratch must carry the declared container type"
                ),
                () -> assertTrue(instructions.stream()
                        .noneMatch(instruction -> instruction instanceof VariantGetNamedInsn<Lir>
                                || instruction instanceof VariantSetNamedInsn<Lir>))
        );
    }

    /// Instance-syntax access to a static var (`receiver.x`, `self.x`) warns at semantic level
    /// and must still lower through `LoadStaticInsn` / `StoreStaticInsn` targeting the declaring
    /// class's shared storage. A call-result receiver proves side-effect evaluation is preserved
    /// while no instance field instruction is emitted for the static member.
    @Test
    void runLowersInstanceStyleStaticAccessThroughStaticInstructions() throws Exception {
        var diagnostics = new DiagnosticManager();
        var unit = new GdScriptParserService().parseUnit(
                Path.of("tmp", "body_insn_instance_static_access.gd"),
                """
                        class_name BodyInsnInstanceStaticAccess
                        extends RefCounted
                        
                        static var shared: int = 7
                        var instance_field: int = 0
                        
                        static func make_worker() -> BodyInsnInstanceStaticAccess:
                            return BodyInsnInstanceStaticAccess.new()
                        
                        func bump() -> int:
                            make_worker().shared += 1
                            self.shared = instance_field
                            return self.shared
                        """,
                diagnostics
        );
        assertTrue(diagnostics.isEmpty(), () -> "Unexpected parse diagnostics: " + diagnostics.snapshot());
        var classRegistry = new ClassRegistry(ExtensionApiLoader.loadDefault());
        var module = new FrontendModule("test_module", List.of(unit));
        var analysisData = new FrontendSemanticAnalyzer().analyze(module, classRegistry, diagnostics);

        var context = new FrontendLoweringContext(module, classRegistry, diagnostics);
        context.publishAnalysisData(analysisData);
        new FrontendLoweringClassSkeletonPass().run(context);
        new FrontendLoweringFunctionPreparationPass().run(context);
        new FrontendLoweringBuildCfgPass().run(context);
        var bumpContext = requireContext(
                context.requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "BodyInsnInstanceStaticAccess",
                "bump"
        );

        new FrontendLoweringBodyInsnPass().run(context);

        var instructions = allInstructions(bumpContext.targetFunction());
        var staticLoads = instructions.stream()
                .filter(LoadStaticInsn.class::isInstance)
                .map(typedInstruction -> (LoadStaticInsn<Lir>) typedInstruction)
                .filter(instruction -> instruction.staticName().equals("shared"))
                .toList();
        var staticStores = instructions.stream()
                .filter(StoreStaticInsn.class::isInstance)
                .map(typedInstruction -> (StoreStaticInsn<Lir>) typedInstruction)
                .filter(instruction -> instruction.staticName().equals("shared"))
                .toList();
        var instanceAccessesForShared = instructions.stream()
                .filter(instruction -> switch (instruction) {
                    case LoadPropertyInsn<Lir> load -> load.propertyName().equals("shared");
                    case StorePropertyInsn<Lir> store -> store.propertyName().equals("shared");
                    default -> false;
                })
                .toList();
        var sideEffectCalls = instructions.stream()
                .filter(CallStaticMethodInsn.class::isInstance)
                .map(typedInstruction -> (CallStaticMethodInsn<Lir>) typedInstruction)
                .filter(instruction -> instruction.methodName().equals("make_worker"))
                .toList();

        assertAll(
                () -> assertFalse(diagnostics.hasErrors()),
                () -> assertEquals(2, staticLoads.size()),
                () -> assertEquals(2, staticStores.size()),
                () -> assertTrue(instanceAccessesForShared.isEmpty(),
                        "instance-style static access must not lower to instance property instructions"),
                () -> assertEquals(1, sideEffectCalls.size(),
                        "receiver expression with side effects must still be evaluated")
        );
    }

    /// A static var initializer lowers into a hidden static zero-parameter init function that
    /// returns the materialized value; no `self` slot and no instance field instruction may
    /// appear. A sibling static reference (`base + 41`) must read shared storage through
    /// `LoadStaticInsn` inside the init function.
    @Test
    void runLowersStaticPropertyInitializersIntoZeroParamStaticInitFunctions() throws Exception {
        var diagnostics = new DiagnosticManager();
        var unit = new GdScriptParserService().parseUnit(
                Path.of("tmp", "body_insn_static_property_init.gd"),
                """
                        class_name BodyInsnStaticPropertyInit
                        extends RefCounted
                        
                        static var base: int = 1
                        static var derived: int = base + 41
                        """,
                diagnostics
        );
        assertTrue(diagnostics.isEmpty(), () -> "Unexpected parse diagnostics: " + diagnostics.snapshot());
        var classRegistry = new ClassRegistry(ExtensionApiLoader.loadDefault());
        var module = new FrontendModule("test_module", List.of(unit));
        var analysisData = new FrontendSemanticAnalyzer().analyze(module, classRegistry, diagnostics);

        var context = new FrontendLoweringContext(module, classRegistry, diagnostics);
        context.publishAnalysisData(analysisData);
        new FrontendLoweringClassSkeletonPass().run(context);
        new FrontendLoweringFunctionPreparationPass().run(context);
        new FrontendLoweringBuildCfgPass().run(context);
        var baseInitContext = requireContext(
                context.requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.PROPERTY_INIT,
                "BodyInsnStaticPropertyInit",
                "_field_init_base"
        );
        var derivedInitContext = requireContext(
                context.requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.PROPERTY_INIT,
                "BodyInsnStaticPropertyInit",
                "_field_init_derived"
        );

        new FrontendLoweringBodyInsnPass().run(context);

        var baseInstructions = allInstructions(baseInitContext.targetFunction());
        var baseLiteral = baseInstructions.stream()
                .filter(LiteralIntInsn.class::isInstance)
                .map(typedInstruction -> (LiteralIntInsn<Lir>) typedInstruction)
                .findFirst()
                .orElseThrow(() -> new AssertionError("static init must materialize the literal initializer"));
        var baseReturn = baseInstructions.stream()
                .filter(ReturnInsn.class::isInstance)
                .map(typedInstruction -> (ReturnInsn<Lir>) typedInstruction)
                .findFirst()
                .orElseThrow(() -> new AssertionError("static init must end in a ReturnInsn"));
        var derivedInstructions = allInstructions(derivedInitContext.targetFunction());
        var derivedStaticLoads = derivedInstructions.stream()
                .filter(LoadStaticInsn.class::isInstance)
                .map(typedInstruction -> (LoadStaticInsn<Lir>) typedInstruction)
                .filter(instruction -> instruction.staticName().equals("base"))
                .toList();
        var instanceFieldAccesses = Stream.concat(baseInstructions.stream(), derivedInstructions.stream())
                .filter(instruction -> instruction instanceof LoadPropertyInsn<Lir>
                        || instruction instanceof StorePropertyInsn<Lir>)
                .toList();

        assertAll(
                () -> assertFalse(diagnostics.hasErrors()),
                () -> assertTrue(baseInitContext.targetFunction().isStatic()),
                () -> assertTrue(baseInitContext.targetFunction().isHidden()),
                () -> assertEquals(0, baseInitContext.targetFunction().getParameterCount()),
                () -> assertEquals(1L, baseLiteral.value()),
                () -> assertEquals(LirInstructionOps.resultId(baseLiteral), LirSlot.useId(baseReturn.returnValue())),
                () -> assertEquals(1, derivedStaticLoads.size(),
                        "sibling static reference inside a static initializer must load shared storage"),
                () -> assertEquals("BodyInsnStaticPropertyInit", derivedStaticLoads.getFirst().className()),
                () -> assertTrue(instanceFieldAccesses.isEmpty(),
                        "static init helpers must not touch instance field storage")
        );
    }

    /// The receiver call still runs, but the shared static container is never rebound.
    @Test
    void runLowersStaticContainerSubscriptThroughStaticStorageRoute() throws Exception {
        var diagnostics = new DiagnosticManager();
        var unit = new GdScriptParserService().parseUnit(
                Path.of("tmp", "body_insn_static_container_access.gd"),
                """
                        class_name BodyInsnStaticContainerAccess
                        extends RefCounted
                        
                        static var values: Array[int] = [1, 2]
                        static var table: Dictionary = {}
                        static var typed_table: Dictionary[float, int] = {}
                        var instance_list: Array[int] = []
                        
                        static func make_worker() -> BodyInsnStaticContainerAccess:
                            return BodyInsnStaticContainerAccess.new()
                        
                        func read_via_instance() -> int:
                            var worker: BodyInsnStaticContainerAccess = BodyInsnStaticContainerAccess.new()
                            return worker.values[0]
                        
                        func write_via_self(v: int) -> void:
                            self.values[1] = v
                            table["k"] = v
                        
                        func write_typed_key(v: int) -> void:
                            self.typed_table[1] = v
                        
                        func compound_via_call_receiver(v: int) -> void:
                            make_worker().values[0] += v
                        
                        func instance_contrast(i: int) -> int:
                            self.instance_list[i] = i
                            return self.instance_list[0]
                        """,
                diagnostics
        );
        assertTrue(diagnostics.isEmpty(), () -> "Unexpected parse diagnostics: " + diagnostics.snapshot());
        var classRegistry = new ClassRegistry(ExtensionApiLoader.loadDefault());
        var module = new FrontendModule("test_module", List.of(unit));
        var analysisData = new FrontendSemanticAnalyzer().analyze(module, classRegistry, diagnostics);

        var context = new FrontendLoweringContext(module, classRegistry, diagnostics);
        context.publishAnalysisData(analysisData);
        new FrontendLoweringClassSkeletonPass().run(context);
        new FrontendLoweringFunctionPreparationPass().run(context);
        new FrontendLoweringBuildCfgPass().run(context);

        new FrontendLoweringBodyInsnPass().run(context);

        var readInstructions = allInstructions(requireContext(
                context.requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "BodyInsnStaticContainerAccess",
                "read_via_instance"
        ).targetFunction());
        var writeInstructions = allInstructions(requireContext(
                context.requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "BodyInsnStaticContainerAccess",
                "write_via_self"
        ).targetFunction());
        var compoundInstructions = allInstructions(requireContext(
                context.requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "BodyInsnStaticContainerAccess",
                "compound_via_call_receiver"
        ).targetFunction());
        var contrastInstructions = allInstructions(requireContext(
                context.requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "BodyInsnStaticContainerAccess",
                "instance_contrast"
        ).targetFunction());
        var typedInstructions = allInstructions(requireContext(
                context.requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "BodyInsnStaticContainerAccess",
                "write_typed_key"
        ).targetFunction());

        var writeDump = writeInstructions.stream().map(Object::toString).collect(Collectors.joining("\n"));
        var compoundDump = compoundInstructions.stream().map(Object::toString).collect(Collectors.joining("\n"));
        assertAll(
                () -> assertFalse(diagnostics.hasErrors()),
                // read: static load feeds the indexed read; no named-member variant route.
                () -> assertEquals(1, readInstructions.stream()
                                .filter(LoadStaticInsn.class::isInstance)
                                .map(typedInstruction -> (LoadStaticInsn<Lir>) typedInstruction)
                                .filter(instruction -> instruction.staticName().equals("values"))
                                .count(),
                        () -> readInstructions.stream().map(Object::toString).collect(Collectors.joining("\n"))),
                () -> assertEquals(1, readInstructions.stream()
                        .filter(VariantGetIndexedInsn.class::isInstance)
                        .count()),
                () -> assertTrue(readInstructions.stream()
                                .noneMatch(VariantGetNamedInsn.class::isInstance),
                        "static container read must not use VariantGetNamedInsn"),
                () -> assertEquals(2, writeInstructions.stream()
                        .filter(LoadStaticInsn.class::isInstance)
                        .count(), writeDump),
                () -> assertEquals(0, writeInstructions.stream()
                        .filter(StoreStaticInsn.class::isInstance)
                        .map(typedInstruction -> (StoreStaticInsn<Lir>) typedInstruction)
                        .filter(instruction -> instruction.staticName().equals("values"))
                        .count(), writeDump),
                () -> assertEquals(1, writeInstructions.stream()
                        .filter(VariantSetIndexedInsn.class::isInstance)
                        .count(), writeDump),
                // The bare Dictionary write freezes the generic variant-set family (same as the
                // instance bare route); keyed specialization is anchored by dedicated subscript
                // family tests.
                () -> assertEquals(1, writeInstructions.stream()
                        .filter(VariantSetInsn.class::isInstance)
                        .count(), writeDump),
                () -> assertTrue(writeInstructions.stream()
                                .noneMatch(VariantSetNamedInsn.class::isInstance),
                        "static container write must not use VariantSetNamedInsn"),
                () -> assertEquals(1, compoundInstructions.stream()
                        .filter(LoadStaticInsn.class::isInstance)
                        .count(), compoundDump),
                () -> assertEquals(0, compoundInstructions.stream()
                        .filter(StoreStaticInsn.class::isInstance)
                        .count(), compoundDump),
                () -> assertTrue(compoundInstructions.stream()
                                .filter(CallStaticMethodInsn.class::isInstance)
                                .map(typedInstruction -> (CallStaticMethodInsn<Lir>) typedInstruction)
                                .anyMatch(instruction -> instruction.methodName().equals("make_worker")),
                        compoundDump),
                () -> assertTrue(compoundInstructions.stream()
                        .noneMatch(instruction -> instruction instanceof VariantGetNamedInsn<Lir>
                                || instruction instanceof VariantSetNamedInsn<Lir>)),
                () -> assertTrue(contrastInstructions.stream()
                        .noneMatch(instruction -> instruction instanceof VariantGetNamedInsn<Lir>
                                || instruction instanceof VariantSetNamedInsn<Lir>
                                || instruction instanceof PackVariantInsn<Lir>)),
                () -> assertEquals(2, contrastInstructions.stream()
                        .filter(LoadPropertyInsn.class::isInstance)
                        .map(typedInstruction -> (LoadPropertyInsn<Lir>) typedInstruction)
                        .filter(instruction -> instruction.propertyName().equals("instance_list"))
                        .count()),
                () -> assertEquals(1, contrastInstructions.stream()
                        .filter(VariantSetIndexedInsn.class::isInstance)
                        .count()),
                () -> assertEquals(1, contrastInstructions.stream()
                        .filter(VariantGetIndexedInsn.class::isInstance)
                        .count()),
                () -> assertEquals(0, contrastInstructions.stream()
                        .filter(StorePropertyInsn.class::isInstance)
                        .map(typedInstruction -> (StorePropertyInsn<Lir>) typedInstruction)
                        .filter(instruction -> instruction.propertyName().equals("instance_list"))
                        .count()),
                () -> assertEquals(1, typedInstructions.stream()
                        .filter(LoadStaticInsn.class::isInstance)
                        .map(typedInstruction -> (LoadStaticInsn<Lir>) typedInstruction)
                        .filter(instruction -> instruction.staticName().equals("typed_table"))
                        .count()),
                () -> assertEquals(1, typedInstructions.stream()
                                .filter(VariantSetKeyedInsn.class::isInstance)
                                .count(),
                        () -> typedInstructions.stream().map(Object::toString).collect(Collectors.joining("\n"))),
                () -> assertEquals(0, typedInstructions.stream()
                        .filter(StoreStaticInsn.class::isInstance)
                        .map(typedInstruction -> (StoreStaticInsn<Lir>) typedInstruction)
                        .filter(instruction -> instruction.staticName().equals("typed_table"))
                        .count()),
                () -> assertTrue(typedInstructions.stream()
                        .noneMatch(instruction -> instruction instanceof VariantGetNamedInsn<Lir>
                                || instruction instanceof VariantSetNamedInsn<Lir>
                                || instruction instanceof VariantSetInsn<Lir>))
        );
    }

    /// Bare `values[i]` (identifier head) on a static container routes the container load through
    /// `LoadStaticInsn` and the element mutation through an in-place indexed store. The terminal
    /// static commit step is compile-time skipped for reference carriers (Array/Dictionary mutate
    /// in place), exactly like the instance bare route skips `StorePropertyInsn`; this pins the
    /// contract so the attribute-subscript fix cannot diverge from it.
    @Test
    void runLowersBareStaticContainerSubscriptThroughStaticStorageRoute() throws Exception {
        var diagnostics = new DiagnosticManager();
        var unit = new GdScriptParserService().parseUnit(
                Path.of("tmp", "body_insn_bare_static_container.gd"),
                """
                        class_name BodyInsnBareStaticContainer
                        extends RefCounted
                        
                        static var values: Array[int] = [1, 2]
                        
                        func bump() -> int:
                            values[0] += 1
                            return values[1]
                        """,
                diagnostics
        );
        assertTrue(diagnostics.isEmpty(), () -> "Unexpected parse diagnostics: " + diagnostics.snapshot());
        var classRegistry = new ClassRegistry(ExtensionApiLoader.loadDefault());
        var module = new FrontendModule("test_module", List.of(unit));
        var analysisData = new FrontendSemanticAnalyzer().analyze(module, classRegistry, diagnostics);

        var context = new FrontendLoweringContext(module, classRegistry, diagnostics);
        context.publishAnalysisData(analysisData);
        new FrontendLoweringClassSkeletonPass().run(context);
        new FrontendLoweringFunctionPreparationPass().run(context);
        new FrontendLoweringBuildCfgPass().run(context);
        var bumpContext = requireContext(
                context.requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "BodyInsnBareStaticContainer",
                "bump"
        );

        new FrontendLoweringBodyInsnPass().run(context);

        var instructions = allInstructions(bumpContext.targetFunction());
        var staticLoads = instructions.stream()
                .filter(LoadStaticInsn.class::isInstance)
                .map(typedInstruction -> (LoadStaticInsn<Lir>) typedInstruction)
                .toList();
        var indexedStores = instructions.stream()
                .filter(VariantSetIndexedInsn.class::isInstance)
                .map(typedInstruction -> (VariantSetIndexedInsn<Lir>) typedInstruction)
                .toList();
        assertAll(
                () -> assertFalse(diagnostics.hasErrors()),
                // One load for the compound read-modify-write, one for the return read.
                () -> assertEquals(2, staticLoads.size()),
                () -> assertTrue(staticLoads.stream()
                        .allMatch(instruction -> instruction.staticName().equals("values")
                                && instruction.className().equals("BodyInsnBareStaticContainer"))),
                () -> assertEquals(1, indexedStores.size()),
                () -> assertEquals(LirInstructionOps.resultId(staticLoads.getFirst()), LirSlot.useId(indexedStores.getFirst().variant()),
                        "the indexed store must mutate the static-loaded container temp"),
                () -> assertEquals(0, instructions.stream()
                        .filter(StoreStaticInsn.class::isInstance)
                        .count()),
                () -> assertTrue(instructions.stream()
                        .noneMatch(instruction -> instruction instanceof VariantGetNamedInsn<Lir>
                                || instruction instanceof VariantSetNamedInsn<Lir>
                                || instruction instanceof LoadPropertyInsn<Lir>
                                || instruction instanceof StorePropertyInsn<Lir>))
        );
    }

    /// Type-meta head `Worker.values[i]` lowers isomorphically to the bare `values[i]` route: the
    /// container load is a `LoadStaticInsn`, element mutation is an in-place indexed/keyed store, and
    /// the terminal static commit is compile-time skipped for reference carriers. The start class
    /// stays pinned to the expression's type-meta owner (`SubWorker.values` loads from `SubWorker`).
    @Test
    void runLowersTypeMetaHeadStaticContainerSubscriptThroughStaticStorageRoute() throws Exception {
        var prepared = prepareContext(
                "body_insn_type_meta_head_container.gd",
                """
                        class_name BodyInsnTypeMetaHeadContainer
                        extends RefCounted
                        
                        class Worker:
                            static var values: Array[int] = [1, 2]
                            static var typed_table: Dictionary[float, int] = {}
                        
                        class SubWorker extends Worker:
                            pass
                        
                        func read_via_type_meta() -> int:
                            return Worker.values[0]
                        
                        func write_via_type_meta(v: int) -> void:
                            Worker.values[1] = v
                        
                        func write_typed_key(v: int) -> void:
                            Worker.typed_table[1] = v
                        
                        func compound_via_inherited(v: int) -> void:
                            SubWorker.values[0] += v
                        """,
                Map.of(
                        "BodyInsnTypeMetaHeadContainer",
                        "RuntimeBodyInsnTypeMetaHeadContainer"
                ),
                true
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var readInstructions = allInstructions(requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnTypeMetaHeadContainer",
                "read_via_type_meta"
        ).targetFunction());
        var writeInstructions = allInstructions(requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnTypeMetaHeadContainer",
                "write_via_type_meta"
        ).targetFunction());
        var keyedInstructions = allInstructions(requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnTypeMetaHeadContainer",
                "write_typed_key"
        ).targetFunction());
        var compoundInstructions = allInstructions(requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnTypeMetaHeadContainer",
                "compound_via_inherited"
        ).targetFunction());
        var readStaticLoads = readInstructions.stream()
                .filter(LoadStaticInsn.class::isInstance)
                .map(typedInstruction -> (LoadStaticInsn<Lir>) typedInstruction)
                .toList();
        var compoundStaticLoads = compoundInstructions.stream()
                .filter(LoadStaticInsn.class::isInstance)
                .map(typedInstruction -> (LoadStaticInsn<Lir>) typedInstruction)
                .toList();

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                // Read: one static container load feeding one indexed read, never the named route.
                () -> assertEquals(1, readStaticLoads.size()),
                () -> assertTrue(readStaticLoads.stream()
                        .allMatch(instruction -> instruction.staticName().equals("values")
                                && instruction.className().endsWith("__sub__Worker"))),
                () -> assertEquals(1, readInstructions.stream()
                        .filter(VariantGetIndexedInsn.class::isInstance)
                        .count()),
                () -> assertTrue(readInstructions.stream()
                        .noneMatch(instruction -> instruction instanceof VariantGetNamedInsn<Lir>
                                || instruction instanceof LoadPropertyInsn<Lir>)),
                // Write: static load + in-place indexed store, no writeback for the Array carrier.
                () -> assertEquals(1, writeInstructions.stream()
                        .filter(LoadStaticInsn.class::isInstance)
                        .count()),
                () -> assertEquals(1, writeInstructions.stream()
                        .filter(VariantSetIndexedInsn.class::isInstance)
                        .count()),
                () -> assertEquals(0, writeInstructions.stream()
                        .filter(StoreStaticInsn.class::isInstance)
                        .count()),
                () -> assertTrue(writeInstructions.stream()
                        .noneMatch(instruction -> instruction instanceof VariantSetNamedInsn<Lir>
                                || instruction instanceof VariantSetInsn<Lir>
                                || instruction instanceof StorePropertyInsn<Lir>)),
                // Typed dictionary: keyed mutation, still no static writeback.
                () -> assertEquals(1, keyedInstructions.stream()
                        .filter(VariantSetKeyedInsn.class::isInstance)
                        .count()),
                () -> assertEquals(0, keyedInstructions.stream()
                        .filter(StoreStaticInsn.class::isInstance)
                        .count()),
                () -> assertTrue(keyedInstructions.stream()
                        .noneMatch(instruction -> instruction instanceof VariantSetNamedInsn<Lir>
                                || instruction instanceof VariantSetInsn<Lir>)),
                // Inherited start class: the container loads from the expression's type-meta owner.
                () -> assertEquals(1, compoundStaticLoads.size()),
                () -> assertTrue(compoundStaticLoads.stream()
                        .allMatch(instruction -> instruction.staticName().equals("values")
                                && instruction.className().endsWith("__sub__SubWorker"))),
                () -> assertEquals(1, compoundInstructions.stream()
                        .filter(VariantGetIndexedInsn.class::isInstance)
                        .count()),
                () -> assertEquals(1, compoundInstructions.stream()
                        .filter(VariantSetIndexedInsn.class::isInstance)
                        .count()),
                () -> assertEquals(0, compoundInstructions.stream()
                        .filter(StoreStaticInsn.class::isInstance)
                        .count())
        );
    }

    /// Typed container loads keep their key conversions without storing a shared container back.
    @Test
    void runLowersTypedInstanceContainerSubscriptThroughPropertyRoute() throws Exception {
        var prepared = prepareContext(
                "body_insn_typed_instance_container.gd",
                """
                        class_name BodyInsnTypedInstanceContainer
                        extends RefCounted
                        
                        var items: Array[int] = []
                        var table: Dictionary[float, int] = {}
                        var payloads: PackedInt32Array = PackedInt32Array()
                        
                        func read_items(obj: BodyInsnTypedInstanceContainer, i: int) -> int:
                            return obj.items[i]
                        
                        func write_items(obj: BodyInsnTypedInstanceContainer, i: int, v: int) -> void:
                            obj.items[i] = v
                        
                        func compound_items(obj: BodyInsnTypedInstanceContainer, i: int, v: int) -> void:
                            obj.items[i] += v
                        
                        func write_typed_key(obj: BodyInsnTypedInstanceContainer, k: int, v: int) -> void:
                            obj.table[k] = v
                        
                        func write_packed(obj: BodyInsnTypedInstanceContainer, i: int, v: int) -> void:
                            obj.payloads[i] = v
                        """,
                Map.of(
                        "BodyInsnTypedInstanceContainer",
                        "RuntimeBodyInsnTypedInstanceContainer"
                ),
                true
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var readInstructions = allInstructions(requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnTypedInstanceContainer",
                "read_items"
        ).targetFunction());
        var writeInstructions = allInstructions(requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnTypedInstanceContainer",
                "write_items"
        ).targetFunction());
        var compoundInstructions = allInstructions(requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnTypedInstanceContainer",
                "compound_items"
        ).targetFunction());
        var keyedInstructions = allInstructions(requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnTypedInstanceContainer",
                "write_typed_key"
        ).targetFunction());
        var packedInstructions = allInstructions(requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnTypedInstanceContainer",
                "write_packed"
        ).targetFunction());

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                // Read: one property container load feeding one indexed read, never the named route.
                () -> assertEquals(1, readInstructions.stream()
                        .filter(LoadPropertyInsn.class::isInstance)
                        .map(typedInstruction -> (LoadPropertyInsn<Lir>) typedInstruction)
                        .filter(instruction -> instruction.propertyName().equals("items"))
                        .count()),
                () -> assertEquals(1, readInstructions.stream()
                        .filter(VariantGetIndexedInsn.class::isInstance)
                        .count()),
                () -> assertTrue(readInstructions.stream()
                        .noneMatch(instruction -> instruction instanceof VariantGetNamedInsn<Lir>
                                || instruction instanceof PackVariantInsn<Lir>)),
                () -> assertEquals(1, writeInstructions.stream()
                        .filter(LoadPropertyInsn.class::isInstance)
                        .map(typedInstruction -> (LoadPropertyInsn<Lir>) typedInstruction)
                        .filter(instruction -> instruction.propertyName().equals("items"))
                        .count()),
                () -> assertEquals(1, writeInstructions.stream()
                        .filter(VariantSetIndexedInsn.class::isInstance)
                        .count()),
                () -> assertEquals(0, writeInstructions.stream()
                        .filter(StorePropertyInsn.class::isInstance)
                        .map(typedInstruction -> (StorePropertyInsn<Lir>) typedInstruction)
                        .filter(instruction -> instruction.propertyName().equals("items"))
                        .count()),
                () -> assertTrue(writeInstructions.stream()
                        .noneMatch(instruction -> instruction instanceof VariantSetNamedInsn<Lir>
                                || instruction instanceof VariantSetInsn<Lir>
                                || instruction instanceof PackVariantInsn<Lir>)),
                () -> assertEquals(1, compoundInstructions.stream()
                        .filter(LoadPropertyInsn.class::isInstance)
                        .map(typedInstruction -> (LoadPropertyInsn<Lir>) typedInstruction)
                        .filter(instruction -> instruction.propertyName().equals("items"))
                        .count()),
                () -> assertEquals(1, compoundInstructions.stream()
                        .filter(VariantGetIndexedInsn.class::isInstance)
                        .count()),
                () -> assertEquals(1, compoundInstructions.stream()
                        .filter(VariantSetIndexedInsn.class::isInstance)
                        .count()),
                () -> assertEquals(0, compoundInstructions.stream()
                        .filter(StorePropertyInsn.class::isInstance)
                        .map(typedInstruction -> (StorePropertyInsn<Lir>) typedInstruction)
                        .filter(instruction -> instruction.propertyName().equals("items"))
                        .count()),
                () -> assertTrue(compoundInstructions.stream()
                        .noneMatch(instruction -> instruction instanceof VariantGetNamedInsn<Lir>
                                || instruction instanceof VariantSetNamedInsn<Lir>)),
                () -> assertEquals(1, keyedInstructions.stream()
                        .filter(CallIntrinsicInsn.class::isInstance)
                        .map(typedInstruction -> (CallIntrinsicInsn<Lir>) typedInstruction)
                        .filter(instruction -> instruction.intrinsicName().equals("c_int_to_float"))
                        .count()),
                () -> assertEquals(1, keyedInstructions.stream()
                        .filter(LoadPropertyInsn.class::isInstance)
                        .map(typedInstruction -> (LoadPropertyInsn<Lir>) typedInstruction)
                        .filter(instruction -> instruction.propertyName().equals("table"))
                        .count()),
                () -> assertEquals(1, keyedInstructions.stream()
                        .filter(VariantSetKeyedInsn.class::isInstance)
                        .count()),
                () -> assertEquals(0, keyedInstructions.stream()
                        .filter(StorePropertyInsn.class::isInstance)
                        .map(typedInstruction -> (StorePropertyInsn<Lir>) typedInstruction)
                        .filter(instruction -> instruction.propertyName().equals("table"))
                        .count()),
                () -> assertTrue(keyedInstructions.stream()
                        .noneMatch(instruction -> instruction instanceof VariantGetNamedInsn<Lir>
                                || instruction instanceof VariantSetNamedInsn<Lir>
                                || instruction instanceof VariantSetInsn<Lir>)),
                () -> assertEquals(1, packedInstructions.stream()
                        .filter(LoadPropertyInsn.class::isInstance)
                        .map(typedInstruction -> (LoadPropertyInsn<Lir>) typedInstruction)
                        .filter(instruction -> instruction.propertyName().equals("payloads"))
                        .count()),
                () -> assertEquals(1, packedInstructions.stream()
                        .filter(VariantSetIndexedInsn.class::isInstance)
                        .count()),
                () -> assertEquals(0, packedInstructions.stream()
                        .filter(StorePropertyInsn.class::isInstance)
                        .map(typedInstruction -> (StorePropertyInsn<Lir>) typedInstruction)
                        .filter(instruction -> instruction.propertyName().equals("payloads"))
                        .count()),
                () -> assertTrue(packedInstructions.stream()
                        .noneMatch(instruction -> instruction instanceof VariantGetNamedInsn<Lir>
                                || instruction instanceof VariantSetNamedInsn<Lir>
                                || instruction instanceof PackVariantInsn<Lir>))
        );
    }

    /// A Vector2 element needs a commit even though the owning Array does not.
    @Test
    void runCommitsTypedInstanceContainerThroughPropertyRouteInDeepChain() throws Exception {
        var prepared = prepareContext(
                "body_insn_typed_instance_deep_chain.gd",
                """
                        class_name BodyInsnTypedInstanceDeepChain
                        extends RefCounted
                        
                        var vectors: Array[Vector2] = []
                        
                        func write_deep(obj: BodyInsnTypedInstanceDeepChain, i: int, v: float) -> void:
                            obj.vectors[i].x = v
                        """,
                Map.of(
                        "BodyInsnTypedInstanceDeepChain",
                        "RuntimeBodyInsnTypedInstanceDeepChain"
                ),
                true
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var instructions = allInstructions(requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnTypedInstanceDeepChain",
                "write_deep"
        ).targetFunction());

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                // Leaf: the value-semantic element's property store targets the indexed element temp.
                () -> assertEquals(1, instructions.stream()
                        .filter(StorePropertyInsn.class::isInstance)
                        .map(typedInstruction -> (StorePropertyInsn<Lir>) typedInstruction)
                        .filter(instruction -> instruction.propertyName().equals("x"))
                        .count()),
                () -> assertEquals(1, instructions.stream()
                        .filter(LoadPropertyInsn.class::isInstance)
                        .map(typedInstruction -> (LoadPropertyInsn<Lir>) typedInstruction)
                        .filter(instruction -> instruction.propertyName().equals("vectors"))
                        .count()),
                () -> assertEquals(1, instructions.stream()
                        .filter(VariantGetIndexedInsn.class::isInstance)
                        .count()),
                () -> assertEquals(1, instructions.stream()
                        .filter(VariantSetIndexedInsn.class::isInstance)
                        .count()),
                () -> assertTrue(instructions.stream()
                        .noneMatch(instruction -> instruction instanceof VariantGetNamedInsn<Lir>
                                || instruction instanceof VariantSetNamedInsn<Lir>
                                || instruction instanceof PackVariantInsn<Lir>)),
                () -> assertEquals(0, instructions.stream()
                        .filter(StorePropertyInsn.class::isInstance)
                        .map(typedInstruction -> (StorePropertyInsn<Lir>) typedInstruction)
                        .filter(instruction -> instruction.propertyName().equals("vectors"))
                        .count())
        );
    }

    @Test
    void typeMetaValuePrefixCommitsToStaticStorage() throws Exception {
        var prepared = prepareContext("static_prefix.gd", """
                class_name StaticPrefix
                extends RefCounted
                class C:
                    static var p: Vector2
                class IntegerC:
                    static var p: Vector2i
                func change() -> void:
                    C.p.x += 2.0
                func change_int() -> void:
                    IntegerC.p.x += 2""", Map.of("StaticPrefix", "RuntimeStaticPrefix"), true);
        new FrontendLoweringBodyInsnPass().run(prepared.context());
        for (var name : List.of("change", "change_int")) {
            var function = requireContext(prepared.context().requireFunctionLoweringContexts(),
                    FunctionLoweringContext.Kind.EXECUTABLE_BODY, "RuntimeStaticPrefix", name).targetFunction();
            var load = requireOnlyInstruction(function, LoadStaticInsn.class, insn -> (LoadStaticInsn<Lir>) insn);
            var store = requireOnlyInstruction(function, StoreStaticInsn.class, insn -> (StoreStaticInsn<Lir>) insn);
            assertEquals("p", load.staticName());
            assertEquals(load.className(), store.className());
            assertEquals("p", store.staticName());
            assertEquals(LirInstructionOps.resultId(load), LirSlot.useId(store.value()));
        }
    }

    @Test
    void staticVariantReceiverCallsUseEachLoadedValueWithoutStoringItBack() throws Exception {
        var prepared = prepareContext("static_variant_receiver.gd", """
                class_name StaticVariantReceiver
                extends RefCounted
                static var v: Variant = []
                func change() -> void:
                    StaticVariantReceiver.v.append(7)
                    v.append(9)
                """, Map.of("StaticVariantReceiver", "RuntimeStaticVariantReceiver"), true);
        new FrontendLoweringBodyInsnPass().run(prepared.context());
        var function = requireContext(prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY, "RuntimeStaticVariantReceiver", "change").targetFunction();
        var instructions = allInstructions(function);
        var loads = instructions.stream().filter(LoadStaticInsn.class::isInstance).toList();
        var calls = instructions.stream().filter(CallMethodInsn.class::isInstance)
                .map(i -> (CallMethodInsn<Lir>) i).toList();
        assertEquals(2, loads.size());
        assertEquals(List.of("append", "append"), calls.stream().map(CallMethodInsn::methodName).toList());
        for (var i = 0; i < calls.size(); i++) {
            assertEquals(LirInstructionOps.resultId(loads.get(i)), LirSlot.useId(calls.get(i).object()));
        }
        assertNoReceiverWriteback(instructions);
    }

    /// Direct type-meta property writes (`Worker.shared = v`, `Worker.shared += v`) lower through the
    /// static storage route: a single `StoreStaticInsn` for plain assignment, load-op-store for
    /// compound assignment, and never the instance property instructions.
    @Test
    void runLowersTypeMetaHeadStaticPropertyWritesThroughStoreStaticInsn() throws Exception {
        var prepared = prepareContext(
                "body_insn_type_meta_head_property_write.gd",
                """
                        class_name BodyInsnTypeMetaHeadPropertyWrite
                        extends RefCounted
                        
                        class Worker:
                            static var shared: int = 7
                        
                        func write_plain(v: int) -> void:
                            Worker.shared = v
                        
                        func compound_plain(v: int) -> void:
                            Worker.shared += v
                        """,
                Map.of(
                        "BodyInsnTypeMetaHeadPropertyWrite",
                        "RuntimeBodyInsnTypeMetaHeadPropertyWrite"
                ),
                true
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var writeInstructions = allInstructions(requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnTypeMetaHeadPropertyWrite",
                "write_plain"
        ).targetFunction());
        var compoundInstructions = allInstructions(requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnTypeMetaHeadPropertyWrite",
                "compound_plain"
        ).targetFunction());

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertEquals(0, writeInstructions.stream()
                        .filter(LoadStaticInsn.class::isInstance)
                        .count()),
                () -> assertEquals(1, writeInstructions.stream()
                        .filter(StoreStaticInsn.class::isInstance)
                        .map(typedInstruction -> (StoreStaticInsn<Lir>) typedInstruction)
                        .filter(instruction -> instruction.staticName().equals("shared")
                                && instruction.className().endsWith("__sub__Worker"))
                        .count()),
                () -> assertTrue(writeInstructions.stream()
                        .noneMatch(instruction -> instruction instanceof LoadPropertyInsn<Lir>
                                || instruction instanceof StorePropertyInsn<Lir>)),
                () -> assertEquals(1, compoundInstructions.stream()
                        .filter(LoadStaticInsn.class::isInstance)
                        .map(typedInstruction -> (LoadStaticInsn<Lir>) typedInstruction)
                        .filter(instruction -> instruction.staticName().equals("shared"))
                        .count()),
                () -> assertEquals(1, compoundInstructions.stream()
                        .filter(BinaryOpInsn.class::isInstance)
                        .count()),
                () -> assertEquals(1, compoundInstructions.stream()
                        .filter(StoreStaticInsn.class::isInstance)
                        .count()),
                () -> assertTrue(compoundInstructions.stream()
                        .noneMatch(instruction -> instruction instanceof LoadPropertyInsn<Lir>
                                || instruction instanceof StorePropertyInsn<Lir>))
        );
    }

    /// Variant static containers keep the bare-form writeback contract on the type-meta head route:
    /// the in-place generic store is unconditional and `gdcc_variant_requires_writeback` gates the
    /// `StoreStaticInsn` in the apply block.
    @Test
    void runAppliesRuntimeGatedWritebackForVariantTypeMetaHeadContainer() throws Exception {
        var prepared = prepareContext(
                "body_insn_type_meta_variant_container.gd",
                """
                        class_name BodyInsnTypeMetaVariantContainer
                        extends RefCounted
                        
                        class Worker:
                            static var untyped_list: Variant = []
                        
                        func write_variant(v: int) -> void:
                            Worker.untyped_list[0] = v
                        """,
                Map.of(
                        "BodyInsnTypeMetaVariantContainer",
                        "RuntimeBodyInsnTypeMetaVariantContainer"
                ),
                true
        );
        var writeContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnTypeMetaVariantContainer",
                "write_variant"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var function = writeContext.targetFunction();
        var instructions = allInstructions(function);
        var entryBlock = requireBlock(function, "seq_0");
        var gateCalls = entryBlock.getNonTerminatorInstructions().stream()
                .filter(CallGlobalInsn.class::isInstance)
                .map(typedInstruction -> (CallGlobalInsn<Lir>) typedInstruction)
                .toList();
        var gateBranch = assertLirType(GoIfInsn.class, entryBlock.getTerminator(), typedInstruction -> (GoIfInsn<Lir>) typedInstruction);
        var applyBlock = requireBlock(function, LirEdge.labelOf(gateBranch.yes()));
        var applyStores = applyBlock.getNonTerminatorInstructions().stream()
                .filter(StoreStaticInsn.class::isInstance)
                .map(typedInstruction -> (StoreStaticInsn<Lir>) typedInstruction)
                .toList();

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertEquals(1, instructions.stream()
                        .filter(LoadStaticInsn.class::isInstance)
                        .map(typedInstruction -> (LoadStaticInsn<Lir>) typedInstruction)
                        .filter(instruction -> instruction.staticName().equals("untyped_list"))
                        .count()),
                () -> assertEquals(1, instructions.stream()
                        .filter(VariantSetIndexedInsn.class::isInstance)
                        .count()),
                () -> assertEquals(1, gateCalls.size()),
                () -> assertEquals("gdcc_variant_requires_writeback", gateCalls.getFirst().functionName()),
                () -> assertEquals(LirInstructionOps.resultId(gateCalls.getFirst()), LirSlot.useId(gateBranch.condition())),
                () -> assertEquals(1, applyStores.size()),
                () -> assertTrue(applyStores.stream()
                        .allMatch(instruction -> instruction.staticName().equals("untyped_list"))),
                () -> assertEquals(1, instructions.stream()
                        .filter(StoreStaticInsn.class::isInstance)
                        .count())
        );
    }

    /// Drift guard: when the published container member on a type-meta head subscript anchor loses
    /// its static declaration site, the STATIC_CONTEXT property commit step can no longer take the
    /// static route and must fail fast instead of silently emitting an instance-route writeback.
    @Test
    void runFailsFastWhenTypeMetaHeadSubscriptContainerMemberLosesStaticDeclarationSite() throws Exception {
        var prepared = prepareContext(
                "body_insn_type_meta_head_subscript_member_drift.gd",
                """
                        class_name BodyInsnTypeMetaHeadSubscriptMemberDrift
                        extends RefCounted
                        
                        class Worker:
                            static var values: Array[int] = [1, 2]
                        
                        func write_via_type_meta(v: int) -> void:
                            Worker.values[1] = v
                        """,
                Map.of(
                        "BodyInsnTypeMetaHeadSubscriptMemberDrift",
                        "RuntimeBodyInsnTypeMetaHeadSubscriptMemberDrift"
                ),
                true
        );
        var writeContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnTypeMetaHeadSubscriptMemberDrift",
                "write_via_type_meta"
        );
        var assignmentItem = requireSingleSequenceItem(
                writeContext.requireFrontendCfgGraph(),
                AssignmentItem.class
        );
        var propertyCommitAnchor = assignmentItem.writableRoutePayload().reverseCommitSteps().stream()
                .filter(step -> step.kind() == FrontendWritableRoutePayload.StepKind.PROPERTY)
                .findFirst()
                .orElseThrow()
                .anchor();
        assertInstanceOf(AttributeSubscriptStep.class, propertyCommitAnchor);
        var original = prepared.context().requireAnalysisData().resolvedMembers().get(propertyCommitAnchor);
        assertNotNull(original);
        assertNotNull(original.resultType());
        prepared.context().requireAnalysisData().resolvedMembers().put(
                propertyCommitAnchor,
                FrontendResolvedMember.resolved(
                        original.memberName(),
                        original.bindingKind(),
                        original.receiverKind(),
                        original.ownerKind(),
                        original.receiverType(),
                        original.resultType(),
                        null
                )
        );

        var exception = assertThrows(
                IllegalStateException.class,
                () -> new FrontendLoweringBodyInsnPass().run(prepared.context())
        );

        assertTrue(
                exception.getMessage().contains(
                        "STATIC_CONTEXT root requires an explicit container value id for non-property writable routes"
                ),
                exception.getMessage()
        );
    }

    /// Deep chain `obj.workers[0].level = 1` with static `workers`: the element read must come
    /// from `LoadStaticInsn` (never the Variant named route) and the element mutation is a plain
    /// instance property store. Because a reference element is mutated in place, the terminal
    /// static container writeback is compile-time skipped — identical to the instance route
    /// skipping `StorePropertyInsn` for reference carriers.
    @Test
    void runSkipsStaticContainerWritebackForReferenceElementMutations() throws Exception {
        var diagnostics = new DiagnosticManager();
        var unit = new GdScriptParserService().parseUnit(
                Path.of("tmp", "body_insn_static_container_reverse_commit.gd"),
                """
                        class_name BodyInsnStaticContainerReverseCommit
                        extends RefCounted
                        
                        class Worker:
                            extends RefCounted
                            var level: int = 0
                        
                        static var workers: Array[Worker] = []
                        
                        func promote(obj: BodyInsnStaticContainerReverseCommit) -> void:
                            obj.workers[0].level = 1
                        """,
                diagnostics
        );
        assertTrue(diagnostics.isEmpty(), () -> "Unexpected parse diagnostics: " + diagnostics.snapshot());
        var classRegistry = new ClassRegistry(ExtensionApiLoader.loadDefault());
        var module = new FrontendModule("test_module", List.of(unit));
        var analysisData = new FrontendSemanticAnalyzer().analyze(module, classRegistry, diagnostics);

        var context = new FrontendLoweringContext(module, classRegistry, diagnostics);
        context.publishAnalysisData(analysisData);
        new FrontendLoweringClassSkeletonPass().run(context);
        new FrontendLoweringFunctionPreparationPass().run(context);
        new FrontendLoweringBuildCfgPass().run(context);
        var promoteContext = requireContext(
                context.requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "BodyInsnStaticContainerReverseCommit",
                "promote"
        );

        new FrontendLoweringBodyInsnPass().run(context);

        var instructions = allInstructions(promoteContext.targetFunction());
        assertAll(
                () -> assertFalse(diagnostics.hasErrors()),
                () -> assertEquals(1, instructions.stream()
                                .filter(LoadStaticInsn.class::isInstance)
                                .map(typedInstruction -> (LoadStaticInsn<Lir>) typedInstruction)
                                .filter(instruction -> instruction.staticName().equals("workers"))
                                .count(),
                        "the element read must come from shared static storage"),
                () -> assertEquals(1, instructions.stream()
                        .filter(StorePropertyInsn.class::isInstance)
                        .map(typedInstruction -> (StorePropertyInsn<Lir>) typedInstruction)
                        .filter(instruction -> instruction.propertyName().equals("level"))
                        .count()),
                () -> assertEquals(0, instructions.stream()
                                .filter(StoreStaticInsn.class::isInstance)
                                .count(),
                        "reference element mutation needs no container writeback"),
                () -> assertEquals(0, instructions.stream()
                        .filter(VariantSetIndexedInsn.class::isInstance)
                        .count()),
                () -> assertTrue(instructions.stream()
                        .noneMatch(instruction -> instruction instanceof VariantGetNamedInsn<Lir>
                                || instruction instanceof VariantSetNamedInsn<Lir>))
        );
    }

    /// Nested receiver `holder.child.vectors[0].x = 1.0` with static `vectors`: route promotion
    /// keeps an instance `child` commit step outside the static container boundary. The session
    /// truncates those outer steps (no instance owner was mutated; receiver/key expressions were
    /// still evaluated for side effects), so the static commit stays terminal instead of failing
    /// fast. Only the Vector2 element is stored back.
    @Test
    void runTruncatesOuterInstanceStepsAtStaticContainerBoundary() throws Exception {
        var diagnostics = new DiagnosticManager();
        var unit = new GdScriptParserService().parseUnit(
                Path.of("tmp", "body_insn_nested_static_container.gd"),
                """
                        class_name BodyInsnNestedStaticContainer
                        extends RefCounted
                        
                        static var vectors: Array[Vector2] = [Vector2.ZERO]
                        var child: BodyInsnNestedStaticContainer
                        
                        func nested_write(holder: BodyInsnNestedStaticContainer) -> void:
                            holder.child.vectors[0].x = 1.0
                        """,
                diagnostics
        );
        assertTrue(diagnostics.isEmpty(), () -> "Unexpected parse diagnostics: " + diagnostics.snapshot());
        var classRegistry = new ClassRegistry(ExtensionApiLoader.loadDefault());
        var module = new FrontendModule("test_module", List.of(unit));
        var analysisData = new FrontendSemanticAnalyzer().analyze(module, classRegistry, diagnostics);

        var context = new FrontendLoweringContext(module, classRegistry, diagnostics);
        context.publishAnalysisData(analysisData);
        new FrontendLoweringClassSkeletonPass().run(context);
        new FrontendLoweringFunctionPreparationPass().run(context);
        new FrontendLoweringBuildCfgPass().run(context);
        var writeContext = requireContext(
                context.requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "BodyInsnNestedStaticContainer",
                "nested_write"
        );

        new FrontendLoweringBodyInsnPass().run(context);

        var instructions = allInstructions(writeContext.targetFunction());
        var nestedDump = instructions.stream().map(Object::toString).collect(Collectors.joining("\n"));
        assertAll(
                () -> assertFalse(diagnostics.hasErrors()),
                () -> assertEquals(1, instructions.stream()
                        .filter(LoadStaticInsn.class::isInstance)
                        .map(typedInstruction -> (LoadStaticInsn<Lir>) typedInstruction)
                        .filter(instruction -> instruction.staticName().equals("vectors"))
                        .count(), nestedDump),
                () -> assertTrue(instructions.stream()
                                .filter(LoadStaticInsn.class::isInstance)
                                .map(typedInstruction -> (LoadStaticInsn<Lir>) typedInstruction)
                                .filter(instruction -> instruction.staticName().equals("vectors"))
                                .allMatch(instruction -> writeContext.targetFunction()
                                        .getVariableById(requireResultId(instruction))
                                        .type() instanceof GdArrayType),
                        nestedDump),
                () -> assertEquals(1, instructions.stream()
                        .filter(VariantSetIndexedInsn.class::isInstance)
                        .count(), nestedDump),
                () -> assertEquals(0, instructions.stream()
                        .filter(StoreStaticInsn.class::isInstance)
                        .map(typedInstruction -> (StoreStaticInsn<Lir>) typedInstruction)
                        .filter(instruction -> instruction.staticName().equals("vectors"))
                        .count(), nestedDump),
                () -> assertTrue(instructions.stream()
                                .filter(StorePropertyInsn.class::isInstance)
                                .map(typedInstruction -> (StorePropertyInsn<Lir>) typedInstruction)
                                .noneMatch(instruction -> instruction.propertyName().equals("child")),
                        "the outer instance `child` writeback must be truncated at the static boundary"),
                () -> assertTrue(instructions.stream()
                                .anyMatch(LoadPropertyInsn.class::isInstance),
                        "the receiver chain `holder.child` is still evaluated for side effects and ordering")
        );
    }

    /// Double static boundary: `holder.vectors[0].x = 1.0` with both `holder` and `vectors`
    /// static. Route promotion carries an outer static property commit (`holder`) plus the inner
    /// static container commit (`vectors`); only the innermost boundary is the real storage
    /// terminal, so the outer commit must be dropped (the stored `holder` reference never changes
    /// when a container element is mutated) instead of crashing the terminal guard.
    @Test
    void runKeepsOnlyInnermostStaticBoundaryInReverseCommit() throws Exception {
        var diagnostics = new DiagnosticManager();
        var unit = new GdScriptParserService().parseUnit(
                Path.of("tmp", "body_insn_double_static_boundary.gd"),
                """
                        class_name BodyInsnDoubleStaticBoundary
                        extends RefCounted
                        
                        static var holder: BodyInsnDoubleStaticBoundary
                        static var vectors: Array[Vector2] = [Vector2.ZERO]
                        
                        func nested_static_write() -> void:
                            holder.vectors[0].x = 1.0
                        """,
                diagnostics
        );
        assertTrue(diagnostics.isEmpty(), () -> "Unexpected parse diagnostics: " + diagnostics.snapshot());
        var classRegistry = new ClassRegistry(ExtensionApiLoader.loadDefault());
        var module = new FrontendModule("test_module", List.of(unit));
        var analysisData = new FrontendSemanticAnalyzer().analyze(module, classRegistry, diagnostics);

        var context = new FrontendLoweringContext(module, classRegistry, diagnostics);
        context.publishAnalysisData(analysisData);
        new FrontendLoweringClassSkeletonPass().run(context);
        new FrontendLoweringFunctionPreparationPass().run(context);
        new FrontendLoweringBuildCfgPass().run(context);
        var writeContext = requireContext(
                context.requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "BodyInsnDoubleStaticBoundary",
                "nested_static_write"
        );

        new FrontendLoweringBodyInsnPass().run(context);

        var instructions = allInstructions(writeContext.targetFunction());
        var dump = instructions.stream().map(Object::toString).collect(Collectors.joining("\n"));
        assertAll(
                () -> assertFalse(diagnostics.hasErrors()),
                () -> assertEquals(0, instructions.stream()
                        .filter(StoreStaticInsn.class::isInstance)
                        .map(typedInstruction -> (StoreStaticInsn<Lir>) typedInstruction)
                        .filter(instruction -> instruction.staticName().equals("vectors"))
                        .count(), dump),
                () -> assertEquals(0, instructions.stream()
                                .filter(StoreStaticInsn.class::isInstance)
                                .map(typedInstruction -> (StoreStaticInsn<Lir>) typedInstruction)
                                .filter(instruction -> instruction.staticName().equals("holder"))
                                .count(),
                        "the outer static property commit must be dropped; its stored reference is unchanged"),
                () -> assertTrue(instructions.stream()
                                .filter(LoadStaticInsn.class::isInstance)
                                .map(typedInstruction -> (LoadStaticInsn<Lir>) typedInstruction)
                                .anyMatch(instruction -> instruction.staticName().equals("holder")),
                        "the outer static receiver is still evaluated for side effects and ordering"),
                () -> assertEquals(1, instructions.stream()
                        .filter(VariantSetIndexedInsn.class::isInstance)
                        .count(), dump),
                () -> assertTrue(instructions.stream()
                                .filter(StorePropertyInsn.class::isInstance)
                                .map(typedInstruction -> (StorePropertyInsn<Lir>) typedInstruction)
                                .allMatch(instruction -> instruction.propertyName().equals("x")),
                        "the only instance property write is the Vector2 element field mutation")
        );
    }

    @Test
    void runLowersCompoundAssignmentOnIndexedSubscriptThroughSingleReadModifyWriteRoute() throws Exception {
        var prepared = prepareContext(
                "body_insn_compound_subscript.gd",
                """
                        class_name BodyInsnCompoundSubscript
                        extends RefCounted
                        
                        func ping(values: PackedInt32Array, slot: int) -> int:
                            values[slot] <<= 1
                            return values[slot]
                        """,
                Map.of("BodyInsnCompoundSubscript", "RuntimeBodyInsnCompoundSubscript"),
                true
        );
        var pingContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnCompoundSubscript",
                "ping"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var instructions = allInstructions(pingContext.targetFunction());
        var compoundInsn = requireOnlyInstruction(pingContext.targetFunction(), BinaryOpInsn.class, typedInstruction -> (BinaryOpInsn<Lir>) typedInstruction);
        var indexedStores = instructions.stream()
                .filter(VariantSetIndexedInsn.class::isInstance)
                .map(typedInstruction -> (VariantSetIndexedInsn<Lir>) typedInstruction)
                .toList();

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertEquals(GodotOperator.SHIFT_LEFT, compoundInsn.op()),
                () -> assertEquals(1, indexedStores.size()),
                () -> assertEquals(LirInstructionOps.resultId(compoundInsn), LirSlot.useId(indexedStores.getFirst().value())),
                () -> assertEquals(2, countInstructions(instructions, VariantGetIndexedInsn.class))
        );
    }

    @Test
    void runKeepsTypedObjectNilEqualityOnBinaryOpRoute() throws Exception {
        var prepared = prepareContext(
                "body_insn_typed_object_nil_equality.gd",
                """
                        class_name BodyInsnTypedObjectNilEquality
                        extends RefCounted
                        
                        class Point extends RefCounted:
                            var next: Point = null
                        
                        func has_next(point: Point) -> bool:
                            var current: Point = point
                            return current != null
                        """,
                Map.of("BodyInsnTypedObjectNilEquality", "RuntimeBodyInsnTypedObjectNilEquality"),
                true
        );
        var hasNextContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnTypedObjectNilEquality",
                "has_next"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var instructions = allInstructions(hasNextContext.targetFunction());
        var comparisonInsn = requireOnlyInstruction(hasNextContext.targetFunction(), BinaryOpInsn.class, typedInstruction -> (BinaryOpInsn<Lir>) typedInstruction);
        var nilIds = literalNilResultIds(instructions);

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors(), () -> "Unexpected diagnostics: "
                        + prepared.diagnostics().snapshot().asList()),
                () -> assertEquals(GodotOperator.NOT_EQUAL, comparisonInsn.op()),
                () -> assertTrue(LirSlot.useId(comparisonInsn.left()).startsWith("cfg_tmp_"), LirSlot.useId(comparisonInsn.left())),
                () -> assertEquals(nilIds.getFirst(), LirSlot.useId(comparisonInsn.right())),
                () -> assertEquals(1, nilIds.size()),
                () -> assertEquals(0, countInstructions(instructions, PackVariantInsn.class)),
                () -> assertEquals(0, countInstructions(instructions, UnpackVariantInsn.class))
        );
    }

    @Test
    void runKeepsTypedObjectIdentityEqualityOnBinaryOpRoute() throws Exception {
        var prepared = prepareContext(
                "body_insn_typed_object_identity_equality.gd",
                """
                        class_name BodyInsnTypedObjectIdentityEquality
                        extends Node
                        
                        func same_node(left: Node, right: Node) -> bool:
                            return left == right
                        """,
                Map.of("BodyInsnTypedObjectIdentityEquality", "RuntimeBodyInsnTypedObjectIdentityEquality"),
                true
        );
        var sameNodeContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnTypedObjectIdentityEquality",
                "same_node"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var instructions = allInstructions(sameNodeContext.targetFunction());
        var comparisonInsn = requireOnlyInstruction(sameNodeContext.targetFunction(), BinaryOpInsn.class, typedInstruction -> (BinaryOpInsn<Lir>) typedInstruction);
        var function = sameNodeContext.targetFunction();

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors(), () -> "Unexpected diagnostics: "
                        + prepared.diagnostics().snapshot().asList()),
                () -> assertEquals(GodotOperator.EQUAL, comparisonInsn.op()),
                () -> assertEquals(GdBoolType.BOOL, requireVariableType(function, LirInstructionOps.resultId(comparisonInsn))),
                () -> assertInstanceOf(GdObjectType.class, requireVariableType(function, LirSlot.useId(comparisonInsn.left()))),
                () -> assertInstanceOf(GdObjectType.class, requireVariableType(function, LirSlot.useId(comparisonInsn.right()))),
                () -> assertEquals(0, countInstructions(instructions, PackVariantInsn.class)),
                () -> assertEquals(0, countInstructions(instructions, UnpackVariantInsn.class))
        );
    }

    @Test
    void runKeepsVariantUnpackAtFinalCompoundAssignmentStoreBoundary() throws Exception {
        var prepared = prepareContext(
                "body_insn_compound_boundary.gd",
                """
                        class_name BodyInsnCompoundBoundary
                        extends RefCounted
                        
                        func ping(seed: Variant) -> int:
                            var count: int = 1
                            count += seed
                            return count
                        """,
                Map.of("BodyInsnCompoundBoundary", "RuntimeBodyInsnCompoundBoundary"),
                true
        );
        var pingContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnCompoundBoundary",
                "ping"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var instructions = allInstructions(pingContext.targetFunction());
        var compoundInsn = requireOnlyInstruction(pingContext.targetFunction(), BinaryOpInsn.class, typedInstruction -> (BinaryOpInsn<Lir>) typedInstruction);
        var unpackInsn = requireOnlyInstruction(pingContext.targetFunction(), UnpackVariantInsn.class, typedInstruction -> (UnpackVariantInsn<Lir>) typedInstruction);
        var assignSources = assignSourcesByTarget(instructions);

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertEquals(GodotOperator.ADD, compoundInsn.op()),
                () -> assertEquals(LirInstructionOps.resultId(compoundInsn), LirSlot.useId(unpackInsn.variant())),
                () -> assertEquals(LirInstructionOps.resultId(unpackInsn), assignSources.get("count")),
                () -> assertEquals(0, countInstructions(instructions, PackVariantInsn.class))
        );
    }

    @Test
    void runFailsFastWithCompoundSpecificMessageWhenPublishedOperatorLexemeIsInvalid() throws Exception {
        var prepared = prepareContext(
                "body_insn_compound_invalid_operator.gd",
                """
                        class_name BodyInsnCompoundInvalidOperator
                        extends RefCounted
                        
                        func ping(seed: int) -> int:
                            var count := seed
                            count += 1
                            return count
                        """,
                Map.of("BodyInsnCompoundInvalidOperator", "RuntimeBodyInsnCompoundInvalidOperator"),
                true
        );
        var originalContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnCompoundInvalidOperator",
                "ping"
        );
        var originalGraph = originalContext.requireFrontendCfgGraph();
        var originalCompoundItem = requireSingleValueProducerItem(originalGraph, CompoundAssignmentBinaryOpItem.class);
        var currentProducer = requireValueProducerByResultId(originalGraph, originalCompoundItem.currentTargetValueId());
        var rhsProducer = requireValueProducerByResultId(originalGraph, originalCompoundItem.rhsValueId());
        var originalAssignmentItem = requireSingleSequenceItem(originalGraph, AssignmentItem.class);
        var mutatedGraph = new FrontendCfgGraph(
                "seq_0",
                Map.of(
                        "seq_0",
                        new FrontendCfgGraph.SequenceNode(
                                "seq_0",
                                List.of(
                                        currentProducer,
                                        rhsProducer,
                                        new CompoundAssignmentBinaryOpItem(
                                                originalCompoundItem.assignment(),
                                                "??",
                                                originalCompoundItem.currentTargetValueId(),
                                                originalCompoundItem.rhsValueId(),
                                                originalCompoundItem.resultValueId()
                                        ),
                                        originalAssignmentItem
                                ),
                                "stop_1"
                        ),
                        "stop_1",
                        new FrontendCfgGraph.StopNode("stop_1", FrontendCfgGraph.StopKind.RETURN, null)
                )
        );
        var mutatedContext = new FunctionLoweringContext(
                originalContext.kind(),
                originalContext.sourcePath(),
                originalContext.sourceClassRelation(),
                originalContext.owningClass(),
                originalContext.targetFunction(),
                originalContext.sourceOwner(),
                originalContext.loweringRoot(),
                originalContext.analysisData()
        );
        mutatedContext.publishFrontendCfgGraph(mutatedGraph);

        var exception = assertThrows(
                IllegalStateException.class,
                () -> new FrontendBodyLoweringSession(
                        mutatedContext,
                        new ClassRegistry(ExtensionApiLoader.loadDefault())
                ).run()
        );

        assertTrue(exception.getMessage().contains("Compound assignment body-lowering contract"), exception.getMessage());
        assertTrue(exception.getMessage().contains("unsupported binary operator"), exception.getMessage());
    }

    @Test
    void runFailsFastWhenNonVoidExactCallLosesPublishedResultSlot() throws Exception {
        var prepared = prepareContext(
                "body_insn_missing_exact_call_result.gd",
                """
                        class_name BodyInsnMissingExactCallResult
                        extends RefCounted
                        
                        func helper(seed: int) -> int:
                            return seed + 1
                        
                        func ping(seed: int) -> void:
                            helper(seed)
                        """,
                Map.of(
                        "BodyInsnMissingExactCallResult",
                        "RuntimeBodyInsnMissingExactCallResult"
                ),
                true
        );
        var originalContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnMissingExactCallResult",
                "ping"
        );
        var originalGraph = originalContext.requireFrontendCfgGraph();
        var originalCallItem = requireSingleValueProducerItem(originalGraph, CallItem.class);
        var argumentProducer = requireValueProducerByResultId(
                originalGraph,
                originalCallItem.argumentValueIds().getFirst()
        );
        var mutatedGraph = new FrontendCfgGraph(
                "seq_0",
                Map.of(
                        "seq_0",
                        new FrontendCfgGraph.SequenceNode(
                                "seq_0",
                                List.of(
                                        argumentProducer,
                                        new CallItem(
                                                originalCallItem.anchor(),
                                                originalCallItem.callableName(),
                                                originalCallItem.receiverValueIdOrNull(),
                                                originalCallItem.argumentValueIds(),
                                                null,
                                                originalCallItem.writableRoutePayloadOrNull()
                                        )
                                ),
                                "stop_1"
                        ),
                        "stop_1",
                        new FrontendCfgGraph.StopNode("stop_1", FrontendCfgGraph.StopKind.RETURN, null)
                )
        );
        var mutatedContext = new FunctionLoweringContext(
                originalContext.kind(),
                originalContext.sourcePath(),
                originalContext.sourceClassRelation(),
                originalContext.owningClass(),
                originalContext.targetFunction(),
                originalContext.sourceOwner(),
                originalContext.loweringRoot(),
                originalContext.analysisData()
        );
        mutatedContext.publishFrontendCfgGraph(mutatedGraph);

        var exception = assertThrows(
                IllegalStateException.class,
                () -> new FrontendBodyLoweringSession(
                        mutatedContext,
                        new ClassRegistry(ExtensionApiLoader.loadDefault())
                ).run()
        );

        assertAll(
                () -> assertTrue(exception.getMessage().contains("non-void exact call 'helper'"), exception.getMessage()),
                () -> assertTrue(exception.getMessage().contains("must publish resultValueIdOrNull"), exception.getMessage())
        );
    }

    @Test
    void runFailsFastWhenIdentifierValueBindingPretendsToBeSelf() throws Exception {
        var prepared = prepareContext(
                "body_insn_identifier_self_binding_value.gd",
                """
                        class_name BodyInsnIdentifierSelfBindingValue
                        extends RefCounted
                        
                        func ping(value: int) -> int:
                            return value
                        """,
                Map.of(
                        "BodyInsnIdentifierSelfBindingValue",
                        "RuntimeBodyInsnIdentifierSelfBindingValue"
                ),
                true
        );
        var pingContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnIdentifierSelfBindingValue",
                "ping"
        );
        var rootBlock = assertInstanceOf(Block.class, pingContext.loweringRoot());
        var returnStatement = assertInstanceOf(ReturnStatement.class, rootBlock.statements().getFirst());
        var value = assertInstanceOf(IdentifierExpression.class, returnStatement.value());
        rewriteBindingKindToSelf(pingContext.analysisData().symbolBindings(), value);

        var exception = assertThrows(
                IllegalStateException.class,
                () -> new FrontendLoweringBodyInsnPass().run(prepared.context())
        );

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertTrue(exception.getMessage().contains("Identifier value lowering"), exception.getMessage()),
                () -> assertTrue(exception.getMessage().contains("explicit SelfExpression"), exception.getMessage()),
                () -> assertTrue(exception.getMessage().contains("binding kind SELF"), exception.getMessage())
        );
    }

    @Test
    void runFailsFastWhenPublishedSingletonBindingLosesRegistryMetadata() throws Exception {
        var prepared = prepareContext(
                "body_insn_singleton_missing_registry_metadata.gd",
                """
                        class_name BodyInsnSingletonMissingRegistryMetadata
                        extends RefCounted
                        
                        func ping(value: int) -> int:
                            return value
                        """,
                Map.of(
                        "BodyInsnSingletonMissingRegistryMetadata",
                        "RuntimeBodyInsnSingletonMissingRegistryMetadata"
                ),
                true
        );
        var pingContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnSingletonMissingRegistryMetadata",
                "ping"
        );
        var rootBlock = assertInstanceOf(Block.class, pingContext.loweringRoot());
        var returnStatement = assertInstanceOf(ReturnStatement.class, rootBlock.statements().getFirst());
        var value = assertInstanceOf(IdentifierExpression.class, returnStatement.value());
        var originalBinding = pingContext.analysisData().symbolBindings().get(value);
        assertNotNull(originalBinding);
        // Simulate a broken upstream publication so this test stays focused on the body-lowering guard.
        pingContext.analysisData().symbolBindings().put(
                value,
                new FrontendBinding(
                        "MissingRegistrySingleton",
                        FrontendBindingKind.SINGLETON,
                        originalBinding.declarationSite()
                )
        );

        var exception = assertThrows(
                IllegalStateException.class,
                () -> new FrontendLoweringBodyInsnPass().run(prepared.context())
        );

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertTrue(
                        exception.getMessage().contains(
                                "Published singleton binding 'MissingRegistrySingleton'"
                        ),
                        exception.getMessage()
                ),
                () -> assertTrue(
                        exception.getMessage().contains("missing registry-validated object metadata"),
                        exception.getMessage()
                )
        );
    }

    @Test
    void runFailsFastWhenDirectSlotReceiverIdentifierPretendsToBeSelf() throws Exception {
        var prepared = prepareContext(
                "body_insn_identifier_self_binding_receiver.gd",
                """
                        class_name BodyInsnIdentifierSelfBindingReceiver
                        extends RefCounted
                        
                        func ping(values: PackedInt32Array, seed: int) -> void:
                            values.push_back(seed)
                        """,
                Map.of(
                        "BodyInsnIdentifierSelfBindingReceiver",
                        "RuntimeBodyInsnIdentifierSelfBindingReceiver"
                ),
                true
        );
        var pingContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnIdentifierSelfBindingReceiver",
                "ping"
        );
        var rootBlock = assertInstanceOf(Block.class, pingContext.loweringRoot());
        var statement = assertInstanceOf(ExpressionStatement.class, rootBlock.statements().getFirst());
        var expression = assertInstanceOf(AttributeExpression.class, statement.expression());
        var receiver = assertInstanceOf(IdentifierExpression.class, expression.base());
        rewriteBindingKindToSelf(pingContext.analysisData().symbolBindings(), receiver);

        var exception = assertThrows(
                IllegalStateException.class,
                () -> new FrontendLoweringBodyInsnPass().run(prepared.context())
        );

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertTrue(exception.getMessage().contains("DIRECT_SLOT writable root"), exception.getMessage()),
                () -> assertTrue(exception.getMessage().contains("explicit SelfExpression"), exception.getMessage()),
                () -> assertTrue(exception.getMessage().contains("binding kind SELF"), exception.getMessage())
        );
    }

    @Test
    void runSkipsOuterPropertyWritebackForSharedPropertyBackedAssignmentRoute() throws Exception {
        var prepared = prepareContext(
                "body_insn_shared_property_assignment.gd",
                """
                        class_name BodyInsnSharedPropertyAssignment
                        extends RefCounted
                        
                        var payloads: Dictionary[int, int]
                        
                        func ping(seed: int) -> int:
                            payloads[seed] = seed + 1
                            return payloads[seed]
                        """,
                Map.of("BodyInsnSharedPropertyAssignment", "RuntimeBodyInsnSharedPropertyAssignment"),
                true
        );
        var pingContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnSharedPropertyAssignment",
                "ping"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var instructions = allInstructions(pingContext.targetFunction());
        var indexedStores = instructions.stream()
                .filter(VariantSetIndexedInsn.class::isInstance)
                .map(typedInstruction -> (VariantSetIndexedInsn<Lir>) typedInstruction)
                .toList();

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertEquals(1, indexedStores.size()),
                () -> assertEquals(0, storeValueIdsForProperty(instructions, "payloads").size()),
                () -> assertEquals(0, countInstructions(instructions, PackVariantInsn.class)),
                () -> assertEquals(0, countInstructions(instructions, UnpackVariantInsn.class))
        );
    }

    @Test
    void runSkipsOuterPropertyWritebackForSharedPropertyBackedCompoundAssignmentRoute() throws Exception {
        var prepared = prepareContext(
                "body_insn_shared_property_compound.gd",
                """
                        class_name BodyInsnSharedPropertyCompound
                        extends RefCounted
                        
                        var payloads: Dictionary[int, int]
                        
                        func delta(seed: int) -> int:
                            return seed + 1
                        
                        func ping(seed: int) -> int:
                            payloads[seed] += delta(seed)
                            return payloads[seed]
                        """,
                Map.of("BodyInsnSharedPropertyCompound", "RuntimeBodyInsnSharedPropertyCompound"),
                true
        );
        var pingContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnSharedPropertyCompound",
                "ping"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var instructions = allInstructions(pingContext.targetFunction());
        var compoundInsn = requireOnlyInstruction(pingContext.targetFunction(), BinaryOpInsn.class, typedInstruction -> (BinaryOpInsn<Lir>) typedInstruction);
        var indexedStores = instructions.stream()
                .filter(VariantSetIndexedInsn.class::isInstance)
                .map(typedInstruction -> (VariantSetIndexedInsn<Lir>) typedInstruction)
                .toList();

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertEquals(GodotOperator.ADD, compoundInsn.op()),
                () -> assertEquals(1, indexedStores.size()),
                () -> assertEquals(LirInstructionOps.resultId(compoundInsn), LirSlot.useId(indexedStores.getFirst().value())),
                () -> assertEquals(0, storeValueIdsForProperty(instructions, "payloads").size()),
                () -> assertEquals(2, countInstructions(instructions, VariantGetIndexedInsn.class)),
                () -> assertEquals(0, countInstructions(instructions, PackVariantInsn.class)),
                () -> assertEquals(0, countInstructions(instructions, UnpackVariantInsn.class))
        );
    }

    @Test
    void runMaterializesStraightLineExecutableBodyIntoRealBlocksAndInstructions() throws Exception {
        var prepared = prepareContext(
                "body_insn_linear.gd",
                """
                        class_name BodyInsnLinear
                        extends RefCounted
                        
                        var payloads: Dictionary[int, BodyInsnLinear]
                        var value: int
                        
                        func helper(seed: int) -> int:
                            return seed + 1
                        
                        func build(seed: int) -> BodyInsnLinear:
                            return self
                        
                        func ping(seed: int) -> int:
                            var next := helper(seed)
                            value = next
                            return build(seed).value + payloads[seed].value + next
                        """,
                Map.of("BodyInsnLinear", "RuntimeBodyInsnLinear"),
                true
        );
        var pingContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnLinear",
                "ping"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var function = pingContext.targetFunction();
        var entryBlock = requireBlock(function, function.getEntryBlockId());
        var stopBlock = requireBlock(function, "stop_1");
        var nonTerminatorInstructions = entryBlock.getNonTerminatorInstructions();

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertEquals("seq_0", function.getEntryBlockId()),
                () -> assertEquals(2, function.getBasicBlockCount()),
                () -> assertTrue(function.hasVariable("next")),
                () -> assertTrue(function.getVariables().keySet().stream().anyMatch(id -> id.startsWith("cfg_tmp_"))),
                () -> assertTrue(nonTerminatorInstructions.stream().anyMatch(CallMethodInsn.class::isInstance)),
                () -> assertTrue(nonTerminatorInstructions.stream().anyMatch(StorePropertyInsn.class::isInstance)),
                () -> assertTrue(nonTerminatorInstructions.stream().anyMatch(insn ->
                        insn instanceof VariantGetInsn<Lir>
                                || insn instanceof VariantGetIndexedInsn<Lir>
                                || insn instanceof VariantGetKeyedInsn<Lir>
                                || insn instanceof VariantGetNamedInsn<Lir>
                )),
                () -> assertTrue(nonTerminatorInstructions.stream().anyMatch(LoadPropertyInsn.class::isInstance)),
                () -> assertTrue(nonTerminatorInstructions.stream().anyMatch(insn ->
                        insn instanceof BinaryOpInsn(_, var op, _, _) && op == GodotOperator.ADD
                )),
                () -> assertLirType(GotoInsn.class, entryBlock.getTerminator(), typedInstruction -> (GotoInsn<Lir>) typedInstruction),
                () -> assertLirType(ReturnInsn.class, stopBlock.getTerminator(), typedInstruction -> (ReturnInsn<Lir>) typedInstruction)
        );
    }

    @Test
    void runMaterializesAttributeSubscriptChainsFromPublishedStepExpressionTypes() throws Exception {
        var prepared = prepareContext(
                "body_insn_attribute_subscript.gd",
                """
                        class_name BodyInsnAttributeSubscript
                        extends RefCounted
                        
                        var payloads: Dictionary[int, BodyInsnAttributeSubscript]
                        var value: int
                        
                        func build(seed: int) -> BodyInsnAttributeSubscript:
                            return self
                        
                        func ping(seed: int) -> int:
                            return build(seed).payloads[seed].value
                        """,
                Map.of("BodyInsnAttributeSubscript", "RuntimeBodyInsnAttributeSubscript"),
                true
        );
        var pingContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnAttributeSubscript",
                "ping"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var function = pingContext.targetFunction();
        var entryBlock = requireBlock(function, function.getEntryBlockId());
        var stopBlock = requireBlock(function, "stop_1");
        var nonTerminatorInstructions = entryBlock.getNonTerminatorInstructions();

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertEquals("seq_0", function.getEntryBlockId()),
                () -> assertTrue(nonTerminatorInstructions.stream().anyMatch(CallMethodInsn.class::isInstance)),
                () -> assertTrue(nonTerminatorInstructions.stream().anyMatch(VariantGetIndexedInsn.class::isInstance)),
                () -> assertFalse(nonTerminatorInstructions.stream().anyMatch(VariantGetInsn.class::isInstance)),
                () -> assertTrue(nonTerminatorInstructions.stream().anyMatch(LoadPropertyInsn.class::isInstance)),
                () -> assertLirType(GotoInsn.class, entryBlock.getTerminator(), typedInstruction -> (GotoInsn<Lir>) typedInstruction),
                () -> assertLirType(ReturnInsn.class, stopBlock.getTerminator(), typedInstruction -> (ReturnInsn<Lir>) typedInstruction)
        );
    }

    @Test
    void runReportsPublishedAttributeSubscriptFailureWhenCompileGateIsBypassed() throws Exception {
        var prepared = prepareContext(
                "body_insn_attribute_subscript_failure.gd",
                """
                        class_name BodyInsnAttributeSubscriptFailure
                        extends RefCounted
                        
                        var payloads: Dictionary[int, BodyInsnAttributeSubscriptFailure]
                        var value: int
                        
                        func build(seed: int) -> BodyInsnAttributeSubscriptFailure:
                            return self
                        
                        func ping(seed: int) -> int:
                            return build(seed).payloads[seed].value
                        """,
                Map.of("BodyInsnAttributeSubscriptFailure", "RuntimeBodyInsnAttributeSubscriptFailure"),
                true
        );
        var pingContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnAttributeSubscriptFailure",
                "ping"
        );
        var subscriptStep = requireSingleAttributeSubscriptStep(pingContext.requireFrontendCfgGraph());
        prepared.context().requireAnalysisData().expressionTypes().put(
                subscriptStep,
                FrontendExpressionType.failed("synthetic failed attribute subscript step")
        );

        var exception = assertThrows(
                IllegalStateException.class,
                () -> new FrontendLoweringBodyInsnPass().run(prepared.context())
        );

        assertAll(
                () -> assertTrue(
                        exception.getMessage().contains("AttributeSubscriptStep 'payloads[...]'"),
                        exception.getMessage()
                ),
                () -> assertTrue(exception.getMessage().contains("FAILED"), exception.getMessage()),
                () -> assertTrue(
                        exception.getMessage().contains("synthetic failed attribute subscript step"),
                        exception.getMessage()
                ),
                () -> assertTrue(
                        exception.getMessage().contains("FrontendCompileCheckAnalyzer should have blocked this"),
                        exception.getMessage()
                )
        );
    }

    @Test
    void runMaterializesValueContextShortCircuitAsBranchConstantWritesAndMergeSlotWrites() throws Exception {
        var prepared = prepareContext(
                "body_insn_short_circuit.gd",
                """
                        class_name BodyInsnShortCircuit
                        extends RefCounted
                        
                        func helper(seed: int) -> bool:
                            return seed > 0
                        
                        func consume(value: bool) -> bool:
                            return value
                        
                        func ping(flag: bool, seed: int) -> bool:
                            return consume(flag and helper(seed))
                        """,
                Map.of("BodyInsnShortCircuit", "RuntimeBodyInsnShortCircuit"),
                true
        );
        var pingContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnShortCircuit",
                "ping"
        );
        var mergeValueId = requireSingleMergeValueId(pingContext.requireFrontendCfgGraph());

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var function = pingContext.targetFunction();
        var allInstructions = allInstructions(function);
        var mergeSlotId = "cfg_merge_" + mergeValueId;

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertTrue(allInstructions.stream().anyMatch(GoIfInsn.class::isInstance)),
                () -> assertFalse(allInstructions.stream().anyMatch(insn ->
                        insn instanceof BinaryOpInsn(_, var op, _, _)
                                && (op == GodotOperator.AND || op == GodotOperator.OR)
                )),
                () -> assertTrue(allInstructions.stream().anyMatch(insn -> insn instanceof LiteralBoolInsn<Lir>)),
                () -> assertTrue(allInstructions.stream().anyMatch(insn ->
                        insn instanceof AssignInsn(var result, _)
                                && LirSlot.defId(result).equals(mergeSlotId)
                )),
                () -> assertTrue(function.hasVariable(mergeSlotId))
        );
    }

    @Test
    void runNormalizesVariantAndStableNonBoolConditionsAtBranchProcessors() throws Exception {
        var prepared = prepareContext(
                "body_insn_condition_normalization.gd",
                """
                        class_name BodyInsnConditionNormalization
                        extends RefCounted
                        
                        func branch_on_variant(box: Variant) -> int:
                            if box:
                                return 1
                            return 2
                        
                        func branch_on_int(count: int) -> int:
                            if count:
                                return 1
                            return 2
                        """,
                Map.of("BodyInsnConditionNormalization", "RuntimeBodyInsnConditionNormalization"),
                true
        );
        var variantContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnConditionNormalization",
                "branch_on_variant"
        );
        var intContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnConditionNormalization",
                "branch_on_int"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var variantInstructions = allInstructions(variantContext.targetFunction());
        var intInstructions = allInstructions(intContext.targetFunction());

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertEquals(0, countInstructions(variantInstructions, PackVariantInsn.class)),
                () -> assertEquals(1, countInstructions(variantInstructions, UnpackVariantInsn.class)),
                () -> assertEquals(1, countInstructions(variantInstructions, GoIfInsn.class)),
                () -> assertEquals(1, countInstructions(intInstructions, PackVariantInsn.class)),
                () -> assertEquals(1, countInstructions(intInstructions, UnpackVariantInsn.class)),
                () -> assertEquals(1, countInstructions(intInstructions, GoIfInsn.class))
        );
    }

    @Test
    void runMaterializesValueContextConditionalAsMergeSlotWritesWithHeterogeneousArmCast() throws Exception {
        var prepared = prepareContext(
                "body_insn_conditional_merge.gd",
                """
                        class_name BodyInsnConditionalMerge
                        extends RefCounted
                        
                        func homogeneous(flag: bool, yes: int, no: int) -> int:
                            return yes if flag else no
                        
                        func mixed(flag: bool, seed: int) -> float:
                            return seed if flag else 2.5
                        """,
                Map.of("BodyInsnConditionalMerge", "RuntimeBodyInsnConditionalMerge"),
                true
        );
        var homogeneousContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnConditionalMerge",
                "homogeneous"
        );
        var mixedContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnConditionalMerge",
                "mixed"
        );
        var homogeneousMergeValueId = requireSingleMergeValueId(homogeneousContext.requireFrontendCfgGraph());
        var mixedMergeValueId = requireSingleMergeValueId(mixedContext.requireFrontendCfgGraph());

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var homogeneousFunction = homogeneousContext.targetFunction();
        var mixedFunction = mixedContext.targetFunction();
        var homogeneousInstructions = allInstructions(homogeneousFunction);
        var mixedInstructions = allInstructions(mixedFunction);
        var homogeneousMergeSlotId = "cfg_merge_" + homogeneousMergeValueId;
        var mixedMergeSlotId = "cfg_merge_" + mixedMergeValueId;
        var mixedMergeWrites = mixedInstructions.stream()
                .filter(insn -> insn instanceof AssignInsn(var result, _)
                        && LirSlot.defId(result).equals(mixedMergeSlotId))
                .map(AssignInsn.class::cast)
                .toList();
        var armCast = requireOnlyInstruction(mixedFunction, CallIntrinsicInsn.class, typedInstruction -> (CallIntrinsicInsn<Lir>) typedInstruction);

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                // Homogeneous int arms: one condition branch, two direct merge writes, merge read at
                // the return, and no boundary conversions anywhere.
                () -> assertEquals(1, countInstructions(homogeneousInstructions, GoIfInsn.class)),
                () -> assertEquals(
                        2,
                        homogeneousInstructions.stream()
                                .filter(insn -> insn instanceof AssignInsn(var result, _)
                                        && LirSlot.defId(result).equals(homogeneousMergeSlotId))
                                .count()
                ),
                () -> assertTrue(homogeneousFunction.hasVariable(homogeneousMergeSlotId)),
                () -> assertEquals(GdIntType.INT, requireVariableType(homogeneousFunction, homogeneousMergeSlotId)),
                () -> assertEquals(homogeneousMergeSlotId, LirSlot.useId(requireOnlyReturnInsn(homogeneousFunction).returnValue())),
                () -> assertEquals(0, countInstructions(homogeneousInstructions, PackVariantInsn.class)),
                () -> assertEquals(0, countInstructions(homogeneousInstructions, UnpackVariantInsn.class)),
                () -> assertEquals(0, countInstructions(homogeneousInstructions, CallIntrinsicInsn.class)),
                // Heterogeneous arms: the int arm is intrinsically cast to the float merge slot type
                // before its merge write; the float arm writes directly.
                () -> assertEquals(1, countInstructions(mixedInstructions, GoIfInsn.class)),
                () -> assertEquals(2, mixedMergeWrites.size()),
                () -> assertEquals("c_int_to_float", armCast.intrinsicName()),
                () -> assertEquals(GdFloatType.FLOAT, requireIntrinsicResultType(mixedFunction, armCast)),
                () -> assertEquals(
                        GdIntType.INT,
                        requireVariableType(mixedFunction, onlyVariableOperandId(armCast.args()))
                ),
                () -> assertTrue(mixedMergeWrites.stream()
                        .anyMatch(assign -> LirSlot.useId(assign.source()).equals(LirInstructionOps.resultId(armCast)))),
                () -> assertEquals(GdFloatType.FLOAT, requireVariableType(mixedFunction, mixedMergeSlotId)),
                () -> assertEquals(mixedMergeSlotId, LirSlot.useId(requireOnlyReturnInsn(mixedFunction).returnValue())),
                () -> assertEquals(0, countInstructions(mixedInstructions, PackVariantInsn.class)),
                () -> assertEquals(0, countInstructions(mixedInstructions, UnpackVariantInsn.class))
        );
    }

    @Test
    void runNormalizesConditionalConditionValuesAtBranchProcessors() throws Exception {
        var prepared = prepareContext(
                "body_insn_conditional_condition_normalization.gd",
                """
                        class_name BodyInsnConditionalConditionNormalization
                        extends RefCounted
                        
                        func variant_condition(box: Variant, yes: int, no: int) -> int:
                            return yes if box else no
                        
                        func int_condition(count: int, yes: int, no: int) -> int:
                            return yes if count else no
                        """,
                Map.of(
                        "BodyInsnConditionalConditionNormalization",
                        "RuntimeBodyInsnConditionalConditionNormalization"
                ),
                true
        );
        var variantContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnConditionalConditionNormalization",
                "variant_condition"
        );
        var intContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnConditionalConditionNormalization",
                "int_condition"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var variantInstructions = allInstructions(variantContext.targetFunction());
        var intInstructions = allInstructions(intContext.targetFunction());

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertEquals(0, countInstructions(variantInstructions, PackVariantInsn.class)),
                () -> assertEquals(1, countInstructions(variantInstructions, UnpackVariantInsn.class)),
                () -> assertEquals(1, countInstructions(variantInstructions, GoIfInsn.class)),
                () -> assertEquals(1, countInstructions(intInstructions, PackVariantInsn.class)),
                () -> assertEquals(1, countInstructions(intInstructions, UnpackVariantInsn.class)),
                () -> assertEquals(1, countInstructions(intInstructions, GoIfInsn.class))
        );
    }

    @Test
    void runLowersConditionContextConditionalAsPureControlFlowWithoutMergeSlots() throws Exception {
        var prepared = prepareContext(
                "body_insn_conditional_condition_context.gd",
                """
                        class_name BodyInsnConditionalConditionContext
                        extends RefCounted
                        
                        func branch_on_conditional(flag: bool, a: bool, b: bool) -> int:
                            if a if flag else b:
                                return 1
                            return 2
                        """,
                Map.of("BodyInsnConditionalConditionContext", "RuntimeBodyInsnConditionalConditionContext"),
                true
        );
        var branchContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnConditionalConditionContext",
                "branch_on_conditional"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var function = branchContext.targetFunction();
        var instructions = allInstructions(function);

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                // Pure control-flow expansion: one branch for the outer condition plus one
                // truthiness branch per arm, all reading branch-local temp slots.
                () -> assertEquals(3, countInstructions(instructions, GoIfInsn.class)),
                () -> assertEquals(0, countInstructions(instructions, PackVariantInsn.class)),
                () -> assertEquals(0, countInstructions(instructions, UnpackVariantInsn.class)),
                () -> assertFalse(instructions.stream().anyMatch(LiteralBoolInsn.class::isInstance)),
                // No merge slot may exist anywhere in a condition-context conditional.
                () -> assertFalse(instructions.stream().anyMatch(insn ->
                        insn instanceof AssignInsn(var result, _) && LirSlot.defId(result).startsWith("cfg_merge_")
                )),
                () -> assertTrue(function.getVariables().keySet().stream().noneMatch(name -> name.startsWith("cfg_merge_")))
        );
    }

    @Test
    void runLowersStatementPositionConditionalAndInferredLocalMergeSlots() throws Exception {
        var prepared = prepareContext(
                "body_insn_conditional_statement_and_local.gd",
                """
                        class_name BodyInsnConditionalStatementAndLocal
                        extends RefCounted
                        
                        func discard(flag: bool, seed: int) -> int:
                            seed if flag else 0
                            return seed
                        
                        func stabilize(flag: bool) -> float:
                            var x := 1 if flag else 2.5
                            return x
                        """,
                Map.of("BodyInsnConditionalStatementAndLocal", "RuntimeBodyInsnConditionalStatementAndLocal"),
                true
        );
        var discardContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnConditionalStatementAndLocal",
                "discard"
        );
        var stabilizeContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnConditionalStatementAndLocal",
                "stabilize"
        );
        var discardMergeValueId = requireSingleMergeValueId(discardContext.requireFrontendCfgGraph());
        var stabilizeMergeValueId = requireSingleMergeValueId(stabilizeContext.requireFrontendCfgGraph());

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var discardFunction = discardContext.targetFunction();
        var stabilizeFunction = stabilizeContext.targetFunction();
        var discardInstructions = allInstructions(discardFunction);
        var stabilizeInstructions = allInstructions(stabilizeFunction);
        var discardMergeSlotId = "cfg_merge_" + discardMergeValueId;
        var stabilizeMergeSlotId = "cfg_merge_" + stabilizeMergeValueId;
        var stabilizeAssignSources = assignSourcesByTarget(stabilizeInstructions);
        var stabilizeCast = requireOnlyInstruction(stabilizeFunction, CallIntrinsicInsn.class, typedInstruction -> (CallIntrinsicInsn<Lir>) typedInstruction);

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                // Statement position: the discarded conditional still materializes both arm writes
                // into its merge slot, but the return keeps reading the original local.
                () -> assertEquals(1, countInstructions(discardInstructions, GoIfInsn.class)),
                () -> assertEquals(
                        2,
                        discardInstructions.stream()
                                .filter(insn -> insn instanceof AssignInsn(var result, _)
                                        && LirSlot.defId(result).equals(discardMergeSlotId))
                                .count()
                ),
                () -> assertNotEquals(discardMergeSlotId, LirSlot.useId(requireOnlyReturnInsn(discardFunction).returnValue())),
                // Inferred local: slot stabilization picks the merged float type, the declaration-name
                // preferred id becomes the merge slot id, and the local init copies it into `x`.
                () -> assertEquals(GdFloatType.FLOAT, requireVariableType(stabilizeFunction, "x")),
                () -> assertEquals("c_int_to_float", stabilizeCast.intrinsicName()),
                () -> assertEquals(stabilizeMergeSlotId, stabilizeAssignSources.get("x")),
                () -> assertTrue(stabilizeMergeSlotId.startsWith("cfg_merge_x_")),
                // The return reads through the ordinary local-read temp, whose source is `x`.
                () -> assertEquals("x", stabilizeAssignSources.get(LirSlot.useId(requireOnlyReturnInsn(stabilizeFunction).returnValue()))),
                () -> assertEquals(0, countInstructions(stabilizeInstructions, PackVariantInsn.class)),
                () -> assertEquals(0, countInstructions(stabilizeInstructions, UnpackVariantInsn.class))
        );
    }

    @Test
    void runFailsFastWhenConditionFactLeaksCompilerOnlyType() throws Exception {
        var prepared = prepareContext(
                "body_insn_compiler_only_condition.gd",
                """
                        class_name BodyInsnCompilerOnlyCondition
                        extends RefCounted
                        
                        func branch_on_int(count: int) -> int:
                            if count:
                                return 1
                            return 2
                        """,
                Map.of("BodyInsnCompilerOnlyCondition", "RuntimeBodyInsnCompilerOnlyCondition"),
                true
        );
        var functionContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnCompilerOnlyCondition",
                "branch_on_int"
        );
        var root = assertInstanceOf(Block.class, functionContext.loweringRoot());
        var ifStatement = assertInstanceOf(IfStatement.class, root.statements().getFirst());
        functionContext.analysisData().expressionTypes().put(
                ifStatement.condition(),
                FrontendExpressionType.resolved(GdccForRangeIterType.FOR_RANGE_ITER)
        );

        var failure = assertThrows(
                IllegalStateException.class,
                () -> new FrontendLoweringBodyInsnPass().run(prepared.context())
        );

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertTrue(failure.getMessage().contains("compiler-only type leaked into frontend condition normalization"))
        );
    }

    @Test
    void runFailsFastWhenCompilerOnlyTypeLeaksIntoPropertyStoreValue() throws Exception {
        var prepared = prepareContext(
                "body_insn_compiler_only_property_store.gd",
                """
                        class_name BodyInsnCompilerOnlyPropertyStore
                        extends RefCounted
                        
                        var payload_int: int
                        
                        func ping(box: Variant) -> void:
                            payload_int = box
                        """,
                Map.of("BodyInsnCompilerOnlyPropertyStore", "RuntimeBodyInsnCompilerOnlyPropertyStore"),
                true
        );
        var functionContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnCompilerOnlyPropertyStore",
                "ping"
        );
        var root = assertInstanceOf(Block.class, functionContext.loweringRoot());
        var statement = assertInstanceOf(ExpressionStatement.class, root.statements().getFirst());
        var assignment = assertInstanceOf(AssignmentExpression.class, statement.expression());
        functionContext.analysisData().expressionTypes().put(
                assignment.right(),
                FrontendExpressionType.resolved(GdccForRangeIterType.FOR_RANGE_ITER)
        );

        var failure = assertThrows(
                IllegalStateException.class,
                () -> new FrontendLoweringBodyInsnPass().run(prepared.context())
        );

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertTrue(failure.getMessage().contains("compiler-only type leaked into frontend boundary source")),
                () -> assertTrue(failure.getMessage().contains("store_property"))
        );
    }

    @Test
    void runFailsFastWhenCompilerOnlyTypeLeaksIntoSubscriptStoreValue() throws Exception {
        var prepared = prepareContext(
                "body_insn_compiler_only_subscript_store.gd",
                """
                        class_name BodyInsnCompilerOnlySubscriptStore
                        extends RefCounted
                        
                        func ping(values: Array[int], box: Variant) -> void:
                            values[0] = box
                        """,
                Map.of("BodyInsnCompilerOnlySubscriptStore", "RuntimeBodyInsnCompilerOnlySubscriptStore"),
                true
        );
        var functionContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnCompilerOnlySubscriptStore",
                "ping"
        );
        var root = assertInstanceOf(Block.class, functionContext.loweringRoot());
        var statement = assertInstanceOf(ExpressionStatement.class, root.statements().getFirst());
        var assignment = assertInstanceOf(AssignmentExpression.class, statement.expression());
        functionContext.analysisData().expressionTypes().put(
                assignment.right(),
                FrontendExpressionType.resolved(GdccForRangeIterType.FOR_RANGE_ITER)
        );

        var failure = assertThrows(
                IllegalStateException.class,
                () -> new FrontendLoweringBodyInsnPass().run(prepared.context())
        );

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertTrue(failure.getMessage().contains("compiler-only type leaked into frontend boundary source")),
                () -> assertTrue(failure.getMessage().contains("store_subscript"))
        );
    }

    @Test
    void runFailsFastWhenCompilerOnlyTypeLeaksIntoSubscriptReadKey() throws Exception {
        var prepared = prepareContext(
                "body_insn_compiler_only_subscript_key.gd",
                """
                        class_name BodyInsnCompilerOnlySubscriptKey
                        extends RefCounted
                        
                        func ping(values: Array[int], box: Variant) -> int:
                            return values[box]
                        """,
                Map.of("BodyInsnCompilerOnlySubscriptKey", "RuntimeBodyInsnCompilerOnlySubscriptKey"),
                true
        );
        var functionContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnCompilerOnlySubscriptKey",
                "ping"
        );
        var root = assertInstanceOf(Block.class, functionContext.loweringRoot());
        var returnStatement = assertInstanceOf(ReturnStatement.class, root.statements().getFirst());
        var subscript = assertInstanceOf(SubscriptExpression.class, returnStatement.value());
        functionContext.analysisData().expressionTypes().put(
                subscript.arguments().getFirst(),
                FrontendExpressionType.resolved(GdccForRangeIterType.FOR_RANGE_ITER)
        );

        var failure = assertThrows(
                IllegalStateException.class,
                () -> new FrontendLoweringBodyInsnPass().run(prepared.context())
        );

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertTrue(failure.getMessage().contains("compiler-only type leaked into frontend boundary source")),
                () -> assertTrue(failure.getMessage().contains("subscript_read_key"))
        );
    }

    @Test
    void runFailsFastWhenCompilerOnlyTypeLeaksIntoFixedCallArgument() throws Exception {
        var prepared = prepareContext(
                "body_insn_compiler_only_fixed_call_arg.gd",
                """
                        class_name BodyInsnCompilerOnlyFixedCallArg
                        extends RefCounted
                        
                        func take_i(value: int) -> int:
                            return value
                        
                        func call_concrete(box: Variant) -> int:
                            return take_i(box)
                        """,
                Map.of("BodyInsnCompilerOnlyFixedCallArg", "RuntimeBodyInsnCompilerOnlyFixedCallArg"),
                true
        );
        var functionContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnCompilerOnlyFixedCallArg",
                "call_concrete"
        );
        var root = assertInstanceOf(Block.class, functionContext.loweringRoot());
        var returnStatement = assertInstanceOf(ReturnStatement.class, root.statements().getFirst());
        var callExpression = assertInstanceOf(CallExpression.class, returnStatement.value());
        functionContext.analysisData().expressionTypes().put(
                callExpression.arguments().getFirst(),
                FrontendExpressionType.resolved(GdccForRangeIterType.FOR_RANGE_ITER)
        );

        var failure = assertThrows(
                IllegalStateException.class,
                () -> new FrontendLoweringBodyInsnPass().run(prepared.context())
        );

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertTrue(failure.getMessage().contains("compiler-only type leaked into frontend boundary source")),
                () -> assertTrue(failure.getMessage().contains("call_fixed_0"))
        );
    }

    @Test
    void runFailsFastWhenCompilerOnlyTypeLeaksIntoVarargTailArgument() throws Exception {
        var prepared = prepareContext(
                "body_insn_compiler_only_vararg_arg.gd",
                """
                        class_name BodyInsnCompilerOnlyVarargArg
                        extends RefCounted
                        
                        func call_vararg(seed: int, box: Variant) -> void:
                            print(seed, box)
                        """,
                Map.of("BodyInsnCompilerOnlyVarargArg", "RuntimeBodyInsnCompilerOnlyVarargArg"),
                true
        );
        var functionContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnCompilerOnlyVarargArg",
                "call_vararg"
        );
        var root = assertInstanceOf(Block.class, functionContext.loweringRoot());
        var statement = assertInstanceOf(ExpressionStatement.class, root.statements().getFirst());
        var callExpression = assertInstanceOf(CallExpression.class, statement.expression());
        functionContext.analysisData().expressionTypes().put(
                callExpression.arguments().get(1),
                FrontendExpressionType.resolved(GdccForRangeIterType.FOR_RANGE_ITER)
        );

        var failure = assertThrows(
                IllegalStateException.class,
                () -> new FrontendLoweringBodyInsnPass().run(prepared.context())
        );

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertTrue(failure.getMessage().contains("compiler-only type leaked into frontend boundary source")),
                () -> assertTrue(failure.getMessage().contains("call_vararg_1"), "Expected 'call_vararg_1' in: " + failure.getMessage())
        );
    }

    @Test
    void runFailsFastWhenCompilerOnlyTypeLeaksIntoReturnSlot() throws Exception {
        var prepared = prepareContext(
                "body_insn_compiler_only_return_slot.gd",
                """
                        class_name BodyInsnCompilerOnlyReturnSlot
                        extends RefCounted
                        
                        func ping(box: Variant) -> int:
                            return box
                        """,
                Map.of("BodyInsnCompilerOnlyReturnSlot", "RuntimeBodyInsnCompilerOnlyReturnSlot"),
                true
        );
        var functionContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnCompilerOnlyReturnSlot",
                "ping"
        );
        var root = assertInstanceOf(Block.class, functionContext.loweringRoot());
        var returnStatement = assertInstanceOf(ReturnStatement.class, root.statements().getFirst());
        var returnExpression = returnStatement.value();
        assertNotNull(returnExpression);
        functionContext.analysisData().expressionTypes().put(
                returnExpression,
                FrontendExpressionType.resolved(GdccForRangeIterType.FOR_RANGE_ITER)
        );

        var failure = assertThrows(
                IllegalStateException.class,
                () -> new FrontendLoweringBodyInsnPass().run(prepared.context())
        );

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertTrue(failure.getMessage().contains("compiler-only type leaked into frontend boundary source")),
                () -> assertTrue(failure.getMessage().contains("return_value"))
        );
    }

    @Test
    void runChoosesIndexedNamedAndKeyedSubscriptInstructionsFromPublishedKeyTypes() throws Exception {
        var prepared = prepareContext(
                "body_insn_subscript_modes.gd",
                """
                        class_name BodyInsnSubscriptModes
                        extends RefCounted
                        
                        func ping(
                            values: Array[int],
                            dict_by_name: Dictionary[StringName, int],
                            dict_by_text: Dictionary[String, int],
                            idx: int,
                            name_key: StringName,
                            text_key: String
                        ) -> int:
                            values[idx] = 11
                            dict_by_name[name_key] = 22
                            dict_by_text[text_key] = 33
                            return values[idx] + dict_by_name[name_key] + dict_by_text[text_key]
                        """,
                Map.of("BodyInsnSubscriptModes", "RuntimeBodyInsnSubscriptModes"),
                true
        );
        var pingContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnSubscriptModes",
                "ping"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var allInstructions = allInstructions(pingContext.targetFunction());

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertEquals(1, countInstructions(allInstructions, VariantSetIndexedInsn.class)),
                () -> assertEquals(1, countInstructions(allInstructions, VariantGetIndexedInsn.class)),
                () -> assertEquals(1, countInstructions(allInstructions, VariantSetNamedInsn.class)),
                () -> assertEquals(1, countInstructions(allInstructions, VariantGetNamedInsn.class)),
                () -> assertEquals(1, countInstructions(allInstructions, VariantSetKeyedInsn.class)),
                () -> assertEquals(1, countInstructions(allInstructions, VariantGetKeyedInsn.class)),
                () -> assertFalse(allInstructions.stream().anyMatch(VariantSetInsn.class::isInstance)),
                () -> assertFalse(allInstructions.stream().anyMatch(VariantGetInsn.class::isInstance))
        );
    }

    @Test
    void runMaterializesPlainDictionaryStringKeysThroughSharedVariantBoundary() throws Exception {
        var prepared = prepareContext(
                "body_insn_plain_dictionary_string_key.gd",
                """
                        class_name BodyInsnPlainDictionaryStringKey
                        extends RefCounted
                        
                        func ping(box: Dictionary, key: String) -> int:
                            box[key] = 7
                            return int(box[key])
                        """,
                Map.of("BodyInsnPlainDictionaryStringKey", "RuntimeBodyInsnPlainDictionaryStringKey"),
                true
        );
        var pingContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnPlainDictionaryStringKey",
                "ping"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var instructions = allInstructions(pingContext.targetFunction());
        var setInsn = requireOnlyInstruction(pingContext.targetFunction(), VariantSetInsn.class, typedInstruction -> (VariantSetInsn<Lir>) typedInstruction);
        var getInsn = requireOnlyInstruction(pingContext.targetFunction(), VariantGetInsn.class, typedInstruction -> (VariantGetInsn<Lir>) typedInstruction);
        var keyPackResultIds = packResultIds(instructions);

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertEquals(1, countInstructions(instructions, VariantSetInsn.class)),
                () -> assertEquals(1, countInstructions(instructions, VariantGetInsn.class)),
                () -> assertTrue(keyPackResultIds.contains(LirSlot.useId(setInsn.key()))),
                () -> assertTrue(keyPackResultIds.contains(LirSlot.useId(getInsn.key()))),
                () -> assertEquals(0, countInstructions(instructions, VariantSetIndexedInsn.class)),
                () -> assertEquals(0, countInstructions(instructions, VariantGetIndexedInsn.class)),
                () -> assertEquals(0, countInstructions(instructions, VariantSetNamedInsn.class)),
                () -> assertEquals(0, countInstructions(instructions, VariantGetNamedInsn.class)),
                () -> assertFalse(instructions.stream().anyMatch(VariantSetKeyedInsn.class::isInstance)),
                () -> assertFalse(instructions.stream().anyMatch(VariantGetKeyedInsn.class::isInstance))
        );
    }

    @Test
    void runMaterializesSubscriptKeysBeforeSelectingAccessInstructions() throws Exception {
        var prepared = prepareContext(
                "body_insn_subscript_key_materialization.gd",
                """
                        class_name BodyInsnSubscriptKeyMaterialization
                        extends RefCounted
                        
                        func dictionary_ops(box: Dictionary[float, int], key: int) -> int:
                            box[key] = 7
                            return box[key]
                        
                        func array_ops(values: Array[int], key: Variant) -> int:
                            values[key] = 11
                            return values[key]
                        
                        func packed_ops(values: PackedInt32Array, key: Variant) -> int:
                            values[key] = 13
                            return values[key]
                        """,
                Map.of(
                        "BodyInsnSubscriptKeyMaterialization",
                        "RuntimeBodyInsnSubscriptKeyMaterialization"
                ),
                true
        );
        var dictionaryContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnSubscriptKeyMaterialization",
                "dictionary_ops"
        );
        var arrayContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnSubscriptKeyMaterialization",
                "array_ops"
        );
        var packedContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnSubscriptKeyMaterialization",
                "packed_ops"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var dictionaryInstructions = allInstructions(dictionaryContext.targetFunction());
        var arrayInstructions = allInstructions(arrayContext.targetFunction());
        var packedInstructions = allInstructions(packedContext.targetFunction());
        var dictionaryCasts = dictionaryInstructions.stream()
                .filter(CallIntrinsicInsn.class::isInstance)
                .map(typedInstruction -> (CallIntrinsicInsn<Lir>) typedInstruction)
                .toList();
        var setKeyedInsn = requireOnlyInstruction(dictionaryContext.targetFunction(), VariantSetKeyedInsn.class, typedInstruction -> (VariantSetKeyedInsn<Lir>) typedInstruction);
        var getKeyedInsn = requireOnlyInstruction(dictionaryContext.targetFunction(), VariantGetKeyedInsn.class, typedInstruction -> (VariantGetKeyedInsn<Lir>) typedInstruction);
        var arrayUnpacks = arrayInstructions.stream()
                .filter(UnpackVariantInsn.class::isInstance)
                .map(typedInstruction -> (UnpackVariantInsn<Lir>) typedInstruction)
                .toList();
        var setIndexedInsn = requireOnlyInstruction(arrayContext.targetFunction(), VariantSetIndexedInsn.class, typedInstruction -> (VariantSetIndexedInsn<Lir>) typedInstruction);
        var getIndexedInsn = requireOnlyInstruction(arrayContext.targetFunction(), VariantGetIndexedInsn.class, typedInstruction -> (VariantGetIndexedInsn<Lir>) typedInstruction);
        var packedUnpacks = packedInstructions.stream()
                .filter(UnpackVariantInsn.class::isInstance)
                .map(typedInstruction -> (UnpackVariantInsn<Lir>) typedInstruction)
                .toList();
        var packedSetIndexedInsn = requireOnlyInstruction(packedContext.targetFunction(), VariantSetIndexedInsn.class, typedInstruction -> (VariantSetIndexedInsn<Lir>) typedInstruction);
        var packedGetIndexedInsn = requireOnlyInstruction(packedContext.targetFunction(), VariantGetIndexedInsn.class, typedInstruction -> (VariantGetIndexedInsn<Lir>) typedInstruction);

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertEquals(2, dictionaryCasts.size()),
                () -> assertTrue(dictionaryCasts.stream().allMatch(insn -> insn.intrinsicName().equals("c_int_to_float"))),
                () -> assertTrue(dictionaryCasts.stream().map(LirInstructionOps::resultId).anyMatch(LirSlot.useId(setKeyedInsn.key())::equals)),
                () -> assertTrue(dictionaryCasts.stream().map(LirInstructionOps::resultId).anyMatch(LirSlot.useId(getKeyedInsn.key())::equals)),
                () -> assertTrue(dictionaryCasts.stream().allMatch(insn -> requireIntrinsicResultType(
                        dictionaryContext.targetFunction(),
                        insn
                ).equals(GdFloatType.FLOAT))),
                () -> assertEquals(
                        GdIntType.INT,
                        requireVariableType(
                                dictionaryContext.targetFunction(),
                                onlyVariableOperandId(dictionaryCasts.getFirst().args())
                        )
                ),
                () -> assertFalse(dictionaryInstructions.stream().anyMatch(VariantSetInsn.class::isInstance)),
                () -> assertFalse(dictionaryInstructions.stream().anyMatch(VariantGetInsn.class::isInstance)),
                () -> assertEquals(2, arrayUnpacks.size()),
                () -> assertTrue(arrayUnpacks.stream().map(LirInstructionOps::resultId).anyMatch(LirSlot.useId(setIndexedInsn.index())::equals)),
                () -> assertTrue(arrayUnpacks.stream().map(LirInstructionOps::resultId).anyMatch(LirSlot.useId(getIndexedInsn.index())::equals)),
                () -> assertTrue(arrayUnpacks.stream().allMatch(insn -> requireVariableType(
                        arrayContext.targetFunction(),
                        LirInstructionOps.resultId(insn)
                ).equals(GdIntType.INT))),
                () -> assertTrue(arrayUnpacks.stream().allMatch(insn -> requireVariableType(
                        arrayContext.targetFunction(),
                        LirSlot.useId(insn.variant())
                ).equals(GdVariantType.VARIANT))),
                () -> assertFalse(arrayInstructions.stream().anyMatch(VariantSetInsn.class::isInstance)),
                () -> assertFalse(arrayInstructions.stream().anyMatch(VariantGetInsn.class::isInstance)),
                () -> assertFalse(arrayInstructions.stream().anyMatch(VariantSetKeyedInsn.class::isInstance)),
                () -> assertFalse(arrayInstructions.stream().anyMatch(VariantGetKeyedInsn.class::isInstance)),
                () -> assertEquals(2, packedUnpacks.size()),
                () -> assertTrue(packedUnpacks.stream()
                        .map(LirInstructionOps::resultId)
                        .anyMatch(LirSlot.useId(packedSetIndexedInsn.index())::equals)),
                () -> assertTrue(packedUnpacks.stream()
                        .map(LirInstructionOps::resultId)
                        .anyMatch(LirSlot.useId(packedGetIndexedInsn.index())::equals)),
                () -> assertTrue(packedUnpacks.stream().allMatch(insn -> requireVariableType(
                        packedContext.targetFunction(),
                        LirInstructionOps.resultId(insn)
                ).equals(GdIntType.INT))),
                () -> assertTrue(packedUnpacks.stream().allMatch(insn -> requireVariableType(
                        packedContext.targetFunction(),
                        LirSlot.useId(insn.variant())
                ).equals(GdVariantType.VARIANT))),
                () -> assertFalse(packedInstructions.stream().anyMatch(VariantSetInsn.class::isInstance)),
                () -> assertFalse(packedInstructions.stream().anyMatch(VariantGetInsn.class::isInstance)),
                () -> assertFalse(packedInstructions.stream().anyMatch(VariantSetKeyedInsn.class::isInstance)),
                () -> assertFalse(packedInstructions.stream().anyMatch(VariantGetKeyedInsn.class::isInstance))
        );
    }

    @Test
    void runMaterializesVectorIntrinsicCastsForSubscriptKeyAndValueBoundaries() throws Exception {
        var prepared = prepareContext(
                "body_insn_vector_subscript_boundary.gd",
                """
                        class_name BodyInsnVectorSubscriptBoundary
                        extends RefCounted
                        
                        func dictionary_ops(box: Dictionary[Vector3, Vector3], key: Vector3i, value: Vector3i) -> Vector3:
                            box[key] = value
                            return box[key]
                        """,
                Map.of("BodyInsnVectorSubscriptBoundary", "RuntimeBodyInsnVectorSubscriptBoundary"),
                true
        );
        var dictionaryContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnVectorSubscriptBoundary",
                "dictionary_ops"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var instructions = allInstructions(dictionaryContext.targetFunction());
        var vectorCasts = instructions.stream()
                .filter(CallIntrinsicInsn.class::isInstance)
                .map(typedInstruction -> (CallIntrinsicInsn<Lir>) typedInstruction)
                .toList();
        var setKeyedInsn = requireOnlyInstruction(dictionaryContext.targetFunction(), VariantSetKeyedInsn.class, typedInstruction -> (VariantSetKeyedInsn<Lir>) typedInstruction);
        var getKeyedInsn = requireOnlyInstruction(dictionaryContext.targetFunction(), VariantGetKeyedInsn.class, typedInstruction -> (VariantGetKeyedInsn<Lir>) typedInstruction);
        var castResultIds = vectorCasts.stream()
                .map(LirInstructionOps::resultId)
                .toList();

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertEquals(3, vectorCasts.size()),
                () -> assertTrue(vectorCasts.stream().allMatch(insn -> insn.intrinsicName().equals("c_vector3i_to_vector3"))),
                () -> assertTrue(castResultIds.contains(LirSlot.useId(setKeyedInsn.key()))),
                () -> assertTrue(castResultIds.contains(LirSlot.useId(setKeyedInsn.value()))),
                () -> assertTrue(castResultIds.contains(LirSlot.useId(getKeyedInsn.key()))),
                () -> assertTrue(vectorCasts.stream().allMatch(insn -> requireIntrinsicResultType(
                        dictionaryContext.targetFunction(),
                        insn
                ).equals(GdFloatVectorType.VECTOR3))),
                () -> assertTrue(vectorCasts.stream().allMatch(insn -> requireVariableType(
                        dictionaryContext.targetFunction(),
                        onlyVariableOperandId(insn.args())
                ).equals(GdIntVectorType.VECTOR3I))),
                () -> assertFalse(instructions.stream().anyMatch(VariantSetInsn.class::isInstance)),
                () -> assertFalse(instructions.stream().anyMatch(VariantGetInsn.class::isInstance)),
                () -> assertEquals(0, countInstructions(instructions, PackVariantInsn.class)),
                () -> assertEquals(0, countInstructions(instructions, UnpackVariantInsn.class))
        );
    }

    @Test
    void runMaterializesStringFamilySubscriptKeysBeforeSelectingAccessInstructions() throws Exception {
        var prepared = prepareContext(
                "body_insn_string_family_subscript_key_boundary.gd",
                """
                        class_name BodyInsnStringFamilySubscriptKeyBoundary
                        extends RefCounted
                        
                        func name_key_ops(box: Dictionary[StringName, int], key: String) -> int:
                            box[key] = 7
                            return box[key]
                        
                        func text_key_ops(box: Dictionary[String, int], key: StringName) -> int:
                            box[key] = 11
                            return box[key]
                        """,
                Map.of(
                        "BodyInsnStringFamilySubscriptKeyBoundary",
                        "RuntimeBodyInsnStringFamilySubscriptKeyBoundary"
                ),
                true
        );
        var nameContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnStringFamilySubscriptKeyBoundary",
                "name_key_ops"
        );
        var textContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnStringFamilySubscriptKeyBoundary",
                "text_key_ops"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var nameInstructions = allInstructions(nameContext.targetFunction());
        var textInstructions = allInstructions(textContext.targetFunction());
        var nameConstructors = constructBuiltinInsns(nameInstructions);
        var textConstructors = constructBuiltinInsns(textInstructions);
        var nameConstructorResultIds = nameConstructors.stream()
                .map(LirInstructionOps::resultId)
                .toList();
        var textConstructorResultIds = textConstructors.stream()
                .map(LirInstructionOps::resultId)
                .toList();
        var setNamedInsn = requireOnlyInstruction(nameContext.targetFunction(), VariantSetNamedInsn.class, typedInstruction -> (VariantSetNamedInsn<Lir>) typedInstruction);
        var getNamedInsn = requireOnlyInstruction(nameContext.targetFunction(), VariantGetNamedInsn.class, typedInstruction -> (VariantGetNamedInsn<Lir>) typedInstruction);
        var setKeyedInsn = requireOnlyInstruction(textContext.targetFunction(), VariantSetKeyedInsn.class, typedInstruction -> (VariantSetKeyedInsn<Lir>) typedInstruction);
        var getKeyedInsn = requireOnlyInstruction(textContext.targetFunction(), VariantGetKeyedInsn.class, typedInstruction -> (VariantGetKeyedInsn<Lir>) typedInstruction);

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertEquals(2, nameConstructors.size()),
                () -> assertEquals(2, textConstructors.size()),
                () -> assertTrue(nameConstructorResultIds.contains(LirSlot.useId(setNamedInsn.name()))),
                () -> assertTrue(nameConstructorResultIds.contains(LirSlot.useId(getNamedInsn.name()))),
                () -> assertTrue(textConstructorResultIds.contains(LirSlot.useId(setKeyedInsn.key()))),
                () -> assertTrue(textConstructorResultIds.contains(LirSlot.useId(getKeyedInsn.key()))),
                () -> assertTrue(nameConstructors.stream().allMatch(insn -> requireVariableType(
                        nameContext.targetFunction(),
                        LirInstructionOps.resultId(insn)
                ).equals(GdStringNameType.STRING_NAME))),
                () -> assertTrue(nameConstructors.stream().allMatch(insn -> requireVariableType(
                        nameContext.targetFunction(),
                        onlyVariableOperandId(insn.args())
                ).equals(GdStringType.STRING))),
                () -> assertTrue(textConstructors.stream().allMatch(insn -> requireVariableType(
                        textContext.targetFunction(),
                        LirInstructionOps.resultId(insn)
                ).equals(GdStringType.STRING))),
                () -> assertTrue(textConstructors.stream().allMatch(insn -> requireVariableType(
                        textContext.targetFunction(),
                        onlyVariableOperandId(insn.args())
                ).equals(GdStringNameType.STRING_NAME))),
                () -> assertFalse(nameInstructions.stream().anyMatch(VariantSetKeyedInsn.class::isInstance)),
                () -> assertFalse(nameInstructions.stream().anyMatch(VariantGetKeyedInsn.class::isInstance)),
                () -> assertFalse(textInstructions.stream().anyMatch(VariantSetNamedInsn.class::isInstance)),
                () -> assertFalse(textInstructions.stream().anyMatch(VariantGetNamedInsn.class::isInstance)),
                () -> assertFalse(nameInstructions.stream().anyMatch(VariantSetInsn.class::isInstance)),
                () -> assertFalse(nameInstructions.stream().anyMatch(VariantGetInsn.class::isInstance)),
                () -> assertFalse(textInstructions.stream().anyMatch(VariantSetInsn.class::isInstance)),
                () -> assertFalse(textInstructions.stream().anyMatch(VariantGetInsn.class::isInstance)),
                () -> assertEquals(0, countInstructions(nameInstructions, CallIntrinsicInsn.class)),
                () -> assertEquals(0, countInstructions(textInstructions, CallIntrinsicInsn.class)),
                () -> assertEquals(0, countInstructions(nameInstructions, PackVariantInsn.class)),
                () -> assertEquals(0, countInstructions(textInstructions, PackVariantInsn.class)),
                () -> assertEquals(0, countInstructions(nameInstructions, UnpackVariantInsn.class)),
                () -> assertEquals(0, countInstructions(textInstructions, UnpackVariantInsn.class))
        );
    }

    @Test
    void runMaterializesStringFamilySubscriptValuesBeforeStoreInstructions() throws Exception {
        var prepared = prepareContext(
                "body_insn_string_family_subscript_value_boundary.gd",
                """
                        class_name BodyInsnStringFamilySubscriptValueBoundary
                        extends RefCounted
                        
                        func name_value_ops(box: Dictionary[int, StringName], value: String) -> void:
                            box[1] = value
                        
                        func text_value_ops(box: Dictionary[int, String], value: StringName) -> void:
                            box[2] = value
                        """,
                Map.of(
                        "BodyInsnStringFamilySubscriptValueBoundary",
                        "RuntimeBodyInsnStringFamilySubscriptValueBoundary"
                ),
                true
        );
        var nameContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnStringFamilySubscriptValueBoundary",
                "name_value_ops"
        );
        var textContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnStringFamilySubscriptValueBoundary",
                "text_value_ops"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var nameInstructions = allInstructions(nameContext.targetFunction());
        var textInstructions = allInstructions(textContext.targetFunction());
        var nameConstructor = requireOnlyInstruction(nameContext.targetFunction(), ConstructBuiltinInsn.class, typedInstruction -> (ConstructBuiltinInsn<Lir>) typedInstruction);
        var textConstructor = requireOnlyInstruction(textContext.targetFunction(), ConstructBuiltinInsn.class, typedInstruction -> (ConstructBuiltinInsn<Lir>) typedInstruction);
        var nameSetInsn = requireOnlyInstruction(nameContext.targetFunction(), VariantSetIndexedInsn.class, typedInstruction -> (VariantSetIndexedInsn<Lir>) typedInstruction);
        var textSetInsn = requireOnlyInstruction(textContext.targetFunction(), VariantSetIndexedInsn.class, typedInstruction -> (VariantSetIndexedInsn<Lir>) typedInstruction);

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertEquals(LirInstructionOps.resultId(nameConstructor), LirSlot.useId(nameSetInsn.value())),
                () -> assertEquals(LirInstructionOps.resultId(textConstructor), LirSlot.useId(textSetInsn.value())),
                () -> assertEquals(
                        GdStringNameType.STRING_NAME,
                        requireVariableType(nameContext.targetFunction(), LirInstructionOps.resultId(nameConstructor))
                ),
                () -> assertEquals(
                        GdStringType.STRING,
                        requireVariableType(textContext.targetFunction(), LirInstructionOps.resultId(textConstructor))
                ),
                () -> assertEquals(
                        GdStringType.STRING,
                        requireVariableType(nameContext.targetFunction(), onlyVariableOperandId(nameConstructor.args()))
                ),
                () -> assertEquals(
                        GdStringNameType.STRING_NAME,
                        requireVariableType(textContext.targetFunction(), onlyVariableOperandId(textConstructor.args()))
                ),
                () -> assertFalse(nameInstructions.stream().anyMatch(VariantSetInsn.class::isInstance)),
                () -> assertFalse(textInstructions.stream().anyMatch(VariantSetInsn.class::isInstance)),
                () -> assertFalse(nameInstructions.stream().anyMatch(VariantSetKeyedInsn.class::isInstance)),
                () -> assertFalse(textInstructions.stream().anyMatch(VariantSetKeyedInsn.class::isInstance)),
                () -> assertFalse(nameInstructions.stream().anyMatch(VariantSetNamedInsn.class::isInstance)),
                () -> assertFalse(textInstructions.stream().anyMatch(VariantSetNamedInsn.class::isInstance)),
                () -> assertEquals(0, countInstructions(nameInstructions, CallIntrinsicInsn.class)),
                () -> assertEquals(0, countInstructions(textInstructions, CallIntrinsicInsn.class)),
                () -> assertEquals(0, countInstructions(nameInstructions, PackVariantInsn.class)),
                () -> assertEquals(0, countInstructions(textInstructions, PackVariantInsn.class)),
                () -> assertEquals(0, countInstructions(nameInstructions, UnpackVariantInsn.class)),
                () -> assertEquals(0, countInstructions(textInstructions, UnpackVariantInsn.class))
        );
    }

    @Test
    void runLowersExplicitSelfDirectPropertyAssignmentTargetWithoutMissingPrefixType() throws Exception {
        var prepared = prepareContext(
                "body_insn_explicit_self_property_assignment.gd",
                """
                        class_name BodyInsnExplicitSelfPropertyAssignment
                        extends RefCounted
                        
                        var hp: int = 0
                        
                        func ping(seed: int) -> void:
                            self.hp = seed
                        """,
                Map.of(
                        "BodyInsnExplicitSelfPropertyAssignment",
                        "RuntimeBodyInsnExplicitSelfPropertyAssignment"
                ),
                true
        );
        var pingContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnExplicitSelfPropertyAssignment",
                "ping"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var instructions = allInstructions(pingContext.targetFunction());
        var propertyStores = instructions.stream()
                .filter(StorePropertyInsn.class::isInstance)
                .map(typedInstruction -> (StorePropertyInsn<Lir>) typedInstruction)
                .filter(instruction -> instruction.propertyName().equals("hp"))
                .toList();

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertEquals(1, propertyStores.size()),
                () -> assertEquals("self", LirSlot.useId(propertyStores.getFirst().object())),
                () -> assertEquals(0, countInstructions(instructions, PackVariantInsn.class)),
                () -> assertEquals(0, countInstructions(instructions, UnpackVariantInsn.class))
        );
    }

    @Test
    void runLowersRotatingCameraExplicitSelfPositionAssignmentSmoke() throws Exception {
        var prepared = prepareContext(
                "body_insn_rotating_camera_self_position.gd",
                """
                        class_name BodyInsnRotatingCameraSelfPosition
                        extends Camera3D
                        
                        func _process(delta: float) -> void:
                            var vec = Vector3(1.0, 0.0, 0.0)
                            self.position = vec
                        """,
                Map.of(
                        "BodyInsnRotatingCameraSelfPosition",
                        "RuntimeBodyInsnRotatingCameraSelfPosition"
                ),
                true
        );
        var processContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnRotatingCameraSelfPosition",
                "_process"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var instructions = allInstructions(processContext.targetFunction());
        var propertyStores = instructions.stream()
                .filter(StorePropertyInsn.class::isInstance)
                .map(typedInstruction -> (StorePropertyInsn<Lir>) typedInstruction)
                .filter(instruction -> instruction.propertyName().equals("position"))
                .toList();
        var vectorConstruct = requireOnlyInstruction(processContext.targetFunction(), ConstructBuiltinInsn.class, typedInstruction -> (ConstructBuiltinInsn<Lir>) typedInstruction);

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertEquals(1, propertyStores.size()),
                () -> assertEquals("self", LirSlot.useId(propertyStores.getFirst().object())),
                () -> assertEquals(3, vectorConstruct.args().size()),
                () -> assertEquals(1, countInstructions(instructions, PackVariantInsn.class)),
                () -> assertEquals(1, countInstructions(instructions, UnpackVariantInsn.class))
        );
    }

    @Test
    void runMaterializesVariantBoundariesForLocalInitializersAndOrdinaryPropertyAssignments() throws Exception {
        var prepared = prepareContext(
                "body_insn_assignment_variant_boundary.gd",
                """
                        class_name BodyInsnAssignmentVariantBoundary
                        extends RefCounted
                        
                        var payload_int: int
                        var payload_variant: Variant
                        
                        func ping(seed: int, box: Variant) -> void:
                            var any = seed
                            var typed: int = any
                            payload_variant = seed
                            payload_int = box
                        """,
                Map.of("BodyInsnAssignmentVariantBoundary", "RuntimeBodyInsnAssignmentVariantBoundary"),
                true
        );
        var pingContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnAssignmentVariantBoundary",
                "ping"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var instructions = allInstructions(pingContext.targetFunction());
        var packedResultIds = packResultIds(instructions);
        var unpackedResultIds = unpackResultIds(instructions);
        var assignSourcesByTarget = assignSourcesByTarget(instructions);
        var payloadVariantStoreIds = storeValueIdsForProperty(instructions, "payload_variant");
        var payloadIntStoreIds = storeValueIdsForProperty(instructions, "payload_int");

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertEquals(2, packedResultIds.size()),
                () -> assertEquals(2, unpackedResultIds.size()),
                () -> assertTrue(packedResultIds.contains(assignSourcesByTarget.get("any"))),
                () -> assertTrue(unpackedResultIds.contains(assignSourcesByTarget.get("typed"))),
                () -> assertEquals(1, payloadVariantStoreIds.size()),
                () -> assertEquals(1, payloadIntStoreIds.size()),
                () -> assertTrue(packedResultIds.contains(payloadVariantStoreIds.getFirst())),
                () -> assertTrue(unpackedResultIds.contains(payloadIntStoreIds.getFirst()))
        );
    }

    @Test
    void runKeepsDirectLocalPropertyAndReturnRoutesInstructionFreeWhenNoVariantBoundaryExists() throws Exception {
        var prepared = prepareContext(
                "body_insn_direct_routes.gd",
                """
                        class_name BodyInsnDirectRoutes
                        extends RefCounted
                        
                        var payload_int: int
                        
                        func ping(seed: int) -> int:
                            var copy: int = seed
                            payload_int = copy
                            return copy
                        """,
                Map.of("BodyInsnDirectRoutes", "RuntimeBodyInsnDirectRoutes"),
                true
        );
        var pingContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnDirectRoutes",
                "ping"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var instructions = allInstructions(pingContext.targetFunction());
        var returnInsn = requireOnlyReturnInsn(pingContext.targetFunction());

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertEquals(0, countInstructions(instructions, PackVariantInsn.class)),
                () -> assertEquals(0, countInstructions(instructions, UnpackVariantInsn.class)),
                () -> assertNotNull(assignSourcesByTarget(instructions).get("copy")),
                () -> assertEquals(1, storeValueIdsForProperty(instructions, "payload_int").size()),
                () -> assertNotNull(LirSlot.useId(returnInsn.returnValue()))
        );
    }

    @Test
    void runMaterializesVariantBoundariesForFixedCallsAndVarargTailArguments() throws Exception {
        var prepared = prepareContext(
                "body_insn_call_variant_boundary.gd",
                """
                        class_name BodyInsnCallVariantBoundary
                        extends RefCounted
                        
                        func take_i(value: int) -> int:
                            return value
                        
                        func take_any(value: Variant) -> Variant:
                            return value
                        
                        func call_concrete(box: Variant) -> int:
                            return take_i(box)
                        
                        func call_variant(seed: int) -> Variant:
                            return take_any(seed)
                        
                        func call_vararg(seed: int) -> void:
                            print(seed)
                        
                        func call_vararg_variant(box: Variant) -> void:
                            print(box)
                        """,
                Map.of("BodyInsnCallVariantBoundary", "RuntimeBodyInsnCallVariantBoundary"),
                true
        );
        var callConcreteContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnCallVariantBoundary",
                "call_concrete"
        );
        var callVariantContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnCallVariantBoundary",
                "call_variant"
        );
        var callVarargContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnCallVariantBoundary",
                "call_vararg"
        );
        var callVarargVariantContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnCallVariantBoundary",
                "call_vararg_variant"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var concreteInstructions = allInstructions(callConcreteContext.targetFunction());
        var variantInstructions = allInstructions(callVariantContext.targetFunction());
        var varargInstructions = allInstructions(callVarargContext.targetFunction());
        var varargVariantInstructions = allInstructions(callVarargVariantContext.targetFunction());

        var callConcreteInsn = requireOnlyInstruction(callConcreteContext.targetFunction(), CallMethodInsn.class, typedInstruction -> (CallMethodInsn<Lir>) typedInstruction);
        var callVariantInsn = requireOnlyInstruction(callVariantContext.targetFunction(), CallMethodInsn.class, typedInstruction -> (CallMethodInsn<Lir>) typedInstruction);
        var callVarargInsn = requireOnlyInstruction(callVarargContext.targetFunction(), CallGlobalInsn.class, typedInstruction -> (CallGlobalInsn<Lir>) typedInstruction);
        var callVarargVariantInsn = requireOnlyInstruction(callVarargVariantContext.targetFunction(), CallGlobalInsn.class, typedInstruction -> (CallGlobalInsn<Lir>) typedInstruction);

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertEquals(0, countInstructions(concreteInstructions, PackVariantInsn.class)),
                () -> assertEquals(1, countInstructions(concreteInstructions, UnpackVariantInsn.class)),
                () -> assertTrue(unpackResultIds(concreteInstructions).contains(onlyVariableOperandId(callConcreteInsn.args()))),
                () -> assertEquals(1, countInstructions(variantInstructions, PackVariantInsn.class)),
                () -> assertEquals(0, countInstructions(variantInstructions, UnpackVariantInsn.class)),
                () -> assertTrue(packResultIds(variantInstructions).contains(onlyVariableOperandId(callVariantInsn.args()))),
                () -> assertNull(LirInstructionOps.resultId(callVarargInsn)),
                () -> assertEquals(1, countInstructions(varargInstructions, PackVariantInsn.class)),
                () -> assertEquals(0, countInstructions(varargInstructions, UnpackVariantInsn.class)),
                () -> assertTrue(packResultIds(varargInstructions).contains(onlyVariableOperandId(callVarargInsn.args()))),
                () -> assertFalse(callVarargContext.targetFunction().getVariables().containsKey("cfg_tmp_v1")),
                () -> assertNull(LirInstructionOps.resultId(callVarargVariantInsn)),
                () -> assertEquals(0, countInstructions(varargVariantInstructions, PackVariantInsn.class)),
                () -> assertEquals(0, countInstructions(varargVariantInstructions, UnpackVariantInsn.class)),
                () -> assertNotNull(onlyVariableOperandId(callVarargVariantInsn.args())),
                () -> assertFalse(callVarargVariantContext.targetFunction().getVariables().containsKey("cfg_tmp_v1"))
        );
    }

    @Test
    void runLowersStringFamilyLocalInitializersThroughConstructBuiltinInsn() throws Exception {
        var prepared = prepareContext(
                "body_insn_string_family_local_init.gd",
                """
                        class_name BodyInsnStringFamilyLocalInit
                        extends RefCounted
                        
                        func ping(text: String) -> StringName:
                            var from_text: StringName = text
                            var from_literal: StringName = "line\\nbreak"
                            var direct_name: StringName = &"ready"
                            return from_text
                        """,
                Map.of("BodyInsnStringFamilyLocalInit", "RuntimeBodyInsnStringFamilyLocalInit"),
                true
        );
        var pingContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnStringFamilyLocalInit",
                "ping"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var function = pingContext.targetFunction();
        var instructions = allInstructions(function);
        var constructors = constructBuiltinInsns(instructions);
        var literalString = requireOnlyInstruction(function, LiteralStringInsn.class, typedInstruction -> (LiteralStringInsn<Lir>) typedInstruction);
        var literalStringName = requireOnlyInstruction(function, LiteralStringNameInsn.class, typedInstruction -> (LiteralStringNameInsn<Lir>) typedInstruction);
        var assignSources = assignSourcesByTarget(instructions);
        var firstConstructorArg = onlyVariableOperandId(constructors.getFirst().args());
        var secondConstructorArg = onlyVariableOperandId(constructors.getLast().args());

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertEquals(2, constructors.size()),
                () -> assertEquals(GdStringType.STRING, requireVariableType(function, firstConstructorArg)),
                () -> assertEquals(LirInstructionOps.resultId(literalString), secondConstructorArg),
                () -> assertEquals("line\nbreak", literalString.value()),
                () -> assertEquals("ready", literalStringName.value()),
                () -> assertEquals(LirInstructionOps.resultId(constructors.getFirst()), assignSources.get("from_text")),
                () -> assertEquals(LirInstructionOps.resultId(constructors.getLast()), assignSources.get("from_literal")),
                () -> assertEquals(LirInstructionOps.resultId(literalStringName), assignSources.get("direct_name")),
                () -> assertEquals(GdStringNameType.STRING_NAME, requireVariableType(function, LirInstructionOps.resultId(constructors.getFirst()))),
                () -> assertEquals(GdStringNameType.STRING_NAME, requireVariableType(function, LirInstructionOps.resultId(constructors.getLast()))),
                () -> assertEquals(0, countInstructions(instructions, CallIntrinsicInsn.class)),
                () -> assertEquals(0, countInstructions(instructions, PackVariantInsn.class)),
                () -> assertEquals(0, countInstructions(instructions, UnpackVariantInsn.class))
        );
    }

    @Test
    void runLowersStringFamilyAssignmentsAndPropertyStoresThroughConstructBuiltinInsn() throws Exception {
        var prepared = prepareContext(
                "body_insn_string_family_assignment.gd",
                """
                        class_name BodyInsnStringFamilyAssignment
                        extends RefCounted
                        
                        var prop_name: StringName = &""
                        var prop_text: String = ""
                        
                        func ping(text: String, name: StringName) -> void:
                            var local_name: StringName = &""
                            var local_text: String = ""
                            local_name = text
                            local_text = name
                            prop_name = text
                            prop_text = name
                        """,
                Map.of("BodyInsnStringFamilyAssignment", "RuntimeBodyInsnStringFamilyAssignment"),
                true
        );
        var pingContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnStringFamilyAssignment",
                "ping"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var function = pingContext.targetFunction();
        var instructions = allInstructions(function);
        var constructors = constructBuiltinInsns(instructions);
        var assignSources = assignSourcesByTarget(instructions);
        var propNameStores = storeValueIdsForProperty(instructions, "prop_name");
        var propTextStores = storeValueIdsForProperty(instructions, "prop_text");
        var constructorResultIds = constructors.stream()
                .map(LirInstructionOps::resultId)
                .toList();
        var constructorArgs = constructors.stream()
                .map(insn -> onlyVariableOperandId(insn.args()))
                .toList();
        var constructorArgTypes = constructorArgs.stream()
                .map(arg -> requireVariableType(function, arg))
                .toList();

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertEquals(4, constructors.size()),
                () -> assertEquals(
                        List.of(
                                GdStringType.STRING,
                                GdStringNameType.STRING_NAME,
                                GdStringType.STRING,
                                GdStringNameType.STRING_NAME
                        ),
                        constructorArgTypes
                ),
                () -> assertTrue(constructorResultIds.contains(assignSources.get("local_name"))),
                () -> assertTrue(constructorResultIds.contains(assignSources.get("local_text"))),
                () -> assertEquals(1, propNameStores.size()),
                () -> assertEquals(1, propTextStores.size()),
                () -> assertTrue(constructorResultIds.contains(propNameStores.getFirst())),
                () -> assertTrue(constructorResultIds.contains(propTextStores.getFirst())),
                () -> assertEquals(GdStringNameType.STRING_NAME, requireVariableType(function, propNameStores.getFirst())),
                () -> assertEquals(GdStringType.STRING, requireVariableType(function, propTextStores.getFirst())),
                () -> assertEquals(0, countInstructions(instructions, CallIntrinsicInsn.class)),
                () -> assertEquals(0, countInstructions(instructions, PackVariantInsn.class)),
                () -> assertEquals(0, countInstructions(instructions, UnpackVariantInsn.class))
        );
    }

    @Test
    void runLowersStringFamilyCallArgumentsThroughConstructBuiltinInsn() throws Exception {
        var prepared = prepareContext(
                "body_insn_string_family_call_args.gd",
                """
                        class_name BodyInsnStringFamilyCallArgs
                        extends RefCounted
                        
                        func take_name(value: StringName) -> StringName:
                            return value
                        
                        func take_text(value: String) -> String:
                            return value
                        
                        func from_text(text: String) -> StringName:
                            return take_name(text)
                        
                        func from_name(name: StringName) -> String:
                            return take_text(name)
                        
                        func from_literal() -> StringName:
                            return take_name("call\\nname")
                        
                        func from_direct_literal() -> StringName:
                            return take_name(&"call_name")
                        """,
                Map.of("BodyInsnStringFamilyCallArgs", "RuntimeBodyInsnStringFamilyCallArgs"),
                true
        );
        var fromTextContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnStringFamilyCallArgs",
                "from_text"
        );
        var fromNameContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnStringFamilyCallArgs",
                "from_name"
        );
        var fromLiteralContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnStringFamilyCallArgs",
                "from_literal"
        );
        var fromDirectLiteralContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnStringFamilyCallArgs",
                "from_direct_literal"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var fromTextInstructions = allInstructions(fromTextContext.targetFunction());
        var fromNameInstructions = allInstructions(fromNameContext.targetFunction());
        var fromLiteralInstructions = allInstructions(fromLiteralContext.targetFunction());
        var fromDirectLiteralInstructions = allInstructions(fromDirectLiteralContext.targetFunction());

        var textConstructor = requireOnlyInstruction(fromTextContext.targetFunction(), ConstructBuiltinInsn.class, typedInstruction -> (ConstructBuiltinInsn<Lir>) typedInstruction);
        var nameConstructor = requireOnlyInstruction(fromNameContext.targetFunction(), ConstructBuiltinInsn.class, typedInstruction -> (ConstructBuiltinInsn<Lir>) typedInstruction);
        var literalConstructor = requireOnlyInstruction(fromLiteralContext.targetFunction(), ConstructBuiltinInsn.class, typedInstruction -> (ConstructBuiltinInsn<Lir>) typedInstruction);
        var textCall = requireOnlyInstruction(fromTextContext.targetFunction(), CallMethodInsn.class, typedInstruction -> (CallMethodInsn<Lir>) typedInstruction);
        var nameCall = requireOnlyInstruction(fromNameContext.targetFunction(), CallMethodInsn.class, typedInstruction -> (CallMethodInsn<Lir>) typedInstruction);
        var literalCall = requireOnlyInstruction(fromLiteralContext.targetFunction(), CallMethodInsn.class, typedInstruction -> (CallMethodInsn<Lir>) typedInstruction);
        var directLiteralCall = requireOnlyInstruction(fromDirectLiteralContext.targetFunction(), CallMethodInsn.class, typedInstruction -> (CallMethodInsn<Lir>) typedInstruction);
        var literalString = requireOnlyInstruction(fromLiteralContext.targetFunction(), LiteralStringInsn.class, typedInstruction -> (LiteralStringInsn<Lir>) typedInstruction);
        var literalStringName = requireOnlyInstruction(fromDirectLiteralContext.targetFunction(), LiteralStringNameInsn.class, typedInstruction -> (LiteralStringNameInsn<Lir>) typedInstruction);

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertEquals(
                        GdStringType.STRING,
                        requireVariableType(fromTextContext.targetFunction(), onlyVariableOperandId(textConstructor.args()))
                ),
                () -> assertEquals(
                        GdStringNameType.STRING_NAME,
                        requireVariableType(fromNameContext.targetFunction(), onlyVariableOperandId(nameConstructor.args()))
                ),
                () -> assertEquals(LirInstructionOps.resultId(literalString), onlyVariableOperandId(literalConstructor.args())),
                () -> assertEquals(LirInstructionOps.resultId(textConstructor), onlyVariableOperandId(textCall.args())),
                () -> assertEquals(LirInstructionOps.resultId(nameConstructor), onlyVariableOperandId(nameCall.args())),
                () -> assertEquals(LirInstructionOps.resultId(literalConstructor), onlyVariableOperandId(literalCall.args())),
                () -> assertEquals(LirInstructionOps.resultId(literalStringName), onlyVariableOperandId(directLiteralCall.args())),
                () -> assertEquals("call\nname", literalString.value()),
                () -> assertEquals("call_name", literalStringName.value()),
                () -> assertEquals(
                        GdStringNameType.STRING_NAME,
                        requireVariableType(fromTextContext.targetFunction(), LirInstructionOps.resultId(textConstructor))
                ),
                () -> assertEquals(GdStringType.STRING, requireVariableType(fromNameContext.targetFunction(), LirInstructionOps.resultId(nameConstructor))),
                () -> assertEquals(
                        GdStringNameType.STRING_NAME,
                        requireVariableType(fromLiteralContext.targetFunction(), LirInstructionOps.resultId(literalConstructor))
                ),
                () -> assertEquals(0, countInstructions(fromDirectLiteralInstructions, ConstructBuiltinInsn.class)),
                () -> assertEquals(0, countInstructions(fromTextInstructions, CallIntrinsicInsn.class)),
                () -> assertEquals(0, countInstructions(fromNameInstructions, CallIntrinsicInsn.class)),
                () -> assertEquals(0, countInstructions(fromLiteralInstructions, PackVariantInsn.class)),
                () -> assertEquals(0, countInstructions(fromDirectLiteralInstructions, PackVariantInsn.class)),
                () -> assertEquals(0, countInstructions(fromLiteralInstructions, UnpackVariantInsn.class)),
                () -> assertEquals(0, countInstructions(fromDirectLiteralInstructions, UnpackVariantInsn.class))
        );
    }

    @Test
    void runMaterializesObjectSubclassCallArgumentsThroughUpcastTemp() throws Exception {
        var prepared = prepareContext(
                "body_insn_call_object_upcast.gd",
                """
                        class_name BodyInsnCallObjectUpcast
                        extends Node
                        
                        class Token extends RefCounted:
                            var count: int = 0
                        
                            func bump() -> int:
                                count += 1
                                return count
                        
                        class SpecialToken extends Token:
                            pass
                        
                        func take_token(value: Token) -> void:
                            pass
                        
                        func make_callable_from_subclass(token: Token) -> Callable:
                            return Callable(token, &"bump")
                        
                        func add_sprite(sprite: Sprite2D) -> void:
                            add_child(sprite)
                        
                        func pass_special(special: SpecialToken) -> void:
                            take_token(special)
                        """,
                Map.of("BodyInsnCallObjectUpcast", "RuntimeBodyInsnCallObjectUpcast"),
                true
        );
        var callableContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnCallObjectUpcast",
                "make_callable_from_subclass"
        );
        var methodContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnCallObjectUpcast",
                "add_sprite"
        );
        var customAncestorContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnCallObjectUpcast",
                "pass_special"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var callableFunction = callableContext.targetFunction();
        var methodFunction = methodContext.targetFunction();
        var customAncestorFunction = customAncestorContext.targetFunction();
        var callableUpcastTemps = boundaryUpcastTempIds(callableFunction);
        var methodUpcastTemps = boundaryUpcastTempIds(methodFunction);
        var customAncestorUpcastTemps = boundaryUpcastTempIds(customAncestorFunction);
        var callableAssignSources = assignSourcesByTarget(allInstructions(callableFunction));
        var methodAssignSources = assignSourcesByTarget(allInstructions(methodFunction));
        var customAncestorAssignSources = assignSourcesByTarget(allInstructions(customAncestorFunction));
        var constructInsn = requireOnlyInstruction(callableFunction, ConstructBuiltinInsn.class, typedInstruction -> (ConstructBuiltinInsn<Lir>) typedInstruction);
        var addChildInsn = requireOnlyInstruction(methodFunction, CallMethodInsn.class, typedInstruction -> (CallMethodInsn<Lir>) typedInstruction);
        var takeTokenInsn = requireOnlyInstruction(customAncestorFunction, CallMethodInsn.class, typedInstruction -> (CallMethodInsn<Lir>) typedInstruction);

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                // builtin constructor route: Callable(token, &"bump") with custom Token extends RefCounted.
                () -> assertEquals(1, callableUpcastTemps.size()),
                () -> assertTrue(callableUpcastTemps.getFirst().startsWith("cfg_boundary_call_fixed_0_upcast_")),
                () -> assertTrue(
                        requireVariableType(callableFunction, callableAssignSources.get(callableUpcastTemps.getFirst()))
                                .getTypeName()
                                .endsWith("__sub__Token")
                ),
                () -> assertEquals(GdObjectType.OBJECT, requireVariableType(callableFunction, callableUpcastTemps.getFirst())),
                () -> assertEquals(2, constructInsn.args().size()),
                () -> assertEquals(
                        callableUpcastTemps.getFirst(),
                        assertInstanceOf(LirSlot.class, constructInsn.args().getFirst()).id()
                ),
                // engine method route: add_child(sprite) upcasts Sprite2D to the Node parameter.
                () -> assertEquals(1, methodUpcastTemps.size()),
                () -> assertTrue(methodUpcastTemps.getFirst().startsWith("cfg_boundary_call_fixed_0_upcast_")),
                () -> assertEquals(
                        new GdObjectType("Sprite2D"),
                        requireVariableType(methodFunction, methodAssignSources.get(methodUpcastTemps.getFirst()))
                ),
                () -> assertEquals(new GdObjectType("Node"), requireVariableType(methodFunction, methodUpcastTemps.getFirst())),
                () -> assertEquals(
                        methodUpcastTemps.getFirst(),
                        assertInstanceOf(LirSlot.class, addChildInsn.args().getFirst()).id()
                ),
                // GDCC custom ancestor route: take_token(special) upcasts SpecialToken to the
                // custom Token parameter.
                () -> assertEquals(1, customAncestorUpcastTemps.size()),
                () -> assertTrue(
                        requireVariableType(
                                customAncestorFunction,
                                customAncestorAssignSources.get(customAncestorUpcastTemps.getFirst())
                        ).getTypeName().endsWith("__sub__SpecialToken")
                ),
                () -> assertTrue(
                        requireVariableType(customAncestorFunction, customAncestorUpcastTemps.getFirst())
                                .getTypeName()
                                .endsWith("__sub__Token")
                ),
                () -> assertEquals(
                        customAncestorUpcastTemps.getFirst(),
                        assertInstanceOf(LirSlot.class, takeTokenInsn.args().getFirst()).id()
                )
        );
    }

    @Test
    void runKeepsExactObjectCallArgumentsOnDirectSlots() throws Exception {
        var prepared = prepareContext(
                "body_insn_call_object_exact.gd",
                """
                        class_name BodyInsnCallObjectExact
                        extends RefCounted
                        
                        func make_callable_from_exact(obj: Object) -> Callable:
                            return Callable(obj, &"ping")
                        """,
                Map.of("BodyInsnCallObjectExact", "RuntimeBodyInsnCallObjectExact"),
                true
        );
        var callableContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnCallObjectExact",
                "make_callable_from_exact"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var function = callableContext.targetFunction();
        var constructInsn = requireOnlyInstruction(function, ConstructBuiltinInsn.class, typedInstruction -> (ConstructBuiltinInsn<Lir>) typedInstruction);

        // Same-type Object argument stays ALLOW_DIRECT: no boundary temp of any kind, and the
        // constructor consumes the argument's already-materialized slot (zero-overhead anchor).
        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertTrue(boundaryUpcastTempIds(function).isEmpty()),
                () -> assertTrue(
                        function.getVariables().keySet().stream().noneMatch(id -> id.startsWith("cfg_boundary_"))
                ),
                () -> assertEquals(2, constructInsn.args().size()),
                () -> assertEquals(
                        GdObjectType.OBJECT,
                        requireVariableType(
                                function,
                                assertInstanceOf(LirSlot.class, constructInsn.args().getFirst()).id()
                        )
                )
        );
    }

    @Test
    void runKeepsNonObjectCallArgumentBoundariesOnExistingPaths() throws Exception {
        var prepared = prepareContext(
                "body_insn_call_non_object_boundary.gd",
                """
                        class_name BodyInsnCallNonObjectBoundary
                        extends RefCounted
                        
                        func take_name(value: StringName) -> StringName:
                            return value
                        
                        func take_ratio(value: float) -> float:
                            return value
                        
                        func take_any(value: Variant) -> Variant:
                            return value
                        
                        func take_obj(value: Object) -> void:
                            pass
                        
                        func regression_boundaries(text: String, seed: int, sprite: Sprite2D, box: Variant) -> float:
                            take_name(text)
                            take_any(sprite)
                            take_obj(box)
                            take_obj(null)
                            return take_ratio(seed)
                        """,
                Map.of("BodyInsnCallNonObjectBoundary", "RuntimeBodyInsnCallNonObjectBoundary"),
                true
        );
        var regressionContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnCallNonObjectBoundary",
                "regression_boundaries"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var function = regressionContext.targetFunction();
        var instructions = allInstructions(function);
        var constructorInsn = requireOnlyInstruction(function, ConstructBuiltinInsn.class, typedInstruction -> (ConstructBuiltinInsn<Lir>) typedInstruction);
        var intrinsicInsn = requireOnlyInstruction(function, CallIntrinsicInsn.class, typedInstruction -> (CallIntrinsicInsn<Lir>) typedInstruction);
        var packInsn = requireOnlyInstruction(function, PackVariantInsn.class, typedInstruction -> (PackVariantInsn<Lir>) typedInstruction);
        var unpackInsn = requireOnlyInstruction(function, UnpackVariantInsn.class, typedInstruction -> (UnpackVariantInsn<Lir>) typedInstruction);
        var nullObjectInsn = requireOnlyInstruction(function, LiteralNullInsn.class, typedInstruction -> (LiteralNullInsn<Lir>) typedInstruction);
        var callArgumentIds = instructions.stream()
                .filter(CallMethodInsn.class::isInstance)
                .map(typedInstruction -> (CallMethodInsn<Lir>) typedInstruction)
                .flatMap(insn -> insn.args().stream())
                .map(operand -> assertInstanceOf(LirSlot.class, operand).id())
                .toList();

        // Regression sampling: String -> StringName constructor, int -> float intrinsic cast,
        // object -> Variant pack, Variant -> Object unpack and null -> Object literal must all
        // stay on their existing decisions, untouched by the upcast shape.
        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertTrue(boundaryUpcastTempIds(function).isEmpty()),
                () -> assertEquals(GdStringType.STRING, requireVariableType(function, onlyVariableOperandId(constructorInsn.args()))),
                () -> assertEquals(GdStringNameType.STRING_NAME, requireVariableType(function, LirInstructionOps.resultId(constructorInsn))),
                () -> assertTrue(callArgumentIds.contains(LirInstructionOps.resultId(constructorInsn))),
                () -> assertTrue(callArgumentIds.contains(LirInstructionOps.resultId(intrinsicInsn))),
                () -> assertTrue(callArgumentIds.contains(LirInstructionOps.resultId(packInsn))),
                () -> assertTrue(callArgumentIds.contains(LirInstructionOps.resultId(unpackInsn))),
                () -> assertEquals(GdObjectType.OBJECT, requireVariableType(function, LirInstructionOps.resultId(unpackInsn))),
                () -> assertTrue(callArgumentIds.contains(LirInstructionOps.resultId(nullObjectInsn))),
                () -> assertEquals(GdObjectType.OBJECT, requireVariableType(function, LirInstructionOps.resultId(nullObjectInsn))),
                () -> assertEquals(1, countInstructions(instructions, UnpackVariantInsn.class)),
                () -> assertEquals(1, countInstructions(instructions, LiteralNullInsn.class))
        );
    }

    @Test
    void runLowersStringFamilyReturnSlotsThroughConstructBuiltinInsn() throws Exception {
        var prepared = prepareContext(
                "body_insn_string_family_return.gd",
                """
                        class_name BodyInsnStringFamilyReturn
                        extends RefCounted
                        
                        func ret_name(text: String) -> StringName:
                            return text
                        
                        func ret_text(name: StringName) -> String:
                            return name
                        
                        func ret_name_literal() -> StringName:
                            return "return\\nvalue"
                        
                        func ret_name_direct_literal() -> StringName:
                            return &"return_name"
                        """,
                Map.of("BodyInsnStringFamilyReturn", "RuntimeBodyInsnStringFamilyReturn"),
                true
        );
        var retNameContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnStringFamilyReturn",
                "ret_name"
        );
        var retTextContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnStringFamilyReturn",
                "ret_text"
        );
        var retNameLiteralContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnStringFamilyReturn",
                "ret_name_literal"
        );
        var retNameDirectLiteralContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnStringFamilyReturn",
                "ret_name_direct_literal"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var retNameConstructor = requireOnlyInstruction(retNameContext.targetFunction(), ConstructBuiltinInsn.class, typedInstruction -> (ConstructBuiltinInsn<Lir>) typedInstruction);
        var retTextConstructor = requireOnlyInstruction(retTextContext.targetFunction(), ConstructBuiltinInsn.class, typedInstruction -> (ConstructBuiltinInsn<Lir>) typedInstruction);
        var retNameLiteralConstructor = requireOnlyInstruction(retNameLiteralContext.targetFunction(), ConstructBuiltinInsn.class, typedInstruction -> (ConstructBuiltinInsn<Lir>) typedInstruction);
        var retNameReturn = requireOnlyReturnInsn(retNameContext.targetFunction());
        var retTextReturn = requireOnlyReturnInsn(retTextContext.targetFunction());
        var retNameLiteralReturn = requireOnlyReturnInsn(retNameLiteralContext.targetFunction());
        var retNameDirectLiteralReturn = requireOnlyReturnInsn(retNameDirectLiteralContext.targetFunction());
        var literalString = requireOnlyInstruction(retNameLiteralContext.targetFunction(), LiteralStringInsn.class, typedInstruction -> (LiteralStringInsn<Lir>) typedInstruction);
        var literalStringName = requireOnlyInstruction(retNameDirectLiteralContext.targetFunction(), LiteralStringNameInsn.class, typedInstruction -> (LiteralStringNameInsn<Lir>) typedInstruction);

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertEquals(
                        GdStringType.STRING,
                        requireVariableType(retNameContext.targetFunction(), onlyVariableOperandId(retNameConstructor.args()))
                ),
                () -> assertEquals(
                        GdStringNameType.STRING_NAME,
                        requireVariableType(retTextContext.targetFunction(), onlyVariableOperandId(retTextConstructor.args()))
                ),
                () -> assertEquals(LirInstructionOps.resultId(literalString), onlyVariableOperandId(retNameLiteralConstructor.args())),
                () -> assertEquals(LirInstructionOps.resultId(retNameConstructor), LirSlot.useId(retNameReturn.returnValue())),
                () -> assertEquals(LirInstructionOps.resultId(retTextConstructor), LirSlot.useId(retTextReturn.returnValue())),
                () -> assertEquals(LirInstructionOps.resultId(retNameLiteralConstructor), LirSlot.useId(retNameLiteralReturn.returnValue())),
                () -> assertEquals(LirInstructionOps.resultId(literalStringName), LirSlot.useId(retNameDirectLiteralReturn.returnValue())),
                () -> assertEquals("return\nvalue", literalString.value()),
                () -> assertEquals("return_name", literalStringName.value()),
                () -> assertEquals(
                        0,
                        countInstructions(allInstructions(retNameDirectLiteralContext.targetFunction()), ConstructBuiltinInsn.class)
                ),
                () -> assertEquals(0, countInstructions(allInstructions(retNameContext.targetFunction()), PackVariantInsn.class)),
                () -> assertEquals(0, countInstructions(allInstructions(retTextContext.targetFunction()), UnpackVariantInsn.class))
        );
    }

    @Test
    void runLowersStringFamilyPropertyInitializersThroughConstructBuiltinInsn() throws Exception {
        var prepared = prepareContext(
                "body_insn_string_family_property_init.gd",
                """
                        class_name BodyInsnStringFamilyPropertyInit
                        extends RefCounted
                        
                        var name_from_text: StringName = "field\\nname"
                        var name_direct: StringName = &"field_name"
                        var text_from_name: String = &"field_text"
                        
                        func ping() -> int:
                            return 1
                        """,
                Map.of("BodyInsnStringFamilyPropertyInit", "RuntimeBodyInsnStringFamilyPropertyInit"),
                true
        );
        var nameFromTextContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.PROPERTY_INIT,
                "RuntimeBodyInsnStringFamilyPropertyInit",
                "_field_init_name_from_text"
        );
        var nameDirectContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.PROPERTY_INIT,
                "RuntimeBodyInsnStringFamilyPropertyInit",
                "_field_init_name_direct"
        );
        var textFromNameContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.PROPERTY_INIT,
                "RuntimeBodyInsnStringFamilyPropertyInit",
                "_field_init_text_from_name"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var nameFromTextConstructor = requireOnlyInstruction(
                nameFromTextContext.targetFunction(),
                ConstructBuiltinInsn.class, typedInstruction -> (ConstructBuiltinInsn<Lir>) typedInstruction
        );
        var textFromNameConstructor = requireOnlyInstruction(
                textFromNameContext.targetFunction(),
                ConstructBuiltinInsn.class, typedInstruction -> (ConstructBuiltinInsn<Lir>) typedInstruction
        );
        var nameFromTextLiteral = requireOnlyInstruction(nameFromTextContext.targetFunction(), LiteralStringInsn.class, typedInstruction -> (LiteralStringInsn<Lir>) typedInstruction);
        var nameDirectLiteral = requireOnlyInstruction(nameDirectContext.targetFunction(), LiteralStringNameInsn.class, typedInstruction -> (LiteralStringNameInsn<Lir>) typedInstruction);
        var textFromNameLiteral = requireOnlyInstruction(textFromNameContext.targetFunction(), LiteralStringNameInsn.class, typedInstruction -> (LiteralStringNameInsn<Lir>) typedInstruction);
        var nameFromTextReturn = requireOnlyReturnInsn(nameFromTextContext.targetFunction());
        var nameDirectReturn = requireOnlyReturnInsn(nameDirectContext.targetFunction());
        var textFromNameReturn = requireOnlyReturnInsn(textFromNameContext.targetFunction());

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertEquals(LirInstructionOps.resultId(nameFromTextLiteral), onlyVariableOperandId(nameFromTextConstructor.args())),
                () -> assertEquals(LirInstructionOps.resultId(textFromNameLiteral), onlyVariableOperandId(textFromNameConstructor.args())),
                () -> assertEquals(LirInstructionOps.resultId(nameFromTextConstructor), LirSlot.useId(nameFromTextReturn.returnValue())),
                () -> assertEquals(LirInstructionOps.resultId(nameDirectLiteral), LirSlot.useId(nameDirectReturn.returnValue())),
                () -> assertEquals(LirInstructionOps.resultId(textFromNameConstructor), LirSlot.useId(textFromNameReturn.returnValue())),
                () -> assertEquals("field\nname", nameFromTextLiteral.value()),
                () -> assertEquals("field_name", nameDirectLiteral.value()),
                () -> assertEquals("field_text", textFromNameLiteral.value()),
                () -> assertEquals(
                        GdStringNameType.STRING_NAME,
                        requireVariableType(nameFromTextContext.targetFunction(), LirInstructionOps.resultId(nameFromTextConstructor))
                ),
                () -> assertEquals(
                        GdStringType.STRING,
                        requireVariableType(textFromNameContext.targetFunction(), LirInstructionOps.resultId(textFromNameConstructor))
                ),
                () -> assertEquals(0, countInstructions(allInstructions(nameDirectContext.targetFunction()), ConstructBuiltinInsn.class)),
                () -> assertEquals(0, countInstructions(allInstructions(nameFromTextContext.targetFunction()), PackVariantInsn.class)),
                () -> assertEquals(0, countInstructions(allInstructions(textFromNameContext.targetFunction()), UnpackVariantInsn.class))
        );
    }

    @Test
    void runMaterializesPrimitiveCastBoundariesForAssignmentsCallsAndReturns() throws Exception {
        var prepared = prepareContext(
                "body_insn_primitive_cast_boundary.gd",
                """
                        class_name BodyInsnPrimitiveCastBoundary
                        extends RefCounted
                        
                        var ratio: float
                        
                        func take_float(value: float) -> float:
                            return value
                        
                        func assign(seed: int) -> void:
                            ratio = seed
                        
                        func call(seed: int) -> float:
                            return take_float(seed)
                        
                        func ret(seed: int) -> float:
                            return seed
                        """,
                Map.of("BodyInsnPrimitiveCastBoundary", "RuntimeBodyInsnPrimitiveCastBoundary"),
                true
        );
        var assignContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnPrimitiveCastBoundary",
                "assign"
        );
        var callContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnPrimitiveCastBoundary",
                "call"
        );
        var retContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnPrimitiveCastBoundary",
                "ret"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var assignInstructions = allInstructions(assignContext.targetFunction());
        var callInstructions = allInstructions(callContext.targetFunction());
        var retInstructions = allInstructions(retContext.targetFunction());
        var assignmentCast = requireOnlyInstruction(assignContext.targetFunction(), CallIntrinsicInsn.class, typedInstruction -> (CallIntrinsicInsn<Lir>) typedInstruction);
        var callCast = requireOnlyInstruction(callContext.targetFunction(), CallIntrinsicInsn.class, typedInstruction -> (CallIntrinsicInsn<Lir>) typedInstruction);
        var callInsn = requireOnlyInstruction(callContext.targetFunction(), CallMethodInsn.class, typedInstruction -> (CallMethodInsn<Lir>) typedInstruction);
        var returnCast = requireOnlyInstruction(retContext.targetFunction(), CallIntrinsicInsn.class, typedInstruction -> (CallIntrinsicInsn<Lir>) typedInstruction);
        var returnInsn = requireOnlyReturnInsn(retContext.targetFunction());

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertEquals("c_int_to_float", assignmentCast.intrinsicName()),
                () -> assertTrue(storeValueIdsForProperty(assignInstructions, "ratio").contains(LirInstructionOps.resultId(assignmentCast))),
                () -> assertEquals(GdFloatType.FLOAT, requireIntrinsicResultType(assignContext.targetFunction(), assignmentCast)),
                () -> assertEquals(
                        GdIntType.INT,
                        requireVariableType(
                                assignContext.targetFunction(),
                                onlyVariableOperandId(assignmentCast.args())
                        )
                ),
                () -> assertEquals("c_int_to_float", callCast.intrinsicName()),
                () -> assertEquals(LirInstructionOps.resultId(callCast), onlyVariableOperandId(callInsn.args())),
                () -> assertEquals(GdFloatType.FLOAT, requireIntrinsicResultType(callContext.targetFunction(), callCast)),
                () -> assertEquals(
                        GdIntType.INT,
                        requireVariableType(
                                callContext.targetFunction(),
                                onlyVariableOperandId(callCast.args())
                        )
                ),
                () -> assertEquals("c_int_to_float", returnCast.intrinsicName()),
                () -> assertEquals(LirInstructionOps.resultId(returnCast), LirSlot.useId(returnInsn.returnValue())),
                () -> assertEquals(GdFloatType.FLOAT, requireIntrinsicResultType(retContext.targetFunction(), returnCast)),
                () -> assertEquals(
                        GdIntType.INT,
                        requireVariableType(
                                retContext.targetFunction(),
                                onlyVariableOperandId(returnCast.args())
                        )
                ),
                () -> assertEquals(0, countInstructions(assignInstructions, PackVariantInsn.class)),
                () -> assertEquals(0, countInstructions(callInstructions, PackVariantInsn.class)),
                () -> assertEquals(0, countInstructions(retInstructions, PackVariantInsn.class))
        );
    }

    @Test
    void runMaterializesVectorIntrinsicCastBoundariesForLocalAssignmentsCallsAndReturns() throws Exception {
        var prepared = prepareContext(
                "body_insn_vector_intrinsic_cast_boundary.gd",
                """
                        class_name BodyInsnVectorIntrinsicCastBoundary
                        extends RefCounted
                        
                        var position: Vector3
                        
                        func take_vector(value: Vector3) -> Vector3:
                            return value
                        
                        func local(seed: Vector3i) -> Vector3:
                            var value: Vector3 = seed
                            return value
                        
                        func assign(seed: Vector3i) -> void:
                            position = seed
                        
                        func call(seed: Vector3i) -> Vector3:
                            return take_vector(seed)
                        
                        func ret(seed: Vector3i) -> Vector3:
                            return seed
                        """,
                Map.of("BodyInsnVectorIntrinsicCastBoundary", "RuntimeBodyInsnVectorIntrinsicCastBoundary"),
                true
        );
        var localContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnVectorIntrinsicCastBoundary",
                "local"
        );
        var assignContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnVectorIntrinsicCastBoundary",
                "assign"
        );
        var callContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnVectorIntrinsicCastBoundary",
                "call"
        );
        var retContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnVectorIntrinsicCastBoundary",
                "ret"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var localInstructions = allInstructions(localContext.targetFunction());
        var assignInstructions = allInstructions(assignContext.targetFunction());
        var callInstructions = allInstructions(callContext.targetFunction());
        var retInstructions = allInstructions(retContext.targetFunction());
        var localCast = requireOnlyInstruction(localContext.targetFunction(), CallIntrinsicInsn.class, typedInstruction -> (CallIntrinsicInsn<Lir>) typedInstruction);
        var assignmentCast = requireOnlyInstruction(assignContext.targetFunction(), CallIntrinsicInsn.class, typedInstruction -> (CallIntrinsicInsn<Lir>) typedInstruction);
        var callCast = requireOnlyInstruction(callContext.targetFunction(), CallIntrinsicInsn.class, typedInstruction -> (CallIntrinsicInsn<Lir>) typedInstruction);
        var callInsn = requireOnlyInstruction(callContext.targetFunction(), CallMethodInsn.class, typedInstruction -> (CallMethodInsn<Lir>) typedInstruction);
        var returnCast = requireOnlyInstruction(retContext.targetFunction(), CallIntrinsicInsn.class, typedInstruction -> (CallIntrinsicInsn<Lir>) typedInstruction);
        var returnInsn = requireOnlyReturnInsn(retContext.targetFunction());
        var localAssignSources = assignSourcesByTarget(localInstructions);

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertEquals("c_vector3i_to_vector3", localCast.intrinsicName()),
                () -> assertEquals(LirInstructionOps.resultId(localCast), localAssignSources.get("value")),
                () -> assertEquals(GdFloatVectorType.VECTOR3, requireIntrinsicResultType(localContext.targetFunction(), localCast)),
                () -> assertEquals(
                        GdIntVectorType.VECTOR3I,
                        requireVariableType(
                                localContext.targetFunction(),
                                onlyVariableOperandId(localCast.args())
                        )
                ),
                () -> assertEquals("c_vector3i_to_vector3", assignmentCast.intrinsicName()),
                () -> assertTrue(storeValueIdsForProperty(assignInstructions, "position").contains(LirInstructionOps.resultId(assignmentCast))),
                () -> assertEquals(GdFloatVectorType.VECTOR3, requireIntrinsicResultType(assignContext.targetFunction(), assignmentCast)),
                () -> assertEquals(
                        GdIntVectorType.VECTOR3I,
                        requireVariableType(
                                assignContext.targetFunction(),
                                onlyVariableOperandId(assignmentCast.args())
                        )
                ),
                () -> assertEquals("c_vector3i_to_vector3", callCast.intrinsicName()),
                () -> assertEquals(LirInstructionOps.resultId(callCast), onlyVariableOperandId(callInsn.args())),
                () -> assertEquals(GdFloatVectorType.VECTOR3, requireIntrinsicResultType(callContext.targetFunction(), callCast)),
                () -> assertEquals(
                        GdIntVectorType.VECTOR3I,
                        requireVariableType(
                                callContext.targetFunction(),
                                onlyVariableOperandId(callCast.args())
                        )
                ),
                () -> assertEquals("c_vector3i_to_vector3", returnCast.intrinsicName()),
                () -> assertEquals(LirInstructionOps.resultId(returnCast), LirSlot.useId(returnInsn.returnValue())),
                () -> assertEquals(GdFloatVectorType.VECTOR3, requireIntrinsicResultType(retContext.targetFunction(), returnCast)),
                () -> assertEquals(
                        GdIntVectorType.VECTOR3I,
                        requireVariableType(
                                retContext.targetFunction(),
                                onlyVariableOperandId(returnCast.args())
                        )
                ),
                () -> assertEquals(0, countInstructions(localInstructions, PackVariantInsn.class)),
                () -> assertEquals(0, countInstructions(assignInstructions, PackVariantInsn.class)),
                () -> assertEquals(0, countInstructions(callInstructions, PackVariantInsn.class)),
                () -> assertEquals(0, countInstructions(retInstructions, PackVariantInsn.class)),
                () -> assertEquals(0, countInstructions(localInstructions, UnpackVariantInsn.class)),
                () -> assertEquals(0, countInstructions(assignInstructions, UnpackVariantInsn.class)),
                () -> assertEquals(0, countInstructions(callInstructions, UnpackVariantInsn.class)),
                () -> assertEquals(0, countInstructions(retInstructions, UnpackVariantInsn.class))
        );
    }

    @Test
    void runConsumesDirectSlotReceiverPayloadWithoutCallingThroughCfgTempReceiver() throws Exception {
        var prepared = prepareContext(
                "body_insn_direct_slot_receiver_payload.gd",
                """
                        class_name BodyInsnDirectSlotReceiverPayload
                        extends RefCounted
                        
                        func ping(values: Array[int], seed: int) -> void:
                            values.push_back(seed)
                        """,
                Map.of(
                        "BodyInsnDirectSlotReceiverPayload",
                        "RuntimeBodyInsnDirectSlotReceiverPayload"
                ),
                true
        );
        var pingContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnDirectSlotReceiverPayload",
                "ping"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var instructions = allInstructions(pingContext.targetFunction());
        var callInsn = requireOnlyInstruction(pingContext.targetFunction(), CallMethodInsn.class, typedInstruction -> (CallMethodInsn<Lir>) typedInstruction);
        var packInsn = requireOnlyInstruction(pingContext.targetFunction(), PackVariantInsn.class, typedInstruction -> (PackVariantInsn<Lir>) typedInstruction);

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertEquals("push_back", callInsn.methodName()),
                () -> assertEquals("values", LirSlot.useId(callInsn.object())),
                () -> assertFalse(LirSlot.useId(callInsn.object()).startsWith("cfg_tmp_"), LirSlot.useId(callInsn.object())),
                () -> assertNull(LirInstructionOps.resultId(callInsn)),
                () -> assertEquals("cfg_tmp_v1", LirSlot.useId(packInsn.value())),
                () -> assertEquals(LirInstructionOps.resultId(packInsn), onlyVariableOperandId(callInsn.args())),
                () -> assertFalse(pingContext.targetFunction().getVariables().containsKey("cfg_tmp_v0")),
                () -> assertFalse(pingContext.targetFunction().getVariables().containsKey("cfg_tmp_v2")),
                () -> assertTrue(assignSourcesByTarget(instructions).values().stream().noneMatch("values"::equals)),
                () -> assertEquals(1, countInstructions(instructions, PackVariantInsn.class)),
                () -> assertEquals(0, countInstructions(instructions, UnpackVariantInsn.class))
        );
    }

    @Test
    void runKeepsDynamicConstLikeDirectSlotReceiverOnAliasSurface() throws Exception {
        var prepared = prepareContext(
                "body_insn_dynamic_const_like_direct_slot_receiver.gd",
                """
                        class_name BodyInsnDynamicConstLikeDirectSlotReceiver
                        extends RefCounted
                        
                        func ping(values) -> int:
                            return values.size()
                        """,
                Map.of(
                        "BodyInsnDynamicConstLikeDirectSlotReceiver",
                        "RuntimeBodyInsnDynamicConstLikeDirectSlotReceiver"
                ),
                true
        );
        var pingContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnDynamicConstLikeDirectSlotReceiver",
                "ping"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var instructions = allInstructions(pingContext.targetFunction());
        var callInsn = requireOnlyInstruction(pingContext.targetFunction(), CallMethodInsn.class, typedInstruction -> (CallMethodInsn<Lir>) typedInstruction);
        var unpackInsn = requireOnlyInstruction(pingContext.targetFunction(), UnpackVariantInsn.class, typedInstruction -> (UnpackVariantInsn<Lir>) typedInstruction);

        var copy = requireParameterCopies(pingContext, "values").get("values");
        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertEquals("size", callInsn.methodName()),
                () -> assertEquals(copy, LirSlot.useId(callInsn.object())),
                () -> assertFalse(LirSlot.useId(callInsn.object()).startsWith("cfg_tmp_"), LirSlot.useId(callInsn.object())),
                () -> assertFalse(pingContext.targetFunction().getVariables().containsKey("cfg_tmp_v0")),
                () -> assertEquals(1, instructions.stream().filter(insn -> copy.equals(LirInstructionOps.resultId(insn))).count()),
                () -> assertFalse(instructions.stream().anyMatch(insn -> insn instanceof AssignInsn(_, var source)
                        && copy.equals(LirSlot.useId(source)))),
                () -> assertEquals(LirInstructionOps.resultId(callInsn), LirSlot.useId(unpackInsn.variant())),
                () -> assertEquals(0, countInstructions(instructions, CallGlobalInsn.class)),
                () -> assertEquals(0, countInstructions(instructions, GoIfInsn.class)),
                () -> assertEquals(0, countInstructions(instructions, StorePropertyInsn.class))
        );
    }

    @Test
    void runFallsBackToSnapshotReceiverWhenArgumentContainsNestedCall() throws Exception {
        var prepared = prepareContext(
                "body_insn_receiver_snapshot_fallback.gd",
                """
                        class_name BodyInsnReceiverSnapshotFallback
                        extends RefCounted
                        
                        func helper(value: int) -> int:
                            return value + 1
                        
                        func ping(values: Array[int], seed: int) -> void:
                            values.push_back(helper(seed))
                        """,
                Map.of(
                        "BodyInsnReceiverSnapshotFallback",
                        "RuntimeBodyInsnReceiverSnapshotFallback"
                ),
                true
        );
        var pingContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnReceiverSnapshotFallback",
                "ping"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var instructions = allInstructions(pingContext.targetFunction());
        var callMethodInstructions = instructions.stream()
                .filter(CallMethodInsn.class::isInstance)
                .map(typedInstruction -> (CallMethodInsn<Lir>) typedInstruction)
                .toList();
        var helperInsn = callMethodInstructions.stream()
                .filter(insn -> insn.methodName().equals("helper"))
                .findFirst()
                .orElseThrow(() -> new AssertionError("Missing helper call"));
        var pushBackInsn = callMethodInstructions.stream()
                .filter(insn -> insn.methodName().equals("push_back"))
                .findFirst()
                .orElseThrow(() -> new AssertionError("Missing push_back call"));
        var receiverSnapshotSource = assignSourcesByTarget(instructions).get(LirSlot.useId(pushBackInsn.object()));

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertEquals(2, callMethodInstructions.size()),
                () -> assertNotNull(LirInstructionOps.resultId(helperInsn)),
                () -> assertEquals("self", LirSlot.useId(helperInsn.object())),
                () -> assertNull(LirInstructionOps.resultId(pushBackInsn)),
                () -> assertTrue(LirSlot.useId(pushBackInsn.object()).startsWith("cfg_tmp_"), LirSlot.useId(pushBackInsn.object())),
                () -> assertEquals("values", receiverSnapshotSource),
                () -> assertTrue(pingContext.targetFunction().getVariables().containsKey(LirSlot.useId(pushBackInsn.object()))),
                () -> assertNotEquals("values", LirSlot.useId(pushBackInsn.object()))
        );
    }

    @Test
    void runKeepsNonMutatingDirectSlotReceiverOnOrdinaryTempSurface() throws Exception {
        var prepared = prepareContext(
                "body_insn_non_mutating_direct_slot_receiver.gd",
                """
                        class_name BodyInsnNonMutatingDirectSlotReceiver
                        extends RefCounted
                        
                        func ping(values: PackedInt32Array) -> int:
                            return values.size()
                        """,
                Map.of(
                        "BodyInsnNonMutatingDirectSlotReceiver",
                        "RuntimeBodyInsnNonMutatingDirectSlotReceiver"
                ),
                true
        );
        var pingContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnNonMutatingDirectSlotReceiver",
                "ping"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var instructions = allInstructions(pingContext.targetFunction());
        var callInsn = requireOnlyInstruction(pingContext.targetFunction(), CallMethodInsn.class, typedInstruction -> (CallMethodInsn<Lir>) typedInstruction);
        var assignSources = assignSourcesByTarget(instructions);

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertEquals("size", callInsn.methodName()),
                () -> assertEquals("cfg_tmp_v0", LirSlot.useId(callInsn.object())),
                () -> assertEquals("values", assignSources.get("cfg_tmp_v0")),
                () -> assertTrue(pingContext.targetFunction().getVariables().containsKey("cfg_tmp_v0"))
        );
    }

    @Test
    void runSkipsWritebackForPackedDirectSlotSnapshotReceiverAfterMutatingCall() throws Exception {
        var prepared = prepareContext(
                "body_insn_direct_slot_snapshot_writeback.gd",
                """
                        class_name BodyInsnDirectSlotSnapshotWriteback
                        extends RefCounted
                        
                        func helper(value: String) -> String:
                            return value
                        
                        func ping(part: String) -> PackedStringArray:
                            var parr := PackedStringArray()
                            parr.append(helper(part))
                            return parr
                        """,
                Map.of(
                        "BodyInsnDirectSlotSnapshotWriteback",
                        "RuntimeBodyInsnDirectSlotSnapshotWriteback"
                ),
                true
        );
        var pingContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnDirectSlotSnapshotWriteback",
                "ping"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var function = pingContext.targetFunction();
        var instructions = allInstructions(function);
        var appendCall = instructions.stream()
                .filter(CallMethodInsn.class::isInstance)
                .map(typedInstruction -> (CallMethodInsn<Lir>) typedInstruction)
                .filter(insn -> insn.methodName().equals("append"))
                .findFirst()
                .orElseThrow(() -> new AssertionError("Missing append CallMethodInsn"));
        var writebackAssigns = instructions.stream()
                .filter(AssignInsn.class::isInstance)
                .map(AssignInsn.class::cast)
                .filter(insn -> LirInstructionOps.resultId(insn).equals("parr") && LirSlot.useId(insn.source()).equals(LirSlot.useId(appendCall.object())))
                .toList();

        // The nested-call argument still forces the temp-snapshot receiver surface, but the packed
        // snapshot is a Variant holder copy sharing identity with `parr`, so no writeback assign
        // may follow the call.
        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertTrue(LirSlot.useId(appendCall.object()).startsWith("cfg_tmp_")),
                () -> assertEquals(0, writebackAssigns.size())
        );
    }

    @Test
    void runSkipsWritebackForPackedDirectSlotSnapshotReceiverInsideForLoop() throws Exception {
        var prepared = prepareContext(
                "body_insn_direct_slot_snapshot_writeback_loop.gd",
                """
                        class_name BodyInsnDirectSlotSnapshotWritebackLoop
                        extends RefCounted
                        
                        func ping(parts: PackedStringArray) -> PackedStringArray:
                            var parr := PackedStringArray()
                            for part in parts:
                                parr.append(str(part))
                            return parr
                        """,
                Map.of(
                        "BodyInsnDirectSlotSnapshotWritebackLoop",
                        "RuntimeBodyInsnDirectSlotSnapshotWritebackLoop"
                ),
                true
        );
        var pingContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnDirectSlotSnapshotWritebackLoop",
                "ping"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var function = pingContext.targetFunction();
        var instructions = allInstructions(function);
        var appendCall = instructions.stream()
                .filter(CallMethodInsn.class::isInstance)
                .map(typedInstruction -> (CallMethodInsn<Lir>) typedInstruction)
                .filter(insn -> insn.methodName().equals("append"))
                .findFirst()
                .orElseThrow(() -> new AssertionError("Missing append CallMethodInsn"));
        var writebackAssigns = instructions.stream()
                .filter(AssignInsn.class::isInstance)
                .map(AssignInsn.class::cast)
                .filter(insn -> LirInstructionOps.resultId(insn).equals("parr") && LirSlot.useId(insn.source()).equals(LirSlot.useId(appendCall.object())))
                .toList();

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertTrue(LirSlot.useId(appendCall.object()).startsWith("cfg_tmp_")),
                () -> assertEquals(0, writebackAssigns.size())
        );
    }

    @Test
    void runKeepsAliasPublishedDirectSlotReceiverWithoutWriteback() throws Exception {
        var prepared = prepareContext(
                "body_insn_direct_slot_alias_no_writeback.gd",
                """
                        class_name BodyInsnDirectSlotAliasNoWriteback
                        extends RefCounted
                        
                        func ping(values: PackedInt32Array, seed: int) -> void:
                            values.push_back(seed)
                        """,
                Map.of(
                        "BodyInsnDirectSlotAliasNoWriteback",
                        "RuntimeBodyInsnDirectSlotAliasNoWriteback"
                ),
                true
        );
        var pingContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnDirectSlotAliasNoWriteback",
                "ping"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var function = pingContext.targetFunction();
        var instructions = allInstructions(function);
        var pushBackCall = instructions.stream()
                .filter(CallMethodInsn.class::isInstance)
                .map(typedInstruction -> (CallMethodInsn<Lir>) typedInstruction)
                .filter(insn -> insn.methodName().equals("push_back"))
                .findFirst()
                .orElseThrow(() -> new AssertionError("Missing push_back CallMethodInsn"));
        var writebackAssigns = instructions.stream()
                .filter(AssignInsn.class::isInstance)
                .map(AssignInsn.class::cast)
                .filter(insn -> LirInstructionOps.resultId(insn).equals("values"))
                .toList();

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertEquals("values", LirSlot.useId(pushBackCall.object())),
                () -> assertEquals(0, writebackAssigns.size())
        );
    }

    @Test
    void runSkipsDirectSlotWritebackForSharedArrayReceiverCall() throws Exception {
        var prepared = prepareContext(
                "body_insn_direct_slot_snapshot_shared_array.gd",
                """
                        class_name BodyInsnDirectSlotSnapshotSharedArray
                        extends RefCounted
                        
                        func ping(seed: int) -> Array:
                            var arr: Array = [1]
                            arr.append(str(seed))
                            return arr
                        """,
                Map.of(
                        "BodyInsnDirectSlotSnapshotSharedArray",
                        "RuntimeBodyInsnDirectSlotSnapshotSharedArray"
                ),
                true
        );
        var pingContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnDirectSlotSnapshotSharedArray",
                "ping"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var function = pingContext.targetFunction();
        var instructions = allInstructions(function);
        var appendCall = instructions.stream()
                .filter(CallMethodInsn.class::isInstance)
                .map(typedInstruction -> (CallMethodInsn<Lir>) typedInstruction)
                .filter(insn -> insn.methodName().equals("append"))
                .findFirst()
                .orElseThrow(() -> new AssertionError("Missing append CallMethodInsn"));
        var writebackAssigns = instructions.stream()
                .filter(AssignInsn.class::isInstance)
                .map(AssignInsn.class::cast)
                .filter(insn -> LirInstructionOps.resultId(insn).equals("arr") && LirSlot.useId(insn.source()).equals(LirSlot.useId(appendCall.object())))
                .toList();

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                // Shared/reference carriers mutate the snapshot's underlying data in place, so the
                // static writeback gate must skip the direct-slot commit step entirely.
                () -> assertTrue(LirSlot.useId(appendCall.object()).startsWith("cfg_tmp_")),
                () -> assertEquals(0, writebackAssigns.size())
        );
    }

    @Test
    void runKeepsDynamicDirectSlotSnapshotWithoutWriteback() throws Exception {
        var prepared = prepareContext(
                "body_insn_dynamic_variant_direct_slot_writeback.gd",
                """
                        class_name BodyInsnDynamicVariantDirectSlotWriteback
                        extends RefCounted
                        
                        func helper(value: Variant) -> Variant:
                            return value
                        
                        func ping(seed: Variant) -> Variant:
                            var payload: Variant = PackedStringArray()
                            payload.append(helper(seed))
                            return payload
                        """,
                Map.of(
                        "BodyInsnDynamicVariantDirectSlotWriteback",
                        "RuntimeBodyInsnDynamicVariantDirectSlotWriteback"
                ),
                true
        );
        var pingContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnDynamicVariantDirectSlotWriteback",
                "ping"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var function = pingContext.targetFunction();
        assertFalse(prepared.diagnostics().hasErrors());
        assertSnapshotReceiver(function, "payload", requireCallNamed(function, "helper"));
    }

    @Test
    void runSkipsPackedPropertyWritebackAfterResolvedMutatingCall() throws Exception {
        var prepared = prepareContext(
                "body_insn_property_mutating_call.gd",
                """
                        class_name BodyInsnPropertyMutatingCall
                        extends RefCounted
                        
                        var payloads: PackedInt32Array
                        
                        func ping(seed: Variant) -> void:
                            payloads.push_back(seed)
                        """,
                Map.of(
                        "BodyInsnPropertyMutatingCall",
                        "RuntimeBodyInsnPropertyMutatingCall"
                ),
                true
        );
        var pingContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnPropertyMutatingCall",
                "ping"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var instructions = allInstructions(pingContext.targetFunction());
        var propertyLoad = requireOnlyInstruction(pingContext.targetFunction(), LoadPropertyInsn.class, typedInstruction -> (LoadPropertyInsn<Lir>) typedInstruction);
        var unpackInsn = requireOnlyInstruction(pingContext.targetFunction(), UnpackVariantInsn.class, typedInstruction -> (UnpackVariantInsn<Lir>) typedInstruction);
        var callInsn = requireOnlyInstruction(pingContext.targetFunction(), CallMethodInsn.class, typedInstruction -> (CallMethodInsn<Lir>) typedInstruction);

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertEquals("payloads", propertyLoad.propertyName()),
                () -> assertEquals("push_back", callInsn.methodName()),
                () -> assertEquals(LirInstructionOps.resultId(propertyLoad), LirSlot.useId(callInsn.object())),
                () -> assertNotNull(LirInstructionOps.resultId(callInsn)),
                () -> assertEquals(LirInstructionOps.resultId(unpackInsn), onlyVariableOperandId(callInsn.args())),
                () -> assertTrue(instructionIndex(instructions, propertyLoad) < instructionIndex(instructions, unpackInsn)),
                () -> assertTrue(instructionIndex(instructions, unpackInsn) < instructionIndex(instructions, callInsn)),
                () -> assertEquals(0, countInstructions(instructions, StorePropertyInsn.class))
        );
    }

    /// Engine Packed getters expose a detached copy. Mutating the copy must not add a second
    /// property store after an explicit assignment.
    @Test
    void runSkipsWritebackForBuiltinEnginePropertyPackedReceiverMutatingCall() throws Exception {
        var prepared = prepareContext(
                "body_insn_builtin_property_mutating_call.gd",
                """
                        class_name BodyInsnBuiltinPropertyMutatingCall
                        extends RefCounted
                        
                        func ping() -> void:
                            var poly := Polygon2D.new()
                            poly.polygon = PackedVector2Array([Vector2.ZERO])
                            poly.polygon.push_back(Vector2(1, 1))
                        """,
                Map.of(
                        "BodyInsnBuiltinPropertyMutatingCall",
                        "RuntimeBodyInsnBuiltinPropertyMutatingCall"
                ),
                true
        );
        var pingContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnBuiltinPropertyMutatingCall",
                "ping"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var instructions = allInstructions(pingContext.targetFunction());
        var callInsn = instructions.stream()
                .filter(CallMethodInsn.class::isInstance)
                .map(typedInstruction -> (CallMethodInsn<Lir>) typedInstruction)
                .filter(insn -> insn.methodName().equals("push_back"))
                .findFirst()
                .orElseThrow(() -> new AssertionError("Missing push_back CallMethodInsn"));
        var polygonStores = instructions.stream()
                .filter(StorePropertyInsn.class::isInstance)
                .map(typedInstruction -> (StorePropertyInsn<Lir>) typedInstruction)
                .filter(insn -> insn.propertyName().equals("polygon"))
                .toList();

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertEquals(
                        1,
                        polygonStores.size(),
                        "only the explicit reassignment may store `polygon`; the mutating call must not write back"
                ),
                () -> assertTrue(
                        instructionIndex(instructions, polygonStores.getFirst()) < instructionIndex(instructions, callInsn),
                        "the reassignment store belongs to the statement before the mutating call"
                )
        );
    }

    /// Typed engine Packed properties preserve assignment writeback for detached copies,
    /// unlike receiver method calls or accesses through a Variant.
    @Test
    void runKeepsBuiltinEnginePropertySubscriptWritebackOnAssignmentRoute() throws Exception {
        var prepared = prepareContext(
                "body_insn_builtin_property_subscript_write.gd",
                """
                        class_name BodyInsnBuiltinPropertySubscriptWrite
                        extends RefCounted
                        
                        func ping() -> void:
                            var poly := Polygon2D.new()
                            poly.polygon = PackedVector2Array([Vector2.ZERO, Vector2(3, 3)])
                            poly.polygon[0] = Vector2(9, 9)
                        """,
                Map.of(
                        "BodyInsnBuiltinPropertySubscriptWrite",
                        "RuntimeBodyInsnBuiltinPropertySubscriptWrite"
                ),
                true
        );
        var pingContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnBuiltinPropertySubscriptWrite",
                "ping"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var instructions = allInstructions(pingContext.targetFunction());
        // The engine container is not GDCC instance storage, so the named base round-trips
        // through the Variant named route; the writeback `VariantSetNamedInsn` is the persistence
        // point and must survive the packed writeback removal.
        var namedWritebacks = instructions.stream()
                .filter(VariantSetNamedInsn.class::isInstance)
                .map(typedInstruction -> (VariantSetNamedInsn<Lir>) typedInstruction)
                .toList();
        var indexedStores = instructions.stream()
                .filter(VariantSetIndexedInsn.class::isInstance)
                .map(typedInstruction -> (VariantSetIndexedInsn<Lir>) typedInstruction)
                .toList();

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertEquals(1, indexedStores.size(), "the element store itself must be emitted"),
                () -> assertEquals(1, namedWritebacks.size(), "the mutated named base must be written back to poly.polygon"),
                () -> assertTrue(
                        instructionIndex(instructions, indexedStores.getFirst()) < instructionIndex(instructions, namedWritebacks.getFirst()),
                        "the named-base writeback must follow the element store"
                )
        );
    }

    @Test
    void dynamicEngineContainerUsesTheRuntimeGateAfterOneReadAndOneElementStore() throws Exception {
        var prepared = prepareContext("dynamic_engine_container.gd", """
                class_name DynamicEngineContainer
                extends RefCounted

                func write(poly: Polygon2D) -> void:
                    var d: Variant = poly
                    d.polygon[0] = Vector2(5, 6)
                """, Map.of("DynamicEngineContainer", "RuntimeDynamicEngineContainer"), true);
        var function = requireContext(prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY, "RuntimeDynamicEngineContainer", "write").targetFunction();
        new FrontendLoweringBodyInsnPass().run(prepared.context());
        assertFalse(prepared.diagnostics().hasErrors(), () -> prepared.diagnostics().snapshot().toString());
        var instructions = allInstructions(function);
        var reads = variantGetNamedInsnsForName(instructions, "polygon");
        var stores = variantSetNamedInsnsForName(instructions, "polygon");
        var element = requireOnlyInstruction(function, VariantSetIndexedInsn.class, insn -> (VariantSetIndexedInsn<Lir>) insn);
        var gate = requireOnlyInstruction(function, CallGlobalInsn.class, insn -> (CallGlobalInsn<Lir>) insn);
        var branch = requireOnlyInstruction(function, GoIfInsn.class, insn -> (GoIfInsn<Lir>) insn);
        assertEquals(1, reads.size());
        assertEquals(1, stores.size());
        var carrier = LirInstructionOps.resultId(reads.getFirst());
        assertEquals(carrier, LirSlot.useId(element.variant()));
        assertEquals(carrier, onlyVariableOperandId(gate.args()));
        assertEquals(carrier, LirSlot.useId(stores.getFirst().value()));
        assertEquals("gdcc_variant_requires_writeback", gate.functionName());
        assertEquals(LirInstructionOps.resultId(gate), LirSlot.useId(branch.condition()));
        assertTrue(instructionIndex(instructions, element) < instructionIndex(instructions, gate));
        var apply = requireBlock(function, LirEdge.labelOf(branch.yes()));
        var skip = requireBlock(function, LirEdge.labelOf(branch.no()));
        assertTrue(apply.getNonTerminatorInstructions().contains(stores.getFirst()));
        assertTrue(skip.getNonTerminatorInstructions().isEmpty());
        assertEquals(gotoTarget(apply), gotoTarget(skip));
    }

    @Test
    void runSkipsBothPackedElementAndDictionaryWritebackAfterMutatingCall() throws Exception {
        var prepared = prepareContext(
                "body_insn_nested_mutating_call.gd",
                """
                        class_name BodyInsnNestedMutatingCall
                        extends RefCounted
                        
                        var payloads: Dictionary[int, PackedInt32Array]
                        
                        func ping(index: int, seed: int) -> void:
                            payloads[index].push_back(seed)
                        """,
                Map.of(
                        "BodyInsnNestedMutatingCall",
                        "RuntimeBodyInsnNestedMutatingCall"
                ),
                true
        );
        var pingContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnNestedMutatingCall",
                "ping"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var instructions = allInstructions(pingContext.targetFunction());
        var propertyLoad = requireOnlyInstruction(pingContext.targetFunction(), LoadPropertyInsn.class, typedInstruction -> (LoadPropertyInsn<Lir>) typedInstruction);
        var indexedLoad = requireOnlyInstruction(pingContext.targetFunction(), VariantGetIndexedInsn.class, typedInstruction -> (VariantGetIndexedInsn<Lir>) typedInstruction);
        var callInsn = requireOnlyInstruction(pingContext.targetFunction(), CallMethodInsn.class, typedInstruction -> (CallMethodInsn<Lir>) typedInstruction);

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertEquals("payloads", propertyLoad.propertyName()),
                () -> assertEquals(LirInstructionOps.resultId(propertyLoad), LirSlot.useId(indexedLoad.variant())),
                () -> assertEquals(LirInstructionOps.resultId(indexedLoad), LirSlot.useId(callInsn.object())),
                () -> assertEquals("push_back", callInsn.methodName()),
                () -> assertEquals(0, storeValueIdsForProperty(instructions, "payloads").size()),
                () -> assertTrue(instructionIndex(instructions, propertyLoad) < instructionIndex(instructions, indexedLoad)),
                () -> assertTrue(instructionIndex(instructions, indexedLoad) < instructionIndex(instructions, callInsn)),
                () -> assertEquals(0, countInstructions(instructions, VariantSetIndexedInsn.class))
        );
    }

    @Test
    void runMaterializesFloatKeyOnceForPackedElementMutation() throws Exception {
        var prepared = prepareContext(
                "body_insn_materialized_subscript_writeback.gd",
                """
                        class_name BodyInsnMaterializedSubscriptWriteback
                        extends RefCounted
                        
                        var payloads: Dictionary[float, PackedInt32Array]
                        
                        func ping(index: int, seed: int) -> void:
                            payloads[index].push_back(seed)
                        """,
                Map.of(
                        "BodyInsnMaterializedSubscriptWriteback",
                        "RuntimeBodyInsnMaterializedSubscriptWriteback"
                ),
                true
        );
        var pingContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnMaterializedSubscriptWriteback",
                "ping"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var instructions = allInstructions(pingContext.targetFunction());
        var propertyLoad = requireOnlyInstruction(pingContext.targetFunction(), LoadPropertyInsn.class, typedInstruction -> (LoadPropertyInsn<Lir>) typedInstruction);
        var castInsns = instructions.stream()
                .filter(CallIntrinsicInsn.class::isInstance)
                .map(typedInstruction -> (CallIntrinsicInsn<Lir>) typedInstruction)
                .toList();
        var keyedLoads = instructions.stream()
                .filter(VariantGetKeyedInsn.class::isInstance)
                .map(typedInstruction -> (VariantGetKeyedInsn<Lir>) typedInstruction)
                .toList();
        var callInsn = requireOnlyInstruction(pingContext.targetFunction(), CallMethodInsn.class, typedInstruction -> (CallMethodInsn<Lir>) typedInstruction);
        var cast = castInsns.getFirst();
        var receiverKeyedLoad = keyedLoads.stream()
                .filter(insn -> LirInstructionOps.resultId(insn) != null && LirInstructionOps.resultId(insn).equals(LirSlot.useId(callInsn.object())))
                .findFirst()
                .orElseThrow(() -> new AssertionError("Expected mutating receiver to come from keyed load"));

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertEquals("payloads", propertyLoad.propertyName()),
                () -> assertEquals(1, castInsns.size()),
                () -> assertTrue(castInsns.stream().allMatch(insn -> insn.intrinsicName().equals("c_int_to_float"))),
                () -> assertEquals(1, keyedLoads.size()),
                () -> assertEquals("c_int_to_float", cast.intrinsicName()),
                () -> assertEquals(GdFloatType.FLOAT, requireIntrinsicResultType(pingContext.targetFunction(), cast)),
                () -> assertEquals(GdIntType.INT, requireVariableType(
                        pingContext.targetFunction(),
                        onlyVariableOperandId(cast.args())
                )),
                () -> assertEquals(LirInstructionOps.resultId(propertyLoad), LirSlot.useId(receiverKeyedLoad.keyedVariant())),
                () -> assertEquals(LirInstructionOps.resultId(cast), LirSlot.useId(receiverKeyedLoad.key())),
                () -> assertEquals(LirInstructionOps.resultId(receiverKeyedLoad), LirSlot.useId(callInsn.object())),
                () -> assertEquals("push_back", callInsn.methodName()),
                () -> assertEquals(0, storeValueIdsForProperty(instructions, "payloads").size()),
                () -> assertEquals(0, countInstructions(instructions, VariantGetInsn.class)),
                () -> assertEquals(0, countInstructions(instructions, VariantSetInsn.class)),
                () -> assertTrue(instructionIndex(instructions, propertyLoad) < instructionIndex(instructions, receiverKeyedLoad)),
                () -> assertTrue(instructionIndex(instructions, receiverKeyedLoad) < instructionIndex(instructions, callInsn)),
                () -> assertEquals(0, countInstructions(instructions, VariantSetKeyedInsn.class))
        );
    }

    @Test
    void runSkipsPropertyWritebackForConstValueSemanticMethodCall() throws Exception {
        var prepared = prepareContext(
                "body_insn_const_value_semantic_call.gd",
                """
                        class_name BodyInsnConstValueSemanticCall
                        extends RefCounted
                        
                        var payloads: PackedInt32Array
                        
                        func ping() -> int:
                            return payloads.size()
                        """,
                Map.of(
                        "BodyInsnConstValueSemanticCall",
                        "RuntimeBodyInsnConstValueSemanticCall"
                ),
                true
        );
        var pingContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnConstValueSemanticCall",
                "ping"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var instructions = allInstructions(pingContext.targetFunction());
        var propertyLoad = requireOnlyInstruction(pingContext.targetFunction(), LoadPropertyInsn.class, typedInstruction -> (LoadPropertyInsn<Lir>) typedInstruction);
        var callInsn = requireOnlyInstruction(pingContext.targetFunction(), CallMethodInsn.class, typedInstruction -> (CallMethodInsn<Lir>) typedInstruction);

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertEquals("payloads", propertyLoad.propertyName()),
                () -> assertEquals(LirInstructionOps.resultId(propertyLoad), LirSlot.useId(callInsn.object())),
                () -> assertEquals("size", callInsn.methodName()),
                () -> assertEquals(0, storeValueIdsForProperty(instructions, "payloads").size())
        );
    }

    @Test
    void runSkipsPropertyWritebackForSharedArrayReceiverCall() throws Exception {
        var prepared = prepareContext(
                "body_insn_shared_array_receiver_call.gd",
                """
                        class_name BodyInsnSharedArrayReceiverCall
                        extends RefCounted
                        
                        var payloads: Array[int]
                        
                        func ping(seed: int) -> void:
                            payloads.append(seed)
                        """,
                Map.of(
                        "BodyInsnSharedArrayReceiverCall",
                        "RuntimeBodyInsnSharedArrayReceiverCall"
                ),
                true
        );
        var pingContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnSharedArrayReceiverCall",
                "ping"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var instructions = allInstructions(pingContext.targetFunction());
        var propertyLoad = requireOnlyInstruction(pingContext.targetFunction(), LoadPropertyInsn.class, typedInstruction -> (LoadPropertyInsn<Lir>) typedInstruction);
        var callInsn = requireOnlyInstruction(pingContext.targetFunction(), CallMethodInsn.class, typedInstruction -> (CallMethodInsn<Lir>) typedInstruction);

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertEquals("payloads", propertyLoad.propertyName()),
                () -> assertEquals(LirInstructionOps.resultId(propertyLoad), LirSlot.useId(callInsn.object())),
                () -> assertEquals("append", callInsn.methodName()),
                () -> assertEquals(0, storeValueIdsForProperty(instructions, "payloads").size())
        );
    }

    @Test
    void runSkipsPropertyWritebackForObjectReceiverCall() throws Exception {
        var prepared = prepareContext(
                "body_insn_object_receiver_call.gd",
                """
                        class_name BodyInsnObjectReceiverCall
                        extends RefCounted
                        
                        var host: Node
                        
                        func ping() -> void:
                            host.queue_free()
                        """,
                Map.of(
                        "BodyInsnObjectReceiverCall",
                        "RuntimeBodyInsnObjectReceiverCall"
                ),
                true
        );
        var pingContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnObjectReceiverCall",
                "ping"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var instructions = allInstructions(pingContext.targetFunction());
        var propertyLoad = requireOnlyInstruction(pingContext.targetFunction(), LoadPropertyInsn.class, typedInstruction -> (LoadPropertyInsn<Lir>) typedInstruction);
        var callInsn = requireOnlyInstruction(pingContext.targetFunction(), CallMethodInsn.class, typedInstruction -> (CallMethodInsn<Lir>) typedInstruction);

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertEquals("host", propertyLoad.propertyName()),
                () -> assertEquals(LirInstructionOps.resultId(propertyLoad), LirSlot.useId(callInsn.object())),
                () -> assertEquals("queue_free", callInsn.methodName()),
                () -> assertEquals(0, storeValueIdsForProperty(instructions, "host").size())
        );
    }

    @Test
    void runLowersSingletonValueReceiverAsInstanceReceiverInExecutableBody() throws Exception {
        var prepared = prepareContext(
                "body_insn_singleton_receiver_call.gd",
                """
                        class_name BodyInsnSingletonReceiverCall
                        extends RefCounted
                        
                        func frames() -> int:
                            return Engine.get_frames_drawn()
                        
                        func pressed() -> bool:
                            return Input.is_action_pressed(&"ui_accept", true)
                        
                        func scale() -> void:
                            Engine.set_time_scale(1.0)
                        """,
                Map.of("BodyInsnSingletonReceiverCall", "RuntimeBodyInsnSingletonReceiverCall"),
                true
        );
        var framesContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnSingletonReceiverCall",
                "frames"
        );
        var pressedContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnSingletonReceiverCall",
                "pressed"
        );
        var scaleContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnSingletonReceiverCall",
                "scale"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var framesInstructions = allInstructions(framesContext.targetFunction());
        var framesReceiver = requireOnlyInstruction(framesContext.targetFunction(), LoadStaticInsn.class, typedInstruction -> (LoadStaticInsn<Lir>) typedInstruction);
        var framesCall = requireOnlyInstruction(framesContext.targetFunction(), CallMethodInsn.class, typedInstruction -> (CallMethodInsn<Lir>) typedInstruction);
        var framesReturn = requireOnlyReturnInsn(framesContext.targetFunction());
        var pressedReceiver = requireOnlyInstruction(pressedContext.targetFunction(), LoadStaticInsn.class, typedInstruction -> (LoadStaticInsn<Lir>) typedInstruction);
        var pressedCall = requireOnlyInstruction(pressedContext.targetFunction(), CallMethodInsn.class, typedInstruction -> (CallMethodInsn<Lir>) typedInstruction);
        var pressedName = requireOnlyInstruction(pressedContext.targetFunction(), LiteralStringNameInsn.class, typedInstruction -> (LiteralStringNameInsn<Lir>) typedInstruction);
        var pressedExactMatch = requireOnlyInstruction(pressedContext.targetFunction(), LiteralBoolInsn.class, typedInstruction -> (LiteralBoolInsn<Lir>) typedInstruction);
        var pressedArgIds = pressedCall.args().stream()
                .map(operand -> assertInstanceOf(LirSlot.class, operand).id())
                .toList();
        var scaleInstructions = allInstructions(scaleContext.targetFunction());
        var scaleReceiver = requireOnlyInstruction(scaleContext.targetFunction(), LoadStaticInsn.class, typedInstruction -> (LoadStaticInsn<Lir>) typedInstruction);
        var scaleCall = requireOnlyInstruction(scaleContext.targetFunction(), CallMethodInsn.class, typedInstruction -> (CallMethodInsn<Lir>) typedInstruction);

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertEquals("@GlobalScope", framesReceiver.className()),
                () -> assertEquals("Engine", framesReceiver.staticName()),
                () -> assertEquals("get_frames_drawn", framesCall.methodName()),
                () -> assertEquals(LirInstructionOps.resultId(framesReceiver), LirSlot.useId(framesCall.object())),
                () -> assertEquals(LirInstructionOps.resultId(framesCall), LirSlot.useId(framesReturn.returnValue())),
                () -> assertEquals(0, countInstructions(framesInstructions, CallGlobalInsn.class)),
                () -> assertEquals("@GlobalScope", pressedReceiver.className()),
                () -> assertEquals("Input", pressedReceiver.staticName()),
                () -> assertEquals("is_action_pressed", pressedCall.methodName()),
                () -> assertEquals(LirInstructionOps.resultId(pressedReceiver), LirSlot.useId(pressedCall.object())),
                () -> assertEquals(List.of(requireResultId(pressedName), requireResultId(pressedExactMatch)), pressedArgIds),
                () -> assertEquals("@GlobalScope", scaleReceiver.className()),
                () -> assertEquals("Engine", scaleReceiver.staticName()),
                () -> assertEquals("set_time_scale", scaleCall.methodName()),
                () -> assertEquals(LirInstructionOps.resultId(scaleReceiver), LirSlot.useId(scaleCall.object())),
                () -> assertNull(LirInstructionOps.resultId(scaleCall)),
                () -> assertEquals(0, countInstructions(scaleInstructions, CallGlobalInsn.class))
        );
    }

    @Test
    void runLowersSingletonReceiverBeforeLaterLocalShadowAsGlobalScopeLoad() throws Exception {
        var prepared = prepareContext(
                "body_insn_singleton_receiver_later_local.gd",
                """
                        class_name BodyInsnSingletonReceiverLaterLocal
                        extends RefCounted
                        
                        func frames() -> int:
                            var frames := Engine.get_frames_drawn()
                            var Engine: String = ""
                            return frames
                        """,
                Map.of("BodyInsnSingletonReceiverLaterLocal", "RuntimeBodyInsnSingletonReceiverLaterLocal"),
                true
        );
        var framesContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnSingletonReceiverLaterLocal",
                "frames"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var instructions = allInstructions(framesContext.targetFunction());
        var receiver = requireOnlyInstruction(framesContext.targetFunction(), LoadStaticInsn.class, typedInstruction -> (LoadStaticInsn<Lir>) typedInstruction);
        var call = requireOnlyInstruction(framesContext.targetFunction(), CallMethodInsn.class, typedInstruction -> (CallMethodInsn<Lir>) typedInstruction);

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertEquals("@GlobalScope", receiver.className()),
                () -> assertEquals("Engine", receiver.staticName()),
                () -> assertEquals("get_frames_drawn", call.methodName()),
                () -> assertEquals(LirInstructionOps.resultId(receiver), LirSlot.useId(call.object())),
                () -> assertEquals(0, countInstructions(instructions, CallGlobalInsn.class))
        );
    }

    @Test
    void runLowersDynamicInstanceCallsIntoCallMethodInsnWithVariantResultSlot() throws Exception {
        var prepared = prepareContext(
                "body_insn_dynamic_call.gd",
                """
                        class_name BodyInsnDynamicCall
                        extends RefCounted
                        
                        func ping(worker):
                            return worker.ping()
                        """,
                Map.of("BodyInsnDynamicCall", "RuntimeBodyInsnDynamicCall"),
                true
        );
        var pingContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnDynamicCall",
                "ping"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var instructions = allInstructions(pingContext.targetFunction());
        var callInsn = requireOnlyInstruction(pingContext.targetFunction(), CallMethodInsn.class, typedInstruction -> (CallMethodInsn<Lir>) typedInstruction);
        var returnInsn = requireOnlyReturnInsn(pingContext.targetFunction());
        var callResultId = requireResultId(callInsn);
        var resultVariable = pingContext.targetFunction().getVariableById(callResultId);

        assertNotNull(resultVariable, () -> "Missing lowered variable for " + callResultId);
        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertEquals(requireParameterCopies(pingContext, "worker").get("worker"), LirSlot.useId(callInsn.object())),
                () -> assertEquals("ping", callInsn.methodName()),
                () -> assertEquals(GdVariantType.VARIANT, resultVariable.type()),
                () -> assertEquals(callResultId, LirSlot.useId(returnInsn.returnValue())),
                () -> assertFalse(pingContext.targetFunction().getVariables().containsKey("cfg_tmp_v0")),
                () -> assertEquals(0, countInstructions(instructions, PackVariantInsn.class)),
                () -> assertEquals(0, countInstructions(instructions, UnpackVariantInsn.class))
        );
    }

    @Test
    void runLetsDynamicCallResultsCrossTypedCallBoundariesThroughOrdinaryUnpack() throws Exception {
        var prepared = prepareContext(
                "body_insn_dynamic_call_boundary.gd",
                """
                        class_name BodyInsnDynamicCallBoundary
                        extends RefCounted
                        
                        func take_i(value: int) -> int:
                            return value
                        
                        func ping(worker) -> int:
                            return take_i(worker.size())
                        """,
                Map.of("BodyInsnDynamicCallBoundary", "RuntimeBodyInsnDynamicCallBoundary"),
                true
        );
        var pingContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnDynamicCallBoundary",
                "ping"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var instructions = allInstructions(pingContext.targetFunction());
        var methodCalls = instructions.stream()
                .filter(CallMethodInsn.class::isInstance)
                .map(typedInstruction -> (CallMethodInsn<Lir>) typedInstruction)
                .toList();
        var dynamicSizeCall = methodCalls.stream()
                .filter(instruction -> instruction.methodName().equals("size"))
                .findFirst()
                .orElseThrow(() -> new AssertionError("Missing dynamic size() call"));
        var exactTakeCall = methodCalls.stream()
                .filter(instruction -> instruction.methodName().equals("take_i"))
                .findFirst()
                .orElseThrow(() -> new AssertionError("Missing exact take_i() call"));
        var dynamicResultId = requireResultId(dynamicSizeCall);
        var dynamicResultVariable = pingContext.targetFunction().getVariableById(dynamicResultId);
        var unpackInsn = requireOnlyInstruction(pingContext.targetFunction(), UnpackVariantInsn.class, typedInstruction -> (UnpackVariantInsn<Lir>) typedInstruction);

        assertNotNull(dynamicResultVariable, () -> "Missing lowered variable for " + dynamicResultId);
        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertEquals(requireParameterCopies(pingContext, "worker").get("worker"), LirSlot.useId(dynamicSizeCall.object())),
                () -> assertEquals(GdVariantType.VARIANT, dynamicResultVariable.type()),
                () -> assertEquals(dynamicResultId, LirSlot.useId(unpackInsn.variant())),
                () -> assertEquals(LirInstructionOps.resultId(unpackInsn), onlyVariableOperandId(exactTakeCall.args())),
                () -> assertFalse(pingContext.targetFunction().getVariables().containsKey("cfg_tmp_v0")),
                () -> assertEquals(0, countInstructions(instructions, PackVariantInsn.class))
        );
    }

    @Test
    void runReadsDynamicPropertyAgainAfterCallWithoutWriteback() throws Exception {
        var prepared = prepareContext(
                "body_insn_dynamic_property_mutating_call.gd",
                """
                        class_name BodyInsnDynamicPropertyMutatingCall
                        extends RefCounted
                        
                        var payloads: Variant
                        
                        func ping(seed: int) -> Variant:
                            payloads.push_back(seed)
                            return payloads
                        """,
                Map.of(
                        "BodyInsnDynamicPropertyMutatingCall",
                        "RuntimeBodyInsnDynamicPropertyMutatingCall"
                ),
                true
        );
        var pingContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnDynamicPropertyMutatingCall",
                "ping"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var function = pingContext.targetFunction();
        var instructions = allInstructions(function);
        var loads = instructions.stream().filter(LoadPropertyInsn.class::isInstance)
                .map(i -> (LoadPropertyInsn<Lir>) i).toList();
        var call = requireCallNamed(function, "push_back");
        assertFalse(prepared.diagnostics().hasErrors());
        assertEquals(List.of("payloads", "payloads"), loads.stream().map(LoadPropertyInsn::propertyName).toList());
        assertEquals(LirInstructionOps.resultId(loads.getFirst()), LirSlot.useId(call.object()));
        assertTrue(instructionIndex(instructions, call) < instructionIndex(instructions, loads.getLast()));
        assertEquals(LirInstructionOps.resultId(loads.getLast()), LirSlot.useId(requireOnlyReturnInsn(function).returnValue()));
        assertNoReceiverWriteback(instructions);
    }

    @Test
    void runUnpacksDynamicPropertyCallResultWithoutReceiverWriteback() throws Exception {
        var prepared = prepareContext(
                "body_insn_dynamic_const_like_property_call.gd",
                """
                        class_name BodyInsnDynamicConstLikePropertyCall
                        extends RefCounted
                        
                        var payloads: Variant
                        
                        func ping() -> int:
                            return payloads.size()
                        """,
                Map.of(
                        "BodyInsnDynamicConstLikePropertyCall",
                        "RuntimeBodyInsnDynamicConstLikePropertyCall"
                ),
                true
        );
        var pingContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnDynamicConstLikePropertyCall",
                "ping"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var function = pingContext.targetFunction();
        var instructions = allInstructions(function);
        var load = requireOnlyInstruction(function, LoadPropertyInsn.class, insn -> (LoadPropertyInsn<Lir>) insn);
        var call = requireCallNamed(function, "size");
        var unpack = requireOnlyInstruction(function, UnpackVariantInsn.class, insn -> (UnpackVariantInsn<Lir>) insn);
        assertFalse(prepared.diagnostics().hasErrors());
        assertEquals("payloads", load.propertyName());
        assertEquals(LirInstructionOps.resultId(load), LirSlot.useId(call.object()));
        assertEquals(LirInstructionOps.resultId(call), LirSlot.useId(unpack.variant()));
        assertEquals(LirInstructionOps.resultId(unpack), LirSlot.useId(requireOnlyReturnInsn(function).returnValue()));
        assertNoReceiverWriteback(instructions);
    }

    @Test
    void runKeepsExplicitVariantPropertyCallOnItsSnapshotWithoutWriteback() throws Exception {
        var prepared = prepareContext(
                "body_insn_object_variant_property_mutating_call.gd",
                """
                        class_name BodyInsnObjectVariantPropertyMutatingCall
                        extends RefCounted
                        
                        var payloads: Variant
                        
                        func ping(box: BodyInsnObjectVariantPropertyMutatingCall, seed: int) -> void:
                            box.payloads.push_back(seed)
                        """,
                Map.of(
                        "BodyInsnObjectVariantPropertyMutatingCall",
                        "RuntimeBodyInsnObjectVariantPropertyMutatingCall"
                ),
                true
        );
        var pingContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnObjectVariantPropertyMutatingCall",
                "ping"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var function = pingContext.targetFunction();
        var instructions = allInstructions(function);
        var assignSources = assignSourcesByTarget(instructions);
        var load = requireOnlyInstruction(function, LoadPropertyInsn.class, insn -> (LoadPropertyInsn<Lir>) insn);
        var call = requireCallNamed(function, "push_back");
        assertFalse(prepared.diagnostics().hasErrors());
        assertEquals("payloads", load.propertyName());
        assertEquals("box", assignSources.get(LirSlot.useId(load.object())));
        assertEquals(LirInstructionOps.resultId(load), LirSlot.useId(call.object()));
        assertNoReceiverWriteback(instructions);
    }

    @Test
    void runUsesDynamicCallResultAsKeyWithoutWritingBackEitherReceiver() throws Exception {
        var prepared = prepareContext(
                "body_insn_dynamic_key_mutating_call.gd",
                """
                        class_name BodyInsnDynamicKeyMutatingCall
                        extends RefCounted
                        
                        var payloads: Dictionary[Variant, PackedInt32Array]
                        var keys: Variant
                        
                        func ping(seed: int) -> void:
                            payloads[keys.push_back(seed)].push_back(seed)
                        """,
                Map.of(
                        "BodyInsnDynamicKeyMutatingCall",
                        "RuntimeBodyInsnDynamicKeyMutatingCall"
                ),
                true
        );
        var pingContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnDynamicKeyMutatingCall",
                "ping"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var function = pingContext.targetFunction();
        var instructions = allInstructions(function);
        var loads = instructions.stream().filter(LoadPropertyInsn.class::isInstance)
                .map(i -> (LoadPropertyInsn<Lir>) i).toList();
        var calls = instructions.stream().filter(CallMethodInsn.class::isInstance)
                .map(i -> (CallMethodInsn<Lir>) i).toList();
        var lookup = requireOnlyInstruction(function, VariantGetInsn.class, insn -> (VariantGetInsn<Lir>) insn);
        assertFalse(prepared.diagnostics().hasErrors());
        assertEquals(List.of("keys", "payloads"), loads.stream().map(LoadPropertyInsn::propertyName).toList());
        assertEquals(List.of("push_back", "push_back"), calls.stream().map(CallMethodInsn::methodName).toList());
        assertEquals(LirInstructionOps.resultId(loads.getFirst()), LirSlot.useId(calls.getFirst().object()));
        assertTrue(instructionIndex(instructions, calls.getFirst()) < instructionIndex(instructions, loads.getLast()));
        assertEquals(LirInstructionOps.resultId(loads.getLast()), LirSlot.useId(lookup.variant()));
        assertEquals(LirInstructionOps.resultId(calls.getFirst()), LirSlot.useId(lookup.key()));
        assertEquals(LirInstructionOps.resultId(lookup), LirSlot.useId(calls.getLast().object()));
        assertEquals(0, countInstructions(instructions, VariantSetInsn.class));
        assertNoReceiverWriteback(instructions);
    }

    @Test
    void runLowersExplicitSelfMutatingReceiverWithoutReceiverDeadTemp() throws Exception {
        var prepared = prepareContext(
                "body_insn_self_receiver_alias.gd",
                """
                        class_name BodyInsnSelfReceiverAlias
                        extends RefCounted
                        
                        func touch(seed: int) -> void:
                            pass
                        
                        func ping(seed: int) -> void:
                            self.touch(seed)
                        """,
                Map.of("BodyInsnSelfReceiverAlias", "RuntimeBodyInsnSelfReceiverAlias"),
                true
        );
        var pingContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnSelfReceiverAlias",
                "ping"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var instructions = allInstructions(pingContext.targetFunction());
        var callInsn = requireOnlyInstruction(pingContext.targetFunction(), CallMethodInsn.class, typedInstruction -> (CallMethodInsn<Lir>) typedInstruction);

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertEquals("self", LirSlot.useId(callInsn.object())),
                () -> assertEquals("touch", callInsn.methodName()),
                () -> assertFalse(pingContext.targetFunction().getVariables().containsKey("cfg_tmp_v0")),
                () -> assertTrue(assignSourcesByTarget(instructions).values().stream().noneMatch("self"::equals))
        );
    }

    @Test
    void runSkipsCommentStatementsInsideExecutableBodies() throws Exception {
        var prepared = prepareContext(
                "body_insn_comment_statement.gd",
                """
                        class_name BodyInsnCommentStatement
                        extends RefCounted
                        
                        func ping() -> void:
                            # leading
                            pass
                            # trailing
                        """,
                Map.of("BodyInsnCommentStatement", "RuntimeBodyInsnCommentStatement"),
                true
        );
        var pingContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnCommentStatement",
                "ping"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var instructions = allInstructions(pingContext.targetFunction());
        var lineNumberInsn = requireOnlyInstruction(pingContext.targetFunction(), LineNumberInsn.class, typedInstruction -> (LineNumberInsn<Lir>) typedInstruction);

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertEquals(1, countInstructions(instructions, LineNumberInsn.class)),
                () -> assertTrue(lineNumberInsn.lineNumber() > 0),
                () -> assertNotNull(requireOnlyReturnInsn(pingContext.targetFunction()))
        );
    }

    @Test
    void runMaterializesVariantBoundariesAtReturnSlots() throws Exception {
        var prepared = prepareContext(
                "body_insn_return_variant_boundary.gd",
                """
                        class_name BodyInsnReturnVariantBoundary
                        extends RefCounted
                        
                        func ret_any(seed: int) -> Variant:
                            return seed
                        
                        func ret_i(value) -> int:
                            return value
                        
                        func ret_i_explicit(value: Variant) -> int:
                            return value
                        
                        func ret_direct(seed: int) -> int:
                            return seed
                        """,
                Map.of("BodyInsnReturnVariantBoundary", "RuntimeBodyInsnReturnVariantBoundary"),
                true
        );
        var retAnyContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnReturnVariantBoundary",
                "ret_any"
        );
        var retImplicitVariantContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnReturnVariantBoundary",
                "ret_i"
        );
        var retExplicitVariantContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnReturnVariantBoundary",
                "ret_i_explicit"
        );
        var retDirectContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnReturnVariantBoundary",
                "ret_direct"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var retAnyInstructions = allInstructions(retAnyContext.targetFunction());
        var retImplicitVariantInstructions = allInstructions(retImplicitVariantContext.targetFunction());
        var retExplicitVariantInstructions = allInstructions(retExplicitVariantContext.targetFunction());
        var retDirectInstructions = allInstructions(retDirectContext.targetFunction());

        var retAnyInsn = requireOnlyReturnInsn(retAnyContext.targetFunction());
        var retImplicitVariantInsn = requireOnlyReturnInsn(retImplicitVariantContext.targetFunction());
        var retExplicitVariantInsn = requireOnlyReturnInsn(retExplicitVariantContext.targetFunction());
        var retDirectInsn = requireOnlyReturnInsn(retDirectContext.targetFunction());

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertEquals(1, countInstructions(retAnyInstructions, PackVariantInsn.class)),
                () -> assertEquals(0, countInstructions(retAnyInstructions, UnpackVariantInsn.class)),
                () -> assertTrue(packResultIds(retAnyInstructions).contains(LirSlot.useId(retAnyInsn.returnValue()))),
                () -> assertEquals(0, countInstructions(retImplicitVariantInstructions, PackVariantInsn.class)),
                () -> assertEquals(1, countInstructions(retImplicitVariantInstructions, UnpackVariantInsn.class)),
                () -> assertTrue(unpackResultIds(retImplicitVariantInstructions).contains(LirSlot.useId(retImplicitVariantInsn.returnValue()))),
                () -> assertEquals(0, countInstructions(retExplicitVariantInstructions, PackVariantInsn.class)),
                () -> assertEquals(1, countInstructions(retExplicitVariantInstructions, UnpackVariantInsn.class)),
                () -> assertTrue(unpackResultIds(retExplicitVariantInstructions).contains(LirSlot.useId(retExplicitVariantInsn.returnValue()))),
                () -> assertEquals(0, countInstructions(retDirectInstructions, PackVariantInsn.class)),
                () -> assertEquals(0, countInstructions(retDirectInstructions, UnpackVariantInsn.class)),
                () -> assertNotNull(LirSlot.useId(retDirectInsn.returnValue()))
        );
    }

    @Test
    void runMaterializesObjectNullBoundariesForLocalPropertyCallAndReturnRoutes() throws Exception {
        var prepared = prepareContext(
                "body_insn_null_object_boundary.gd",
                """
                        class_name BodyInsnNullObjectBoundary
                        extends RefCounted
                        
                        var payload_obj: Object
                        
                        func take_obj(value: Object) -> Object:
                            return value
                        
                        func ping() -> Object:
                            var local_obj: Object = null
                            payload_obj = null
                            take_obj(null)
                            return local_obj
                        
                        func ret_obj() -> Object:
                            return null
                        """,
                Map.of("BodyInsnNullObjectBoundary", "RuntimeBodyInsnNullObjectBoundary"),
                true
        );
        var pingContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnNullObjectBoundary",
                "ping"
        );
        var retObjContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnNullObjectBoundary",
                "ret_obj"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var pingInstructions = allInstructions(pingContext.targetFunction());
        var retObjInstructions = allInstructions(retObjContext.targetFunction());
        var objectNullIds = literalNullResultIds(pingInstructions);
        var callInsn = requireOnlyInstruction(pingContext.targetFunction(), CallMethodInsn.class, typedInstruction -> (CallMethodInsn<Lir>) typedInstruction);
        var retObjInsn = requireOnlyReturnInsn(retObjContext.targetFunction());

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertEquals(3, objectNullIds.size()),
                () -> assertTrue(objectNullIds.contains(assignSourcesByTarget(pingInstructions).get("local_obj"))),
                () -> assertTrue(objectNullIds.contains(storeValueIdsForProperty(pingInstructions, "payload_obj").getFirst())),
                () -> assertTrue(objectNullIds.contains(onlyVariableOperandId(callInsn.args()))),
                () -> assertEquals(0, countInstructions(pingInstructions, PackVariantInsn.class)),
                () -> assertEquals(0, countInstructions(pingInstructions, UnpackVariantInsn.class)),
                () -> assertEquals(1, countInstructions(retObjInstructions, LiteralNullInsn.class)),
                () -> assertTrue(literalNullResultIds(retObjInstructions).contains(LirSlot.useId(retObjInsn.returnValue())))
        );
    }

    @Test
    void runSkipsSyntheticTerminalMergeStopsWhenLoweringFullyTerminatingIfChains() throws Exception {
        var prepared = prepareContext(
                "body_insn_terminal_merge_stop.gd",
                """
                        class_name BodyInsnTerminalMergeStop
                        extends RefCounted
                        
                        func ping(flag: bool, seed: int) -> int:
                            if flag:
                                return seed
                            else:
                                return seed + 1
                        """,
                Map.of("BodyInsnTerminalMergeStop", "RuntimeBodyInsnTerminalMergeStop"),
                true
        );
        var pingContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnTerminalMergeStop",
                "ping"
        );
        var graph = pingContext.requireFrontendCfgGraph();
        var terminalMergeStopIds = graph.nodes().values().stream()
                .filter(FrontendCfgGraph.StopNode.class::isInstance)
                .map(FrontendCfgGraph.StopNode.class::cast)
                .filter(stopNode -> stopNode.kind() == FrontendCfgGraph.StopKind.TERMINAL_MERGE)
                .map(FrontendCfgGraph.StopNode::id)
                .toList();

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var function = pingContext.targetFunction();
        var returnTerminators = new ArrayList<ReturnInsn<Lir>>();
        for (var block : function) {
            if (block.getTerminator() instanceof ReturnInsn<Lir> returnInsn) {
                returnTerminators.add(returnInsn);
            }
        }

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertEquals(1, terminalMergeStopIds.size()),
                () -> assertNull(function.getBasicBlock(terminalMergeStopIds.getFirst())),
                () -> assertEquals(2, returnTerminators.size()),
                () -> assertTrue(returnTerminators.stream().allMatch(returnInsn -> LirSlot.useId(returnInsn.returnValue()) != null))
        );
    }

    @Test
    void runMaterializesBuiltinAndObjectConstructorsFromPublishedConstructorRoutes() throws Exception {
        var prepared = prepareContext(
                "body_insn_constructor_routes.gd",
                """
                        class_name BodyInsnConstructorRoutes
                        extends RefCounted
                        
                        class Worker:
                            func _init():
                                pass
                        
                        func build_vector() -> Vector3i:
                            return Vector3i(1, 2, 3)
                        
                        func build_float_vector() -> Vector3:
                            return Vector3(11, -2.5, 7)
                        
                        func build_array(source: Array) -> Array:
                            return Array(source)
                        
                        func build_node() -> Node:
                            return Node.new()
                        
                        func build_worker() -> Worker:
                            return Worker.new()
                        """,
                Map.of("BodyInsnConstructorRoutes", "RuntimeBodyInsnConstructorRoutes"),
                true
        );
        var buildVectorContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnConstructorRoutes",
                "build_vector"
        );
        var buildFloatVectorContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnConstructorRoutes",
                "build_float_vector"
        );
        var buildArrayContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnConstructorRoutes",
                "build_array"
        );
        var buildNodeContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnConstructorRoutes",
                "build_node"
        );
        var buildWorkerContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnConstructorRoutes",
                "build_worker"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var vectorInstructions = allInstructions(buildVectorContext.targetFunction());
        var floatVectorInstructions = allInstructions(buildFloatVectorContext.targetFunction());
        var arrayInstructions = allInstructions(buildArrayContext.targetFunction());
        var nodeInstructions = allInstructions(buildNodeContext.targetFunction());
        var workerInstructions = allInstructions(buildWorkerContext.targetFunction());

        var vectorConstructInsn = requireOnlyInstruction(buildVectorContext.targetFunction(), ConstructBuiltinInsn.class, typedInstruction -> (ConstructBuiltinInsn<Lir>) typedInstruction);
        var floatVectorConstructInsn = requireOnlyInstruction(
                buildFloatVectorContext.targetFunction(),
                ConstructBuiltinInsn.class, typedInstruction -> (ConstructBuiltinInsn<Lir>) typedInstruction
        );
        var floatVectorCasts = floatVectorInstructions.stream()
                .filter(CallIntrinsicInsn.class::isInstance)
                .map(typedInstruction -> (CallIntrinsicInsn<Lir>) typedInstruction)
                .toList();
        var floatVectorCtorArgIds = floatVectorConstructInsn.args().stream()
                .map(operand -> assertInstanceOf(LirSlot.class, operand).id())
                .toList();
        var arrayConstructInsn = requireOnlyInstruction(buildArrayContext.targetFunction(), ConstructBuiltinInsn.class, typedInstruction -> (ConstructBuiltinInsn<Lir>) typedInstruction);
        var nodeConstructInsn = requireOnlyInstruction(buildNodeContext.targetFunction(), ConstructObjectInsn.class, typedInstruction -> (ConstructObjectInsn<Lir>) typedInstruction);
        var workerConstructInsn = requireOnlyInstruction(buildWorkerContext.targetFunction(), ConstructObjectInsn.class, typedInstruction -> (ConstructObjectInsn<Lir>) typedInstruction);

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertEquals(1, countInstructions(vectorInstructions, ConstructBuiltinInsn.class)),
                () -> assertEquals(3, vectorConstructInsn.args().size()),
                () -> assertEquals(1, countInstructions(floatVectorInstructions, ConstructBuiltinInsn.class)),
                () -> assertEquals(3, floatVectorConstructInsn.args().size()),
                () -> assertEquals(2, floatVectorCasts.size()),
                () -> assertTrue(floatVectorCasts.stream().allMatch(insn -> insn.intrinsicName().equals("c_int_to_float"))),
                () -> assertTrue(floatVectorCasts.stream().map(LirInstructionOps::resultId).allMatch(floatVectorCtorArgIds::contains)),
                () -> assertTrue(floatVectorCasts.stream().allMatch(insn -> requireIntrinsicResultType(
                        buildFloatVectorContext.targetFunction(),
                        insn
                ).equals(GdFloatType.FLOAT))),
                () -> assertEquals(1, countInstructions(arrayInstructions, ConstructBuiltinInsn.class)),
                () -> assertEquals(1, arrayConstructInsn.args().size()),
                () -> assertEquals(1, countInstructions(nodeInstructions, ConstructObjectInsn.class)),
                () -> assertEquals("Node", nodeConstructInsn.className()),
                () -> assertEquals(0, countInstructions(nodeInstructions, CallMethodInsn.class)),
                () -> assertEquals(1, countInstructions(workerInstructions, ConstructObjectInsn.class)),
                () -> assertTrue(workerConstructInsn.className().contains("Worker")),
                () -> assertEquals(0, countInstructions(workerInstructions, CallMethodInsn.class)),
                () -> assertEquals(0, countInstructions(workerInstructions, PackVariantInsn.class)),
                () -> assertEquals(0, countInstructions(workerInstructions, UnpackVariantInsn.class))
        );
    }

    @Test
    void runLowersUnaryVariantBuiltinConstructorsIntoUnpackVariantInsn() throws Exception {
        var prepared = prepareContext(
                "body_insn_variant_constructor_unpack.gd",
                """
                        class_name BodyInsnVariantConstructorUnpack
                        extends RefCounted
                        
                        func build_int(seed: Variant) -> int:
                            return int(seed)
                        
                        func build_string(seed: Variant) -> String:
                            return String(seed)
                        
                        func build_array(seed: Variant) -> Array:
                            return Array(seed)
                        
                        func build_dictionary(seed: Variant) -> Dictionary:
                            return Dictionary(seed)
                        """,
                Map.of(
                        "BodyInsnVariantConstructorUnpack",
                        "RuntimeBodyInsnVariantConstructorUnpack"
                ),
                true
        );
        var buildIntContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnVariantConstructorUnpack",
                "build_int"
        );
        var buildStringContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnVariantConstructorUnpack",
                "build_string"
        );
        var buildArrayContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnVariantConstructorUnpack",
                "build_array"
        );
        var buildDictionaryContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnVariantConstructorUnpack",
                "build_dictionary"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var intInstructions = allInstructions(buildIntContext.targetFunction());
        var stringInstructions = allInstructions(buildStringContext.targetFunction());
        var arrayInstructions = allInstructions(buildArrayContext.targetFunction());
        var dictionaryInstructions = allInstructions(buildDictionaryContext.targetFunction());

        var intUnpackInsn = requireOnlyInstruction(buildIntContext.targetFunction(), UnpackVariantInsn.class, typedInstruction -> (UnpackVariantInsn<Lir>) typedInstruction);
        var stringUnpackInsn = requireOnlyInstruction(buildStringContext.targetFunction(), UnpackVariantInsn.class, typedInstruction -> (UnpackVariantInsn<Lir>) typedInstruction);
        var arrayUnpackInsn = requireOnlyInstruction(buildArrayContext.targetFunction(), UnpackVariantInsn.class, typedInstruction -> (UnpackVariantInsn<Lir>) typedInstruction);
        var dictionaryUnpackInsn = requireOnlyInstruction(buildDictionaryContext.targetFunction(), UnpackVariantInsn.class, typedInstruction -> (UnpackVariantInsn<Lir>) typedInstruction);

        var intReturnInsn = requireOnlyReturnInsn(buildIntContext.targetFunction());
        var stringReturnInsn = requireOnlyReturnInsn(buildStringContext.targetFunction());
        var arrayReturnInsn = requireOnlyReturnInsn(buildArrayContext.targetFunction());
        var dictionaryReturnInsn = requireOnlyReturnInsn(buildDictionaryContext.targetFunction());

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertEquals(1, countInstructions(intInstructions, UnpackVariantInsn.class)),
                () -> assertEquals(0, countInstructions(intInstructions, ConstructBuiltinInsn.class)),
                () -> assertEquals(LirInstructionOps.resultId(intUnpackInsn), LirSlot.useId(intReturnInsn.returnValue())),
                () -> assertEquals(1, countInstructions(stringInstructions, UnpackVariantInsn.class)),
                () -> assertEquals(0, countInstructions(stringInstructions, ConstructBuiltinInsn.class)),
                () -> assertEquals(LirInstructionOps.resultId(stringUnpackInsn), LirSlot.useId(stringReturnInsn.returnValue())),
                () -> assertEquals(1, countInstructions(arrayInstructions, UnpackVariantInsn.class)),
                () -> assertEquals(0, countInstructions(arrayInstructions, ConstructBuiltinInsn.class)),
                () -> assertEquals(LirInstructionOps.resultId(arrayUnpackInsn), LirSlot.useId(arrayReturnInsn.returnValue())),
                () -> assertEquals(1, countInstructions(dictionaryInstructions, UnpackVariantInsn.class)),
                () -> assertEquals(0, countInstructions(dictionaryInstructions, ConstructBuiltinInsn.class)),
                () -> assertEquals(LirInstructionOps.resultId(dictionaryUnpackInsn), LirSlot.useId(dictionaryReturnInsn.returnValue()))
        );
    }

    @Test
    void runFailsFastWhenParameterizedBuiltinConstructorLosesCallableSignatureMetadata() throws Exception {
        var prepared = prepareContext(
                "body_insn_constructor_missing_signature.gd",
                """
                        class_name BodyInsnConstructorMissingSignature
                        extends RefCounted
                        
                        func build_vector(x: int, y: int, z: int) -> Vector3i:
                            return Vector3i(x, y, z)
                        """,
                Map.of("BodyInsnConstructorMissingSignature", "RuntimeBodyInsnConstructorMissingSignature"),
                true
        );
        var buildVectorContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnConstructorMissingSignature",
                "build_vector"
        );
        var callAnchor = requireSingleCallAnchor(buildVectorContext.requireFrontendCfgGraph());
        var originalResolvedCall = prepared.context().requireAnalysisData().resolvedCalls().get(callAnchor);
        assertNotNull(originalResolvedCall);
        var originalReturnType = Objects.requireNonNull(originalResolvedCall.returnType());

        prepared.context().requireAnalysisData().resolvedCalls().put(
                callAnchor,
                FrontendResolvedCall.resolved(
                        originalResolvedCall.callableName(),
                        originalResolvedCall.callKind(),
                        originalResolvedCall.receiverKind(),
                        originalResolvedCall.ownerKind(),
                        originalResolvedCall.receiverType(),
                        originalReturnType,
                        originalResolvedCall.argumentTypes(),
                        new Object()
                )
        );

        var exception = assertThrows(
                IllegalStateException.class,
                () -> new FrontendLoweringBodyInsnPass().run(prepared.context())
        );

        assertAll(
                () -> assertTrue(exception.getMessage().contains("callable signature metadata"), exception.getMessage()),
                () -> assertTrue(
                        exception.getMessage().contains("required for argument materialization"),
                        exception.getMessage()
                ),
                () -> assertFalse(exception.getMessage().contains("call route is not lowering-ready"), exception.getMessage())
        );
    }

    @Test
    void runUsesPublishedExactBoundaryForExactEngineMethodWithoutReReadingCallableMetadata() throws Exception {
        var prepared = prepareContext(
                "body_insn_exact_engine_metadata_regression.gd",
                """
                        class_name BodyInsnExactEngineMetadataRegression
                        extends Node
                        
                        func attach(child: Node):
                            self.add_child(child)
                        """,
                Map.of("BodyInsnExactEngineMetadataRegression", "RuntimeBodyInsnExactEngineMetadataRegression"),
                true
        );
        var attachContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnExactEngineMetadataRegression",
                "attach"
        );
        var callAnchor = requireSingleCallAnchor(attachContext.requireFrontendCfgGraph());
        var publishedCall = prepared.context().requireAnalysisData().resolvedCalls().get(callAnchor);
        assertNotNull(publishedCall);
        var publishedReturnType = Objects.requireNonNull(publishedCall.returnType());
        var exactBoundary = Objects.requireNonNull(publishedCall.exactCallableBoundary());

        prepared.context().requireAnalysisData().resolvedCalls().put(
                callAnchor,
                FrontendResolvedCall.resolved(
                        publishedCall.callableName(),
                        publishedCall.callKind(),
                        publishedCall.receiverKind(),
                        publishedCall.ownerKind(),
                        publishedCall.receiverType(),
                        publishedReturnType,
                        publishedCall.argumentTypes(),
                        new Object(),
                        exactBoundary
                )
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var callInsn = requireOnlyInstruction(attachContext.targetFunction(), CallMethodInsn.class, typedInstruction -> (CallMethodInsn<Lir>) typedInstruction);
        var instructions = allInstructions(attachContext.targetFunction());
        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertEquals("add_child", callInsn.methodName()),
                () -> assertEquals("self", LirSlot.useId(callInsn.object())),
                () -> assertEquals(1, callInsn.args().size()),
                () -> assertEquals(0, countInstructions(instructions, PackVariantInsn.class)),
                () -> assertEquals(0, countInstructions(instructions, UnpackVariantInsn.class))
        );
    }

    @Test
    void runFailsFastWhenExactInstanceCallLosesPublishedCallableBoundary() throws Exception {
        var prepared = prepareContext(
                "body_insn_exact_engine_metadata_missing_boundary.gd",
                """
                        class_name BodyInsnExactEngineMetadataMissingBoundary
                        extends Node
                        
                        func attach(child: Node):
                            self.add_child(child)
                        """,
                Map.of("BodyInsnExactEngineMetadataMissingBoundary", "RuntimeBodyInsnExactEngineMetadataMissingBoundary"),
                true
        );
        var attachContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnExactEngineMetadataMissingBoundary",
                "attach"
        );
        var callAnchor = requireSingleCallAnchor(attachContext.requireFrontendCfgGraph());
        var publishedCall = prepared.context().requireAnalysisData().resolvedCalls().get(callAnchor);
        assertNotNull(publishedCall);
        assertNotNull(publishedCall.exactCallableBoundary());
        var publishedReturnType = Objects.requireNonNull(publishedCall.returnType());

        prepared.context().requireAnalysisData().resolvedCalls().put(
                callAnchor,
                FrontendResolvedCall.resolved(
                        publishedCall.callableName(),
                        publishedCall.callKind(),
                        publishedCall.receiverKind(),
                        publishedCall.ownerKind(),
                        publishedCall.receiverType(),
                        publishedReturnType,
                        publishedCall.argumentTypes(),
                        publishedCall.declarationSite()
                )
        );

        var exception = assertThrows(
                IllegalStateException.class,
                () -> new FrontendLoweringBodyInsnPass().run(prepared.context())
        );

        assertAll(
                () -> assertTrue(
                        exception.getMessage().contains("missing published callable boundary metadata"),
                        exception.getMessage()
                ),
                () -> assertTrue(
                        exception.getMessage().contains("required for argument materialization"),
                        exception.getMessage()
                ),
                () -> assertFalse(
                        exception.getMessage().contains("callable signature metadata"),
                        exception.getMessage()
                )
        );
    }

    @Test
    void runUsesPublishedExactBoundaryAcrossExtensionMetadataFamiliesWithoutReReadingRawMetadata() throws Exception {
        var prepared = prepareContext(
                "body_insn_exact_engine_metadata_families.gd",
                """
                        class_name BodyInsnExactEngineMetadataFamilies
                        extends RefCounted
                        
                        func enum_case(holder: Node, child: Node):
                            holder.add_child(child)
                        
                        func bitfield_case(holder: Node):
                            holder.set_process_thread_messages(0)
                        
                        func typedarray_case(mesh: ArrayMesh, arrays: Array):
                            mesh.add_surface_from_arrays(0, arrays)
                        """,
                Map.of("BodyInsnExactEngineMetadataFamilies", "RuntimeBodyInsnExactEngineMetadataFamilies"),
                true
        );
        var enumContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnExactEngineMetadataFamilies",
                "enum_case"
        );
        var bitfieldContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnExactEngineMetadataFamilies",
                "bitfield_case"
        );
        var typedarrayContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnExactEngineMetadataFamilies",
                "typedarray_case"
        );
        var enumAnchor = requireSingleCallAnchor(enumContext.requireFrontendCfgGraph());
        var bitfieldAnchor = requireSingleCallAnchor(bitfieldContext.requireFrontendCfgGraph());
        var typedarrayAnchor = requireSingleCallAnchor(typedarrayContext.requireFrontendCfgGraph());
        var enumCall = Objects.requireNonNull(
                prepared.context().requireAnalysisData().resolvedCalls().get(enumAnchor),
                "Missing resolved call for enum metadata anchor"
        );
        var bitfieldCall = Objects.requireNonNull(
                prepared.context().requireAnalysisData().resolvedCalls().get(bitfieldAnchor),
                "Missing resolved call for bitfield metadata anchor"
        );
        var typedarrayCall = Objects.requireNonNull(
                prepared.context().requireAnalysisData().resolvedCalls().get(typedarrayAnchor),
                "Missing resolved call for typedarray metadata anchor"
        );

        // Replace raw declaration metadata with opaque markers. Successful lowering after this point
        // proves the exact routes are consuming the published boundary instead of reparsing metadata.
        prepared.context().requireAnalysisData().resolvedCalls().put(
                enumAnchor,
                FrontendResolvedCall.resolved(
                        enumCall.callableName(),
                        enumCall.callKind(),
                        enumCall.receiverKind(),
                        enumCall.ownerKind(),
                        enumCall.receiverType(),
                        Objects.requireNonNull(enumCall.returnType()),
                        enumCall.argumentTypes(),
                        new Object(),
                        Objects.requireNonNull(enumCall.exactCallableBoundary())
                )
        );
        prepared.context().requireAnalysisData().resolvedCalls().put(
                bitfieldAnchor,
                FrontendResolvedCall.resolved(
                        bitfieldCall.callableName(),
                        bitfieldCall.callKind(),
                        bitfieldCall.receiverKind(),
                        bitfieldCall.ownerKind(),
                        bitfieldCall.receiverType(),
                        Objects.requireNonNull(bitfieldCall.returnType()),
                        bitfieldCall.argumentTypes(),
                        new Object(),
                        Objects.requireNonNull(bitfieldCall.exactCallableBoundary())
                )
        );
        prepared.context().requireAnalysisData().resolvedCalls().put(
                typedarrayAnchor,
                FrontendResolvedCall.resolved(
                        typedarrayCall.callableName(),
                        typedarrayCall.callKind(),
                        typedarrayCall.receiverKind(),
                        typedarrayCall.ownerKind(),
                        typedarrayCall.receiverType(),
                        Objects.requireNonNull(typedarrayCall.returnType()),
                        typedarrayCall.argumentTypes(),
                        new Object(),
                        Objects.requireNonNull(typedarrayCall.exactCallableBoundary())
                )
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var enumCallInsn = requireOnlyInstruction(enumContext.targetFunction(), CallMethodInsn.class, typedInstruction -> (CallMethodInsn<Lir>) typedInstruction);
        var bitfieldCallInsn = requireOnlyInstruction(bitfieldContext.targetFunction(), CallMethodInsn.class, typedInstruction -> (CallMethodInsn<Lir>) typedInstruction);
        var typedarrayCallInsn = requireOnlyInstruction(typedarrayContext.targetFunction(), CallMethodInsn.class, typedInstruction -> (CallMethodInsn<Lir>) typedInstruction);
        var enumInstructions = allInstructions(enumContext.targetFunction());
        var bitfieldInstructions = allInstructions(bitfieldContext.targetFunction());
        var typedarrayInstructions = allInstructions(typedarrayContext.targetFunction());

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertEquals("add_child", enumCallInsn.methodName()),
                () -> assertEquals(1, enumCallInsn.args().size()),
                () -> assertEquals(0, countInstructions(enumInstructions, PackVariantInsn.class)),
                () -> assertEquals(0, countInstructions(enumInstructions, UnpackVariantInsn.class)),
                () -> assertEquals("set_process_thread_messages", bitfieldCallInsn.methodName()),
                () -> assertEquals(1, bitfieldCallInsn.args().size()),
                () -> assertEquals(0, countInstructions(bitfieldInstructions, PackVariantInsn.class)),
                () -> assertEquals(0, countInstructions(bitfieldInstructions, UnpackVariantInsn.class)),
                () -> assertEquals("add_surface_from_arrays", typedarrayCallInsn.methodName()),
                () -> assertEquals(2, typedarrayCallInsn.args().size()),
                () -> assertEquals(0, countInstructions(typedarrayInstructions, PackVariantInsn.class)),
                () -> assertEquals(0, countInstructions(typedarrayInstructions, UnpackVariantInsn.class))
        );
    }

    @Test
    void runFailsFastWhenSyntheticDynamicFallbackDoesNotUseInstanceReceiverRoute() throws Exception {
        var prepared = prepareContext(
                "body_insn_dynamic_call_invalid_route.gd",
                """
                        class_name BodyInsnDynamicCallInvalidRoute
                        extends RefCounted
                        
                        func build_vector(x: int, y: int, z: int) -> Vector3i:
                            return Vector3i(x, y, z)
                        """,
                Map.of("BodyInsnDynamicCallInvalidRoute", "RuntimeBodyInsnDynamicCallInvalidRoute"),
                true
        );
        var buildVectorContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnDynamicCallInvalidRoute",
                "build_vector"
        );
        var callAnchor = requireSingleCallAnchor(buildVectorContext.requireFrontendCfgGraph());
        var originalResolvedCall = prepared.context().requireAnalysisData().resolvedCalls().get(callAnchor);
        assertNotNull(originalResolvedCall);

        prepared.context().requireAnalysisData().resolvedCalls().put(
                callAnchor,
                FrontendResolvedCall.dynamic(
                        originalResolvedCall.callableName(),
                        FrontendReceiverKind.TYPE_META,
                        originalResolvedCall.ownerKind(),
                        originalResolvedCall.receiverType(),
                        originalResolvedCall.argumentTypes(),
                        originalResolvedCall.declarationSite(),
                        "synthetic non-instance dynamic route"
                )
        );

        var exception = assertThrows(
                IllegalStateException.class,
                () -> new FrontendLoweringBodyInsnPass().run(prepared.context())
        );

        assertAll(
                () -> assertTrue(exception.getMessage().contains("instance receiver route"), exception.getMessage()),
                () -> assertTrue(exception.getMessage().contains("TYPE_META"), exception.getMessage()),
                () -> assertFalse(exception.getMessage().contains("call route is not lowering-ready"), exception.getMessage())
        );
    }

    @Test
    void runLowersTypeMetaStaticHeadMemberLoadsIntoLoadStaticInsn() throws Exception {
        var prepared = prepareContext(
                "body_insn_type_meta_static_head.gd",
                """
                        class_name BodyInsnTypeMetaStaticHead
                        extends RefCounted
                        
                        func zero_length() -> float:
                            return Vector3.ZERO.length()
                        
                        func red() -> Color:
                            return Color.RED
                        """,
                Map.of("BodyInsnTypeMetaStaticHead", "RuntimeBodyInsnTypeMetaStaticHead"),
                true
        );
        var zeroLengthContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnTypeMetaStaticHead",
                "zero_length"
        );
        var redContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnTypeMetaStaticHead",
                "red"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var zeroLengthInstructions = allInstructions(zeroLengthContext.targetFunction());
        var redInstructions = allInstructions(redContext.targetFunction());
        var zeroLengthStaticLoad = requireOnlyInstruction(zeroLengthContext.targetFunction(), LoadStaticInsn.class, typedInstruction -> (LoadStaticInsn<Lir>) typedInstruction);
        var zeroLengthCall = requireOnlyInstruction(zeroLengthContext.targetFunction(), CallMethodInsn.class, typedInstruction -> (CallMethodInsn<Lir>) typedInstruction);
        var redStaticLoad = requireOnlyInstruction(redContext.targetFunction(), LoadStaticInsn.class, typedInstruction -> (LoadStaticInsn<Lir>) typedInstruction);

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertEquals(1, countInstructions(zeroLengthInstructions, LoadStaticInsn.class)),
                () -> assertEquals("Vector3", zeroLengthStaticLoad.className()),
                () -> assertEquals("ZERO", zeroLengthStaticLoad.staticName()),
                () -> assertEquals(1, countInstructions(zeroLengthInstructions, CallMethodInsn.class)),
                () -> assertEquals("length", zeroLengthCall.methodName()),
                () -> assertEquals(0, countInstructions(zeroLengthInstructions, LoadPropertyInsn.class)),
                () -> assertEquals(1, countInstructions(redInstructions, LoadStaticInsn.class)),
                () -> assertEquals("Color", redStaticLoad.className()),
                () -> assertEquals("RED", redStaticLoad.staticName()),
                () -> assertEquals(0, countInstructions(redInstructions, LoadPropertyInsn.class)),
                () -> assertEquals(0, countInstructions(redInstructions, CallMethodInsn.class))
        );
    }

    @Test
    void runLowersBuiltinInstancePropertyReadsIntoLoadPropertyInsn() throws Exception {
        var prepared = prepareContext(
                "body_insn_builtin_property_read.gd",
                """
                        class_name BodyInsnBuiltinPropertyRead
                        extends RefCounted
                        
                        func axis_x(vector: Vector3) -> float:
                            return vector.x
                        
                        func constructed_y() -> float:
                            return Vector3(1.0, 2.0, 3.0).y
                        """,
                Map.of("BodyInsnBuiltinPropertyRead", "RuntimeBodyInsnBuiltinPropertyRead"),
                true
        );
        var axisContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnBuiltinPropertyRead",
                "axis_x"
        );
        var constructedContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnBuiltinPropertyRead",
                "constructed_y"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var axisInstructions = allInstructions(axisContext.targetFunction());
        var axisLoad = requireOnlyInstruction(axisContext.targetFunction(), LoadPropertyInsn.class, typedInstruction -> (LoadPropertyInsn<Lir>) typedInstruction);
        var axisReturn = requireOnlyReturnInsn(axisContext.targetFunction());

        var constructedInstructions = allInstructions(constructedContext.targetFunction());
        var constructedLoad = requireOnlyInstruction(constructedContext.targetFunction(), LoadPropertyInsn.class, typedInstruction -> (LoadPropertyInsn<Lir>) typedInstruction);
        var constructedConstruct = requireOnlyInstruction(constructedContext.targetFunction(), ConstructBuiltinInsn.class, typedInstruction -> (ConstructBuiltinInsn<Lir>) typedInstruction);
        var constructedReturn = requireOnlyReturnInsn(constructedContext.targetFunction());

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertEquals(1, countInstructions(axisInstructions, LoadPropertyInsn.class)),
                () -> assertEquals("x", axisLoad.propertyName()),
                () -> assertEquals(LirInstructionOps.resultId(axisLoad), LirSlot.useId(axisReturn.returnValue())),
                () -> assertEquals(0, countInstructions(axisInstructions, ConstructBuiltinInsn.class)),
                () -> assertEquals(0, countInstructions(axisInstructions, PackVariantInsn.class)),
                () -> assertEquals(0, countInstructions(axisInstructions, UnpackVariantInsn.class)),
                () -> assertEquals(1, countInstructions(constructedInstructions, ConstructBuiltinInsn.class)),
                () -> assertEquals(1, countInstructions(constructedInstructions, LoadPropertyInsn.class)),
                () -> assertEquals(3, constructedConstruct.args().size()),
                () -> assertEquals("y", constructedLoad.propertyName()),
                () -> assertEquals(LirInstructionOps.resultId(constructedConstruct), LirSlot.useId(constructedLoad.object())),
                () -> assertEquals(LirInstructionOps.resultId(constructedLoad), LirSlot.useId(constructedReturn.returnValue())),
                () -> assertEquals(0, countInstructions(constructedInstructions, CallMethodInsn.class)),
                () -> assertEquals(0, countInstructions(constructedInstructions, PackVariantInsn.class)),
                () -> assertEquals(0, countInstructions(constructedInstructions, UnpackVariantInsn.class))
        );
    }

    @Test
    void runLowersBareAndReceiverSignalReadsIntoConstructSignalInsn() throws Exception {
        var prepared = prepareContext(
                "body_insn_signal_value_read.gd",
                """
                        class_name BodyInsnSignalValueRead
                        extends Node
                        
                        signal pinged
                        
                        func copy_bare() -> Signal:
                            return pinged
                        
                        func copy_self() -> Signal:
                            return self.pinged
                        
                        func copy_other(other: BodyInsnSignalValueRead) -> Signal:
                            return other.pinged
                        """,
                Map.of("BodyInsnSignalValueRead", "RuntimeBodyInsnSignalValueRead"),
                true
        );
        var bareContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnSignalValueRead",
                "copy_bare"
        );
        var selfContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnSignalValueRead",
                "copy_self"
        );
        var otherContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnSignalValueRead",
                "copy_other"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var bareConstruct = requireOnlyInstruction(bareContext.targetFunction(), ConstructSignalInsn.class, typedInstruction -> (ConstructSignalInsn<Lir>) typedInstruction);
        var selfConstruct = requireOnlyInstruction(selfContext.targetFunction(), ConstructSignalInsn.class, typedInstruction -> (ConstructSignalInsn<Lir>) typedInstruction);
        var otherConstruct = requireOnlyInstruction(otherContext.targetFunction(), ConstructSignalInsn.class, typedInstruction -> (ConstructSignalInsn<Lir>) typedInstruction);
        var otherLiveAssert = requireOnlyInstruction(otherContext.targetFunction(), AssertObjectLiveInsn.class, typedInstruction -> (AssertObjectLiveInsn<Lir>) typedInstruction);

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors(), prepared.diagnostics().snapshot()::toString),
                () -> assertEquals("self", LirSlot.useId(bareConstruct.receiver())),
                () -> assertEquals("pinged", bareConstruct.signalName()),
                () -> assertEquals(0, countInstructions(allInstructions(bareContext.targetFunction()), AssertObjectLiveInsn.class)),
                () -> assertEquals(0, countInstructions(allInstructions(bareContext.targetFunction()), LoadPropertyInsn.class)),
                () -> assertEquals("self", LirSlot.useId(selfConstruct.receiver())),
                () -> assertEquals("pinged", selfConstruct.signalName()),
                () -> assertEquals(0, countInstructions(allInstructions(selfContext.targetFunction()), AssertObjectLiveInsn.class)),
                () -> assertEquals(0, countInstructions(allInstructions(selfContext.targetFunction()), LoadPropertyInsn.class)),
                () -> assertEquals("pinged", otherConstruct.signalName()),
                () -> assertEquals(LirSlot.useId(otherLiveAssert.object()), LirSlot.useId(otherConstruct.receiver())),
                () -> assertNotEquals("self", LirSlot.useId(otherConstruct.receiver())),
                () -> assertEquals(0, countInstructions(allInstructions(otherContext.targetFunction()), LoadPropertyInsn.class))
        );
    }

    @Test
    void runSkipsLiveAssertWhenSignalReceiverIsRefCounted() throws Exception {
        var prepared = prepareContext(
                "body_insn_signal_value_read_refcounted.gd",
                """
                        class_name BodyInsnSignalValueReadRefCounted
                        extends RefCounted
                        
                        signal pinged
                        
                        func copy_other(other: BodyInsnSignalValueReadRefCounted) -> Signal:
                            return other.pinged
                        """,
                Map.of("BodyInsnSignalValueReadRefCounted", "RuntimeBodyInsnSignalValueReadRefCounted"),
                true
        );
        var otherContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnSignalValueReadRefCounted",
                "copy_other"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var otherConstruct = requireOnlyInstruction(otherContext.targetFunction(), ConstructSignalInsn.class, typedInstruction -> (ConstructSignalInsn<Lir>) typedInstruction);

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors(), prepared.diagnostics().snapshot()::toString),
                () -> assertEquals("pinged", otherConstruct.signalName()),
                () -> assertEquals(0, countInstructions(allInstructions(otherContext.targetFunction()), AssertObjectLiveInsn.class)),
                () -> assertEquals(0, countInstructions(allInstructions(otherContext.targetFunction()), LoadPropertyInsn.class))
        );
    }

    @Test
    void runLowersLocalSignalStoreIntoConstructSignalThenAssign() throws Exception {
        var prepared = prepareContext(
                "body_insn_signal_value_local_store.gd",
                """
                        class_name BodyInsnSignalValueLocalStore
                        extends Node
                        
                        signal pinged
                        
                        func copy_untyped(other: BodyInsnSignalValueLocalStore) -> void:
                            var s = other.pinged
                        
                        func copy_typed(other: BodyInsnSignalValueLocalStore) -> void:
                            var typed: Signal = other.pinged
                        """,
                Map.of("BodyInsnSignalValueLocalStore", "RuntimeBodyInsnSignalValueLocalStore"),
                true
        );
        var untypedContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnSignalValueLocalStore",
                "copy_untyped"
        );
        var typedContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnSignalValueLocalStore",
                "copy_typed"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var untypedInstructions = allInstructions(untypedContext.targetFunction());
        var typedInstructions = allInstructions(typedContext.targetFunction());
        var untypedConstruct = requireOnlyInstruction(untypedContext.targetFunction(), ConstructSignalInsn.class, typedInstruction -> (ConstructSignalInsn<Lir>) typedInstruction);
        var typedConstruct = requireOnlyInstruction(typedContext.targetFunction(), ConstructSignalInsn.class, typedInstruction -> (ConstructSignalInsn<Lir>) typedInstruction);
        var untypedLiveAssert = requireOnlyInstruction(untypedContext.targetFunction(), AssertObjectLiveInsn.class, typedInstruction -> (AssertObjectLiveInsn<Lir>) typedInstruction);
        var typedLiveAssert = requireOnlyInstruction(typedContext.targetFunction(), AssertObjectLiveInsn.class, typedInstruction -> (AssertObjectLiveInsn<Lir>) typedInstruction);
        var untypedPack = requireOnlyInstruction(untypedContext.targetFunction(), PackVariantInsn.class, typedInstruction -> (PackVariantInsn<Lir>) typedInstruction);

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors(), prepared.diagnostics().snapshot()::toString),
                () -> assertEquals("pinged", untypedConstruct.signalName()),
                () -> assertEquals(LirSlot.useId(untypedLiveAssert.object()), LirSlot.useId(untypedConstruct.receiver())),
                () -> assertNotEquals("self", LirSlot.useId(untypedConstruct.receiver())),
                () -> assertEquals(LirInstructionOps.resultId(untypedConstruct), LirSlot.useId(untypedPack.value())),
                () -> assertEquals(LirInstructionOps.resultId(untypedPack), assignSourcesByTarget(untypedInstructions).get("s")),
                () -> assertEquals(0, countInstructions(untypedInstructions, LoadPropertyInsn.class)),
                () -> assertEquals("pinged", typedConstruct.signalName()),
                () -> assertEquals(LirSlot.useId(typedLiveAssert.object()), LirSlot.useId(typedConstruct.receiver())),
                () -> assertNotEquals("self", LirSlot.useId(typedConstruct.receiver())),
                () -> assertEquals(LirInstructionOps.resultId(typedConstruct), assignSourcesByTarget(typedInstructions).get("typed")),
                () -> assertEquals(0, countInstructions(typedInstructions, PackVariantInsn.class)),
                () -> assertEquals(0, countInstructions(typedInstructions, LoadPropertyInsn.class))
        );
    }

    @Test
    void runLowersInheritedEngineSignalReadIntoConstructSignalInsn() throws Exception {
        var prepared = prepareContext(
                "body_insn_engine_signal_value_read.gd",
                """
                        class_name BodyInsnEngineSignalValueRead
                        extends Node
                        
                        func copy_ready(n: Node) -> Signal:
                            return n.ready
                        """,
                Map.of("BodyInsnEngineSignalValueRead", "RuntimeBodyInsnEngineSignalValueRead"),
                true
        );
        var copyContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnEngineSignalValueRead",
                "copy_ready"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var construct = requireOnlyInstruction(copyContext.targetFunction(), ConstructSignalInsn.class, typedInstruction -> (ConstructSignalInsn<Lir>) typedInstruction);
        var liveAssert = requireOnlyInstruction(copyContext.targetFunction(), AssertObjectLiveInsn.class, typedInstruction -> (AssertObjectLiveInsn<Lir>) typedInstruction);

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors(), prepared.diagnostics().snapshot()::toString),
                () -> assertEquals("ready", construct.signalName()),
                () -> assertEquals(LirSlot.useId(liveAssert.object()), LirSlot.useId(construct.receiver())),
                () -> assertNotEquals("self", LirSlot.useId(construct.receiver())),
                () -> assertEquals(0, countInstructions(allInstructions(copyContext.targetFunction()), LoadPropertyInsn.class))
        );
    }

    @Test
    void runKeepsDynamicSignalMemberOnOrdinaryMemberLoadRoute() throws Exception {
        var prepared = prepareContext(
                "body_insn_dynamic_signal_member_read.gd",
                """
                        class_name BodyInsnDynamicSignalMemberRead
                        extends RefCounted
                        
                        func marker(host: Variant) -> Variant:
                            return host.pinged
                        """,
                Map.of("BodyInsnDynamicSignalMemberRead", "RuntimeBodyInsnDynamicSignalMemberRead"),
                true
        );
        var markerContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnDynamicSignalMemberRead",
                "marker"
        );
        var memberLoad = requireSingleMemberLoadItem(markerContext.requireFrontendCfgGraph(), "pinged");
        prepared.context().requireAnalysisData().resolvedMembers().put(
                memberLoad.anchor(),
                FrontendResolvedMember.dynamic(
                        "pinged",
                        FrontendBindingKind.SIGNAL,
                        FrontendReceiverKind.INSTANCE,
                        ScopeOwnerKind.GDCC,
                        GdVariantType.VARIANT,
                        "synthetic dynamic signal member",
                        "synthetic dynamic signal member"
                )
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors(), prepared.diagnostics().snapshot()::toString),
                () -> assertEquals(0, countInstructions(allInstructions(markerContext.targetFunction()), ConstructSignalInsn.class)),
                () -> assertEquals(1, countInstructions(allInstructions(markerContext.targetFunction()), VariantGetNamedInsn.class))
        );
    }

    @Test
    void runLowersBareAndReceiverMethodReferencesIntoConstructCallableInsn() throws Exception {
        var prepared = prepareContext(
                "body_insn_method_reference.gd",
                """
                        class_name BodyInsnMethodReference
                        extends Node
                        
                        func _handler():
                            pass
                        
                        func copy_bare() -> Callable:
                            return _handler
                        
                        func copy_self() -> Callable:
                            return self._handler
                        
                        func copy_other(other: BodyInsnMethodReference) -> Callable:
                            return other._handler
                        """,
                Map.of("BodyInsnMethodReference", "RuntimeBodyInsnMethodReference"),
                true
        );
        var bareContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnMethodReference",
                "copy_bare"
        );
        var selfContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnMethodReference",
                "copy_self"
        );
        var otherContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnMethodReference",
                "copy_other"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var bareConstruct = requireOnlyInstruction(bareContext.targetFunction(), ConstructCallableInsn.class, typedInstruction -> (ConstructCallableInsn<Lir>) typedInstruction);
        var selfConstruct = requireOnlyInstruction(selfContext.targetFunction(), ConstructCallableInsn.class, typedInstruction -> (ConstructCallableInsn<Lir>) typedInstruction);
        var otherConstruct = requireOnlyInstruction(otherContext.targetFunction(), ConstructCallableInsn.class, typedInstruction -> (ConstructCallableInsn<Lir>) typedInstruction);
        var otherLiveAssert = requireOnlyInstruction(otherContext.targetFunction(), AssertObjectLiveInsn.class, typedInstruction -> (AssertObjectLiveInsn<Lir>) typedInstruction);

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors(), prepared.diagnostics().snapshot()::toString),
                () -> assertEquals("self", LirSlot.useId(bareConstruct.receiver())),
                () -> assertEquals("_handler", bareConstruct.methodName()),
                () -> assertEquals(0, countInstructions(allInstructions(bareContext.targetFunction()), AssertObjectLiveInsn.class)),
                () -> assertEquals(0, countInstructions(allInstructions(bareContext.targetFunction()), LoadPropertyInsn.class)),
                () -> assertEquals("self", LirSlot.useId(selfConstruct.receiver())),
                () -> assertEquals("_handler", selfConstruct.methodName()),
                () -> assertEquals(0, countInstructions(allInstructions(selfContext.targetFunction()), AssertObjectLiveInsn.class)),
                () -> assertEquals(0, countInstructions(allInstructions(selfContext.targetFunction()), LoadPropertyInsn.class)),
                () -> assertEquals("_handler", otherConstruct.methodName()),
                () -> assertEquals(LirSlot.useId(otherLiveAssert.object()), LirSlot.useId(otherConstruct.receiver())),
                () -> assertNotEquals("self", LirSlot.useId(otherConstruct.receiver())),
                () -> assertEquals(0, countInstructions(allInstructions(otherContext.targetFunction()), LoadPropertyInsn.class))
        );
    }

    @Test
    void runSkipsLiveAssertWhenCallableReceiverIsRefCounted() throws Exception {
        var prepared = prepareContext(
                "body_insn_method_reference_refcounted.gd",
                """
                        class_name BodyInsnMethodReferenceRefCounted
                        extends RefCounted
                        
                        func _handler():
                            pass
                        
                        func copy_other(other: BodyInsnMethodReferenceRefCounted) -> Callable:
                            return other._handler
                        """,
                Map.of("BodyInsnMethodReferenceRefCounted", "RuntimeBodyInsnMethodReferenceRefCounted"),
                true
        );
        var otherContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnMethodReferenceRefCounted",
                "copy_other"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var otherConstruct = requireOnlyInstruction(otherContext.targetFunction(), ConstructCallableInsn.class, typedInstruction -> (ConstructCallableInsn<Lir>) typedInstruction);

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors(), prepared.diagnostics().snapshot()::toString),
                () -> assertEquals("_handler", otherConstruct.methodName()),
                () -> assertEquals(0, countInstructions(allInstructions(otherContext.targetFunction()), AssertObjectLiveInsn.class)),
                () -> assertEquals(0, countInstructions(allInstructions(otherContext.targetFunction()), LoadPropertyInsn.class))
        );
    }

    @Test
    void runLowersBuiltinInstanceMethodReferenceIntoConstructCallableWithoutLiveAssert() throws Exception {
        var prepared = prepareContext(
                "body_insn_builtin_method_reference.gd",
                """
                        class_name BodyInsnBuiltinMethodReference
                        extends Node
                        
                        func copy_abs(vec: Vector2) -> Callable:
                            return vec.abs
                        """,
                Map.of("BodyInsnBuiltinMethodReference", "RuntimeBodyInsnBuiltinMethodReference"),
                true
        );
        var copyContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnBuiltinMethodReference",
                "copy_abs"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var construct = requireOnlyInstruction(copyContext.targetFunction(), ConstructCallableInsn.class, typedInstruction -> (ConstructCallableInsn<Lir>) typedInstruction);

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors(), prepared.diagnostics().snapshot()::toString),
                () -> assertEquals("abs", construct.methodName()),
                () -> assertNotEquals("self", LirSlot.useId(construct.receiver())),
                () -> assertEquals(0, countInstructions(allInstructions(copyContext.targetFunction()), AssertObjectLiveInsn.class)),
                () -> assertEquals(0, countInstructions(allInstructions(copyContext.targetFunction()), LoadPropertyInsn.class))
        );
    }

    @Test
    void runLowersQualifiedAndBareStaticMethodReferencesIntoStandaloneCallable() throws Exception {
        var prepared = prepareContext(
                "body_insn_static_method_reference.gd",
                """
                        class_name BodyInsnStaticMethodReference
                        extends Node
                        
                        static func make_static():
                            return 1
                        
                        func copy_qualified() -> Callable:
                            return BodyInsnStaticMethodReference.make_static
                        
                        func copy_bare() -> Callable:
                            return make_static
                        """,
                Map.of("BodyInsnStaticMethodReference", "RuntimeBodyInsnStaticMethodReference"),
                true
        );
        var qualifiedContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnStaticMethodReference",
                "copy_qualified"
        );
        var bareContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnStaticMethodReference",
                "copy_bare"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var qualified = requireOnlyInstruction(qualifiedContext.targetFunction(), ConstructStandaloneCallableInsn.class, typedInstruction -> (ConstructStandaloneCallableInsn<Lir>) typedInstruction);
        var bare = requireOnlyInstruction(bareContext.targetFunction(), ConstructStandaloneCallableInsn.class, typedInstruction -> (ConstructStandaloneCallableInsn<Lir>) typedInstruction);

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors(), prepared.diagnostics().snapshot()::toString),
                () -> assertEquals(StandaloneCallableKind.STATIC_GDCC, qualified.kind()),
                () -> assertEquals("RuntimeBodyInsnStaticMethodReference", qualified.ownerName()),
                () -> assertEquals("make_static", qualified.callableName()),
                () -> assertEquals(StandaloneCallableKind.STATIC_GDCC, bare.kind()),
                () -> assertEquals("RuntimeBodyInsnStaticMethodReference", bare.ownerName()),
                () -> assertEquals("make_static", bare.callableName())
        );
    }

    @Test
    void runLowersInheritedStaticMethodReferencesThroughDeclaringOwner() throws Exception {
        var prepared = prepareContext(
                List.of(
                        new SourceFixture(
                                "body_insn_inherited_static_parent.gd",
                                """
                                        class_name BodyInsnInheritedStaticParent
                                        extends Node
                                        
                                        static func make_static():
                                            return 1
                                        """
                        ),
                        new SourceFixture(
                                "body_insn_inherited_static_child.gd",
                                """
                                        class_name BodyInsnInheritedStaticChild
                                        extends BodyInsnInheritedStaticParent
                                        
                                        func copy_qualified() -> Callable:
                                            return BodyInsnInheritedStaticChild.make_static
                                        
                                        func copy_bare() -> Callable:
                                            return make_static
                                        """
                        )
                ),
                Map.of(
                        "BodyInsnInheritedStaticParent", "RuntimeBodyInsnInheritedStaticParent",
                        "BodyInsnInheritedStaticChild", "RuntimeBodyInsnInheritedStaticChild"
                ),
                true
        );
        var qualifiedContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnInheritedStaticChild",
                "copy_qualified"
        );
        var bareContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnInheritedStaticChild",
                "copy_bare"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var qualified = requireOnlyInstruction(qualifiedContext.targetFunction(), ConstructStandaloneCallableInsn.class, typedInstruction -> (ConstructStandaloneCallableInsn<Lir>) typedInstruction);
        var bare = requireOnlyInstruction(bareContext.targetFunction(), ConstructStandaloneCallableInsn.class, typedInstruction -> (ConstructStandaloneCallableInsn<Lir>) typedInstruction);

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors(), prepared.diagnostics().snapshot()::toString),
                () -> assertEquals(StandaloneCallableKind.STATIC_GDCC, qualified.kind()),
                () -> assertEquals("RuntimeBodyInsnInheritedStaticParent", qualified.ownerName()),
                () -> assertEquals("make_static", qualified.callableName()),
                () -> assertEquals(StandaloneCallableKind.STATIC_GDCC, bare.kind()),
                () -> assertEquals("RuntimeBodyInsnInheritedStaticParent", bare.ownerName()),
                () -> assertEquals("make_static", bare.callableName())
        );
    }

    @Test
    void runLowersQualifiedEngineStaticMethodReferenceIntoStandaloneCallable() throws Exception {
        var prepared = prepareContext(
                "body_insn_engine_static_method_reference.gd",
                """
                        class_name BodyInsnEngineStaticMethodReference
                        extends Node
                        
                        func copy_parse() -> Callable:
                            return JSON.parse_string
                        """,
                Map.of("BodyInsnEngineStaticMethodReference", "RuntimeBodyInsnEngineStaticMethodReference"),
                true
        );
        var copyContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnEngineStaticMethodReference",
                "copy_parse"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var construct = requireOnlyInstruction(copyContext.targetFunction(), ConstructStandaloneCallableInsn.class, typedInstruction -> (ConstructStandaloneCallableInsn<Lir>) typedInstruction);

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors(), prepared.diagnostics().snapshot()::toString),
                () -> assertEquals(StandaloneCallableKind.STATIC_ENGINE, construct.kind()),
                () -> assertEquals("JSON", construct.ownerName()),
                () -> assertEquals("parse_string", construct.callableName())
        );
    }

    @Test
    void runLowersBareUtilityFunctionReferenceIntoStandaloneCallable() throws Exception {
        var prepared = prepareContext(
                "body_insn_utility_function_reference.gd",
                """
                        class_name BodyInsnUtilityFunctionReference
                        extends Node
                        
                        func copy_print() -> Callable:
                            return print
                        """,
                Map.of("BodyInsnUtilityFunctionReference", "RuntimeBodyInsnUtilityFunctionReference"),
                true
        );
        var copyContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnUtilityFunctionReference",
                "copy_print"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var construct = requireOnlyInstruction(copyContext.targetFunction(), ConstructStandaloneCallableInsn.class, typedInstruction -> (ConstructStandaloneCallableInsn<Lir>) typedInstruction);

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors(), prepared.diagnostics().snapshot()::toString),
                () -> assertEquals(StandaloneCallableKind.UTILITY, construct.kind()),
                () -> assertEquals("", construct.ownerName()),
                () -> assertEquals("print", construct.callableName())
        );
    }

    @Test
    void runLowersSignalConnectDisconnectThroughCallMethodWithCallableArgs() throws Exception {
        var prepared = prepareContext(
                "body_insn_signal_connect_disconnect.gd",
                """
                        class_name BodyInsnSignalConnectDisconnect
                        extends Node
                        
                        signal pinged
                        
                        func _handler():
                            pass
                        
                        func wire(sig: Signal, other: BodyInsnSignalConnectDisconnect) -> int:
                            sig.connect(_handler)
                            sig.disconnect(other._handler)
                            return sig.connect(_handler, Object.CONNECT_ONE_SHOT)
                        """,
                Map.of("BodyInsnSignalConnectDisconnect", "RuntimeBodyInsnSignalConnectDisconnect"),
                true
        );
        var wireContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnSignalConnectDisconnect",
                "wire"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var instructions = allInstructions(wireContext.targetFunction());
        var callables = instructions.stream()
                .filter(ConstructCallableInsn.class::isInstance)
                .map(typedInstruction -> (ConstructCallableInsn<Lir>) typedInstruction)
                .toList();
        var calls = instructions.stream()
                .filter(CallMethodInsn.class::isInstance)
                .map(typedInstruction -> (CallMethodInsn<Lir>) typedInstruction)
                .toList();

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors(), prepared.diagnostics().snapshot()::toString),
                () -> assertEquals(3, callables.size(), instructions::toString),
                () -> assertEquals(3, calls.size(), instructions::toString),
                () -> assertEquals(2, callables.stream().filter(insn -> "self".equals(LirSlot.useId(insn.receiver()))).count()),
                () -> assertEquals(1, callables.stream().filter(insn -> !"self".equals(LirSlot.useId(insn.receiver()))).count()),
                () -> assertTrue(callables.stream().allMatch(insn -> "_handler".equals(insn.methodName()))),
                () -> assertEquals(2, calls.stream().filter(insn -> "connect".equals(insn.methodName())).count()),
                () -> assertEquals(1, calls.stream().filter(insn -> "disconnect".equals(insn.methodName())).count()),
                () -> assertEquals(0, countInstructions(instructions, LoadPropertyInsn.class))
        );
    }

    @Test
    void runFailFastWhenResolvedMethodMemberReachesMemberLoadItem() throws Exception {
        var prepared = prepareContext(
                "body_insn_method_member_load_failfast.gd",
                """
                        class_name BodyInsnMethodMemberLoadFailFast
                        extends Node
                        
                        var payload: int = 1
                        
                        func copy_other(other: BodyInsnMethodMemberLoadFailFast) -> int:
                            return other.payload
                        """,
                Map.of("BodyInsnMethodMemberLoadFailFast", "RuntimeBodyInsnMethodMemberLoadFailFast"),
                true
        );
        var copyContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnMethodMemberLoadFailFast",
                "copy_other"
        );
        var memberLoad = requireSingleMemberLoadItem(copyContext.requireFrontendCfgGraph(), "payload");
        prepared.context().requireAnalysisData().resolvedMembers().put(
                memberLoad.anchor(),
                FrontendResolvedMember.resolved(
                        "payload",
                        FrontendBindingKind.METHOD,
                        FrontendReceiverKind.INSTANCE,
                        ScopeOwnerKind.GDCC,
                        new GdObjectType("BodyInsnMethodMemberLoadFailFast"),
                        new GdCallableType(),
                        new Object()
                )
        );

        var exception = assertThrows(
                IllegalStateException.class,
                () -> new FrontendLoweringBodyInsnPass().run(prepared.context())
        );
        assertTrue(
                exception.getMessage().contains("must lower through CallableLoadItem"),
                exception.getMessage()
        );
    }

    @Test
    void runFailFastWhenResolvedSignalMemberReachesMemberLoadItem() throws Exception {
        var prepared = prepareContext(
                "body_insn_signal_member_load_failfast.gd",
                """
                        class_name BodyInsnSignalMemberLoadFailFast
                        extends Node
                        
                        var payload: int = 1
                        
                        func copy_other(other: BodyInsnSignalMemberLoadFailFast) -> int:
                            return other.payload
                        """,
                Map.of("BodyInsnSignalMemberLoadFailFast", "RuntimeBodyInsnSignalMemberLoadFailFast"),
                true
        );
        var copyContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnSignalMemberLoadFailFast",
                "copy_other"
        );
        var memberLoad = requireSingleMemberLoadItem(copyContext.requireFrontendCfgGraph(), "payload");
        prepared.context().requireAnalysisData().resolvedMembers().put(
                memberLoad.anchor(),
                FrontendResolvedMember.resolved(
                        "payload",
                        FrontendBindingKind.SIGNAL,
                        FrontendReceiverKind.INSTANCE,
                        ScopeOwnerKind.GDCC,
                        new GdObjectType("BodyInsnSignalMemberLoadFailFast"),
                        new GdSignalType(),
                        new Object()
                )
        );

        var exception = assertThrows(
                IllegalStateException.class,
                () -> new FrontendLoweringBodyInsnPass().run(prepared.context())
        );
        assertTrue(
                exception.getMessage().contains("must lower through SignalLoadItem"),
                exception.getMessage()
        );
    }

    @Test
    void runLowersSignalEmitVarargThroughCallMethodAndPacksNonVariantArgs() throws Exception {
        var prepared = prepareContext(
                "body_insn_signal_emit_vararg.gd",
                """
                        class_name BodyInsnSignalEmitVararg
                        extends Node
                        
                        signal pinged(count: int)
                        
                        func emit_empty(sig: Signal) -> void:
                            sig.emit()
                        
                        func emit_mixed(sig: Signal, label: String) -> void:
                            sig.emit(1, label)
                        
                        func emit_declared_mismatch() -> void:
                            pinged.emit("not-an-int")
                        """,
                Map.of("BodyInsnSignalEmitVararg", "RuntimeBodyInsnSignalEmitVararg"),
                true
        );
        var emptyContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnSignalEmitVararg",
                "emit_empty"
        );
        var mixedContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnSignalEmitVararg",
                "emit_mixed"
        );
        var mismatchContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnSignalEmitVararg",
                "emit_declared_mismatch"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var emptyCall = requireOnlyInstruction(emptyContext.targetFunction(), CallMethodInsn.class, typedInstruction -> (CallMethodInsn<Lir>) typedInstruction);
        var mixedInstructions = allInstructions(mixedContext.targetFunction());
        var mixedCall = requireOnlyInstruction(mixedContext.targetFunction(), CallMethodInsn.class, typedInstruction -> (CallMethodInsn<Lir>) typedInstruction);
        var mixedPacks = mixedInstructions.stream()
                .filter(PackVariantInsn.class::isInstance)
                .map(typedInstruction -> (PackVariantInsn<Lir>) typedInstruction)
                .toList();
        var mismatchCall = requireOnlyInstruction(mismatchContext.targetFunction(), CallMethodInsn.class, typedInstruction -> (CallMethodInsn<Lir>) typedInstruction);
        var mismatchPack = requireOnlyInstruction(mismatchContext.targetFunction(), PackVariantInsn.class, typedInstruction -> (PackVariantInsn<Lir>) typedInstruction);

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors(), prepared.diagnostics().snapshot()::toString),
                () -> assertEquals("emit", emptyCall.methodName()),
                () -> assertNull(LirInstructionOps.resultId(emptyCall)),
                () -> assertTrue(emptyCall.args().isEmpty(), emptyCall.args()::toString),
                () -> assertEquals("emit", mixedCall.methodName()),
                () -> assertNull(LirInstructionOps.resultId(mixedCall)),
                () -> assertEquals(2, mixedCall.args().size()),
                () -> assertEquals(2, mixedPacks.size()),
                () -> assertEquals(
                        mixedPacks.stream().map(LirInstructionOps::resultId).toList(),
                        mixedCall.args().stream()
                                .map(operand -> assertInstanceOf(LirSlot.class, operand).id())
                                .toList()
                ),
                () -> assertEquals("emit", mismatchCall.methodName()),
                () -> assertEquals(1, mismatchCall.args().size()),
                () -> assertEquals(
                        LirInstructionOps.resultId(mismatchPack),
                        assertInstanceOf(LirSlot.class, mismatchCall.args().getFirst()).id()
                )
        );
    }

    /// Signal crossing Variant, container, named/indexed store, or emit vararg must pack first.
    @Test
    void runPacksAndUnpacksSignalAcrossExplicitVariantBoundaries() throws Exception {
        var prepared = prepareContext(
                "body_insn_signal_variant_boundary.gd",
                """
                        class_name BodyInsnSignalVariantBoundary
                        extends Node
                        
                        signal pinged
                        
                        func take_variant(value: Variant) -> void:
                            pass
                        
                        func pack_param(other: BodyInsnSignalVariantBoundary) -> void:
                            take_variant(other.pinged)
                        
                        func pack_array(other: BodyInsnSignalVariantBoundary) -> void:
                            var items: Array = [other.pinged]
                        
                        func pack_dict(other: BodyInsnSignalVariantBoundary) -> void:
                            var payload: Dictionary = {"sig": other.pinged}
                        
                        func pack_named_store(host: Variant, other: BodyInsnSignalVariantBoundary) -> void:
                            host.marker = other.pinged
                        
                        func pack_indexed_store(host: Array, other: BodyInsnSignalVariantBoundary) -> void:
                            host[0] = other.pinged
                        
                        func pack_emit_arg(sig: Signal, other: BodyInsnSignalVariantBoundary) -> void:
                            sig.emit(other.pinged)
                        
                        func unpack_param(boxed: Variant) -> void:
                            var typed: Signal = boxed
                        
                        func unpack_array(items: Array) -> void:
                            var typed: Signal = items[0]
                        """,
                Map.of("BodyInsnSignalVariantBoundary", "RuntimeBodyInsnSignalVariantBoundary"),
                true
        );
        var packParamContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnSignalVariantBoundary",
                "pack_param"
        );
        var packArrayContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnSignalVariantBoundary",
                "pack_array"
        );
        var packDictContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnSignalVariantBoundary",
                "pack_dict"
        );
        var packNamedContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnSignalVariantBoundary",
                "pack_named_store"
        );
        var packIndexedContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnSignalVariantBoundary",
                "pack_indexed_store"
        );
        var packEmitContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnSignalVariantBoundary",
                "pack_emit_arg"
        );
        var unpackParamContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnSignalVariantBoundary",
                "unpack_param"
        );
        var unpackArrayContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnSignalVariantBoundary",
                "unpack_array"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var packParamConstruct = requireOnlyInstruction(packParamContext.targetFunction(), ConstructSignalInsn.class, typedInstruction -> (ConstructSignalInsn<Lir>) typedInstruction);
        var packParamPack = requireOnlyInstruction(packParamContext.targetFunction(), PackVariantInsn.class, typedInstruction -> (PackVariantInsn<Lir>) typedInstruction);
        var packParamCall = requireOnlyInstruction(packParamContext.targetFunction(), CallMethodInsn.class, typedInstruction -> (CallMethodInsn<Lir>) typedInstruction);
        var packArrayConstruct = requireOnlyInstruction(packArrayContext.targetFunction(), ConstructSignalInsn.class, typedInstruction -> (ConstructSignalInsn<Lir>) typedInstruction);
        var packArrayPack = requirePackOf(packArrayContext.targetFunction(), requireResultId(packArrayConstruct));
        var packArrayLiteral = requireOnlyInstruction(packArrayContext.targetFunction(), ConstructContainerLiteralInsn.class, typedInstruction -> (ConstructContainerLiteralInsn<Lir>) typedInstruction);
        var packDictConstruct = requireOnlyInstruction(packDictContext.targetFunction(), ConstructSignalInsn.class, typedInstruction -> (ConstructSignalInsn<Lir>) typedInstruction);
        var packDictPack = requirePackOf(packDictContext.targetFunction(), requireResultId(packDictConstruct));
        var packDictLiteral = requireOnlyInstruction(packDictContext.targetFunction(), ConstructContainerLiteralInsn.class, typedInstruction -> (ConstructContainerLiteralInsn<Lir>) typedInstruction);
        var packNamedConstruct = requireOnlyInstruction(packNamedContext.targetFunction(), ConstructSignalInsn.class, typedInstruction -> (ConstructSignalInsn<Lir>) typedInstruction);
        var packNamedPack = requireOnlyInstruction(packNamedContext.targetFunction(), PackVariantInsn.class, typedInstruction -> (PackVariantInsn<Lir>) typedInstruction);
        var packNamedStore = requireOnlyInstruction(packNamedContext.targetFunction(), VariantSetNamedInsn.class, typedInstruction -> (VariantSetNamedInsn<Lir>) typedInstruction);
        var packIndexedConstruct = requireOnlyInstruction(packIndexedContext.targetFunction(), ConstructSignalInsn.class, typedInstruction -> (ConstructSignalInsn<Lir>) typedInstruction);
        var packIndexedPack = requireOnlyInstruction(packIndexedContext.targetFunction(), PackVariantInsn.class, typedInstruction -> (PackVariantInsn<Lir>) typedInstruction);
        var packIndexedStore = requireOnlyInstruction(packIndexedContext.targetFunction(), VariantSetIndexedInsn.class, typedInstruction -> (VariantSetIndexedInsn<Lir>) typedInstruction);
        var packEmitConstruct = requireOnlyInstruction(packEmitContext.targetFunction(), ConstructSignalInsn.class, typedInstruction -> (ConstructSignalInsn<Lir>) typedInstruction);
        var packEmitPack = requireOnlyInstruction(packEmitContext.targetFunction(), PackVariantInsn.class, typedInstruction -> (PackVariantInsn<Lir>) typedInstruction);
        var packEmitCall = requireOnlyInstruction(packEmitContext.targetFunction(), CallMethodInsn.class, typedInstruction -> (CallMethodInsn<Lir>) typedInstruction);
        var unpackParam = requireOnlyInstruction(unpackParamContext.targetFunction(), UnpackVariantInsn.class, typedInstruction -> (UnpackVariantInsn<Lir>) typedInstruction);
        var unpackArray = requireOnlyInstruction(unpackArrayContext.targetFunction(), UnpackVariantInsn.class, typedInstruction -> (UnpackVariantInsn<Lir>) typedInstruction);
        var unpackArrayGet = requireOnlyInstruction(unpackArrayContext.targetFunction(), VariantGetIndexedInsn.class, typedInstruction -> (VariantGetIndexedInsn<Lir>) typedInstruction);

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors(), prepared.diagnostics().snapshot()::toString),
                () -> assertEquals("pinged", packParamConstruct.signalName()),
                () -> assertEquals(LirInstructionOps.resultId(packParamConstruct), LirSlot.useId(packParamPack.value())),
                () -> assertEquals("take_variant", packParamCall.methodName()),
                () -> assertEquals(
                        LirInstructionOps.resultId(packParamPack),
                        assertInstanceOf(LirSlot.class, packParamCall.args().getFirst()).id()
                ),
                () -> assertEquals("pinged", packArrayConstruct.signalName()),
                () -> assertEquals(LirInstructionOps.resultId(packArrayConstruct), LirSlot.useId(packArrayPack.value())),
                () -> assertEquals(
                        LirInstructionOps.resultId(packArrayPack),
                        assertInstanceOf(LirSlot.class, packArrayLiteral.elements().getFirst()).id()
                ),
                () -> assertEquals("pinged", packDictConstruct.signalName()),
                () -> assertEquals(LirInstructionOps.resultId(packDictConstruct), LirSlot.useId(packDictPack.value())),
                () -> assertEquals(2, packDictLiteral.elements().size()),
                () -> assertEquals(
                        LirInstructionOps.resultId(packDictPack),
                        assertInstanceOf(LirSlot.class, packDictLiteral.elements().getLast()).id()
                ),
                () -> assertEquals("pinged", packNamedConstruct.signalName()),
                () -> assertEquals(LirInstructionOps.resultId(packNamedConstruct), LirSlot.useId(packNamedPack.value())),
                () -> assertEquals(LirInstructionOps.resultId(packNamedPack), LirSlot.useId(packNamedStore.value())),
                () -> assertEquals("pinged", packIndexedConstruct.signalName()),
                () -> assertEquals(LirInstructionOps.resultId(packIndexedConstruct), LirSlot.useId(packIndexedPack.value())),
                () -> assertEquals(LirInstructionOps.resultId(packIndexedPack), LirSlot.useId(packIndexedStore.value())),
                () -> assertEquals("pinged", packEmitConstruct.signalName()),
                () -> assertEquals(LirInstructionOps.resultId(packEmitConstruct), LirSlot.useId(packEmitPack.value())),
                () -> assertEquals("emit", packEmitCall.methodName()),
                () -> assertEquals(
                        LirInstructionOps.resultId(packEmitPack),
                        assertInstanceOf(LirSlot.class, packEmitCall.args().getFirst()).id()
                ),
                () -> assertEquals(
                        LirInstructionOps.resultId(unpackParam),
                        assignSourcesByTarget(allInstructions(unpackParamContext.targetFunction())).get("typed")
                ),
                () -> assertTrue(
                        "boxed".equals(LirSlot.useId(unpackParam.variant()))
                                || "boxed".equals(assignSourcesByTarget(allInstructions(unpackParamContext.targetFunction()))
                                .get(LirSlot.useId(unpackParam.variant()))),
                        () -> "unpack_param must consume boxed or a copy of boxed: " + allInstructions(unpackParamContext.targetFunction())
                ),
                () -> assertEquals(0, countInstructions(allInstructions(unpackParamContext.targetFunction()), PackVariantInsn.class)),
                () -> assertEquals(0, countInstructions(allInstructions(unpackArrayContext.targetFunction()), PackVariantInsn.class)),
                () -> assertEquals(1, countInstructions(allInstructions(unpackArrayContext.targetFunction()), UnpackVariantInsn.class)),
                () -> assertTrue(
                        "items".equals(LirSlot.useId(unpackArrayGet.variant()))
                                || "items".equals(assignSourcesByTarget(allInstructions(unpackArrayContext.targetFunction()))
                                .get(LirSlot.useId(unpackArrayGet.variant()))),
                        () -> "unpack_array get must consume items or a copy of items: " + allInstructions(unpackArrayContext.targetFunction())
                ),
                () -> assertEquals(LirInstructionOps.resultId(unpackArrayGet), LirSlot.useId(unpackArray.variant())),
                () -> assertEquals(LirInstructionOps.resultId(unpackArray), assignSourcesByTarget(allInstructions(unpackArrayContext.targetFunction())).get("typed"))
        );
    }

    @Test
    void runLowersVariantDynamicMemberReadIntoVariantNamedGet() throws Exception {
        var prepared = prepareContext(
                "body_insn_variant_dynamic_member_read.gd",
                """
                        class_name BodyInsnVariantDynamicMemberRead
                        extends RefCounted
                        
                        func marker(host: Variant) -> Variant:
                            return host.marker
                        """,
                Map.of("BodyInsnVariantDynamicMemberRead", "RuntimeBodyInsnVariantDynamicMemberRead"),
                true
        );
        var markerContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnVariantDynamicMemberRead",
                "marker"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var instructions = allInstructions(markerContext.targetFunction());
        var memberLoad = requireSingleMemberLoadItem(markerContext.requireFrontendCfgGraph(), "marker");
        var receiverValueId = memberLoad.baseValueIdOrNull();
        assertNotNull(receiverValueId);
        var getNamedInsn = requireOnlyInstruction(markerContext.targetFunction(), VariantGetNamedInsn.class, typedInstruction -> (VariantGetNamedInsn<Lir>) typedInstruction);
        var getNamedResultId = LirInstructionOps.resultId(getNamedInsn);
        assertNotNull(getNamedResultId);
        var nameLiteral = requireOnlyInstruction(markerContext.targetFunction(), LiteralStringNameInsn.class, typedInstruction -> (LiteralStringNameInsn<Lir>) typedInstruction);
        var returnInsn = requireOnlyReturnInsn(markerContext.targetFunction());

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertEquals(0, countInstructions(instructions, PackVariantInsn.class)),
                () -> assertEquals(0, countInstructions(instructions, LoadPropertyInsn.class)),
                () -> assertEquals("marker", nameLiteral.value()),
                () -> assertEquals(LirInstructionOps.resultId(nameLiteral), LirSlot.useId(getNamedInsn.name())),
                () -> assertEquals(
                        FrontendBodyLoweringSupport.cfgTempSlotId(receiverValueId),
                        LirSlot.useId(getNamedInsn.namedVariant())
                ),
                () -> assertEquals(
                        FrontendBodyLoweringSupport.cfgTempSlotId(memberLoad.resultValueId()),
                        getNamedResultId
                ),
                () -> assertEquals(GdVariantType.VARIANT, requireVariableType(
                        markerContext.targetFunction(),
                        getNamedResultId
                )),
                () -> assertEquals(getNamedResultId, LirSlot.useId(returnInsn.returnValue()))
        );
    }

    @Test
    void runLetsDynamicMemberReadCrossTypedReturnBoundary() throws Exception {
        var prepared = prepareContext(
                "body_insn_dynamic_member_typed_return_boundary.gd",
                """
                        class_name BodyInsnDynamicMemberTypedReturnBoundary
                        extends RefCounted
                        
                        func marker(host: Variant) -> int:
                            return host.marker
                        """,
                Map.of(
                        "BodyInsnDynamicMemberTypedReturnBoundary",
                        "RuntimeBodyInsnDynamicMemberTypedReturnBoundary"
                ),
                true
        );
        var markerContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnDynamicMemberTypedReturnBoundary",
                "marker"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var instructions = allInstructions(markerContext.targetFunction());
        var getNamedInsn = requireOnlyInstruction(markerContext.targetFunction(), VariantGetNamedInsn.class, typedInstruction -> (VariantGetNamedInsn<Lir>) typedInstruction);
        var getNamedResultId = LirInstructionOps.resultId(getNamedInsn);
        assertNotNull(getNamedResultId);
        var unpackInsn = requireOnlyInstruction(markerContext.targetFunction(), UnpackVariantInsn.class, typedInstruction -> (UnpackVariantInsn<Lir>) typedInstruction);
        var nameLiteral = requireOnlyInstruction(markerContext.targetFunction(), LiteralStringNameInsn.class, typedInstruction -> (LiteralStringNameInsn<Lir>) typedInstruction);
        var returnInsn = requireOnlyReturnInsn(markerContext.targetFunction());

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertEquals("marker", nameLiteral.value()),
                () -> assertEquals(LirInstructionOps.resultId(nameLiteral), LirSlot.useId(getNamedInsn.name())),
                () -> assertEquals(GdVariantType.VARIANT, requireVariableType(
                        markerContext.targetFunction(),
                        getNamedResultId
                )),
                () -> assertEquals(getNamedResultId, LirSlot.useId(unpackInsn.variant())),
                () -> assertEquals(GdIntType.INT, requireVariableType(
                        markerContext.targetFunction(),
                        LirInstructionOps.resultId(unpackInsn)
                )),
                () -> assertEquals(LirInstructionOps.resultId(unpackInsn), LirSlot.useId(returnInsn.returnValue())),
                () -> assertEquals(0, countInstructions(instructions, LoadPropertyInsn.class)),
                () -> assertTrue(instructionIndex(instructions, getNamedInsn) < instructionIndex(instructions, unpackInsn))
        );
    }

    @Test
    void runPacksObjectDynamicMemberReadBeforeVariantNamedGet() throws Exception {
        var prepared = prepareContext(
                "body_insn_object_dynamic_member_read.gd",
                """
                        class_name BodyInsnObjectDynamicMemberRead
                        extends RefCounted
                        
                        func marker(host: Variant) -> Variant:
                            return host.marker
                        """,
                Map.of("BodyInsnObjectDynamicMemberRead", "RuntimeBodyInsnObjectDynamicMemberRead"),
                true
        );
        var markerContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnObjectDynamicMemberRead",
                "marker"
        );
        var memberLoad = requireSingleMemberLoadItem(markerContext.requireFrontendCfgGraph(), "marker");
        var receiverValueId = memberLoad.baseValueIdOrNull();
        assertNotNull(receiverValueId);
        var hostProducer = requireValueProducerByResultId(
                markerContext.requireFrontendCfgGraph(),
                receiverValueId
        );
        prepared.context().requireAnalysisData().expressionTypes().put(
                hostProducer.anchor(),
                FrontendExpressionType.resolved(new GdObjectType("MissingWorker"))
        );
        prepared.context().requireAnalysisData().resolvedMembers().put(
                memberLoad.anchor(),
                FrontendResolvedMember.dynamic(
                        "marker",
                        FrontendBindingKind.UNKNOWN,
                        FrontendReceiverKind.INSTANCE,
                        ScopeOwnerKind.GDCC,
                        new GdObjectType("MissingWorker"),
                        "MissingWorker.marker",
                        "synthetic metadata-unknown object dynamic member"
                )
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var instructions = allInstructions(markerContext.targetFunction());
        var packInsn = requireOnlyInstruction(markerContext.targetFunction(), PackVariantInsn.class, typedInstruction -> (PackVariantInsn<Lir>) typedInstruction);
        var getNamedInsn = requireOnlyInstruction(markerContext.targetFunction(), VariantGetNamedInsn.class, typedInstruction -> (VariantGetNamedInsn<Lir>) typedInstruction);
        var getNamedResultId = LirInstructionOps.resultId(getNamedInsn);
        assertNotNull(getNamedResultId);
        var nameLiteral = requireOnlyInstruction(markerContext.targetFunction(), LiteralStringNameInsn.class, typedInstruction -> (LiteralStringNameInsn<Lir>) typedInstruction);

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertEquals(FrontendBodyLoweringSupport.cfgTempSlotId(receiverValueId), LirSlot.useId(packInsn.value())),
                () -> assertEquals(LirInstructionOps.resultId(packInsn), LirSlot.useId(getNamedInsn.namedVariant())),
                () -> assertEquals("marker", nameLiteral.value()),
                () -> assertEquals(LirInstructionOps.resultId(nameLiteral), LirSlot.useId(getNamedInsn.name())),
                () -> assertEquals(0, countInstructions(instructions, LoadPropertyInsn.class)),
                () -> assertEquals(GdVariantType.VARIANT, requireVariableType(
                        markerContext.targetFunction(),
                        LirInstructionOps.resultId(packInsn)
                )),
                () -> assertEquals(GdVariantType.VARIANT, requireVariableType(
                        markerContext.targetFunction(),
                        getNamedResultId
                ))
        );
    }

    @Test
    void runLowersVariantDynamicMemberAssignmentIntoVariantNamedSet() throws Exception {
        var prepared = prepareContext(
                "body_insn_variant_dynamic_member_write.gd",
                """
                        class_name BodyInsnVariantDynamicMemberWrite
                        extends RefCounted
                        
                        func marker(host: Variant, value: Variant) -> void:
                            host.marker = value
                        """,
                Map.of("BodyInsnVariantDynamicMemberWrite", "RuntimeBodyInsnVariantDynamicMemberWrite"),
                true
        );
        var markerContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnVariantDynamicMemberWrite",
                "marker"
        );
        var assignmentItem = requireSingleSequenceItem(markerContext.requireFrontendCfgGraph(), AssignmentItem.class);

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var instructions = allInstructions(markerContext.targetFunction());
        var setNamedInsn = requireOnlyInstruction(markerContext.targetFunction(), VariantSetNamedInsn.class, typedInstruction -> (VariantSetNamedInsn<Lir>) typedInstruction);
        var nameLiteral = requireOnlyInstruction(markerContext.targetFunction(), LiteralStringNameInsn.class, typedInstruction -> (LiteralStringNameInsn<Lir>) typedInstruction);

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertEquals("marker", nameLiteral.value()),
                () -> assertEquals(LirInstructionOps.resultId(nameLiteral), LirSlot.useId(setNamedInsn.name())),
                () -> assertEquals(requireParameterCopies(markerContext, "host").get("host"), LirSlot.useId(setNamedInsn.namedVariant())),
                () -> assertEquals(
                        FrontendBodyLoweringSupport.cfgTempSlotId(assignmentItem.rhsValueId()),
                        LirSlot.useId(setNamedInsn.value())
                ),
                () -> assertEquals(0, countInstructions(instructions, PackVariantInsn.class)),
                () -> assertEquals(0, countInstructions(instructions, LoadPropertyInsn.class)),
                () -> assertEquals(0, countInstructions(instructions, StorePropertyInsn.class)),
                () -> assertEquals(0, countInstructions(instructions, VariantGetNamedInsn.class))
        );
    }

    @Test
    void runPacksObjectDynamicMemberAssignmentBeforeVariantNamedSet() throws Exception {
        var prepared = prepareContext(
                "body_insn_object_dynamic_member_write.gd",
                """
                        class_name BodyInsnObjectDynamicMemberWrite
                        extends RefCounted
                        
                        func marker(host: Variant, value: Variant) -> void:
                            host.marker = value
                        """,
                Map.of("BodyInsnObjectDynamicMemberWrite", "RuntimeBodyInsnObjectDynamicMemberWrite"),
                true
        );
        var markerContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnObjectDynamicMemberWrite",
                "marker"
        );
        var assignmentItem = requireSingleSequenceItem(markerContext.requireFrontendCfgGraph(), AssignmentItem.class);
        var receiverValueId = assignmentItem.targetOperandValueIds().getFirst();
        var hostProducer = requireValueProducerByResultId(markerContext.requireFrontendCfgGraph(), receiverValueId);
        var objectType = new GdObjectType("MissingWorker");
        replaceParameterType(markerContext, "host", objectType);
        var leafAnchor = assignmentItem.writableRoutePayload().leaf().anchor();
        prepared.context().requireAnalysisData().expressionTypes().put(
                hostProducer.anchor(),
                FrontendExpressionType.resolved(objectType)
        );
        prepared.context().requireAnalysisData().expressionTypes().put(
                leafAnchor,
                FrontendExpressionType.dynamic("synthetic metadata-unknown object dynamic member write")
        );
        prepared.context().requireAnalysisData().resolvedMembers().put(
                leafAnchor,
                FrontendResolvedMember.dynamic(
                        "marker",
                        FrontendBindingKind.UNKNOWN,
                        FrontendReceiverKind.INSTANCE,
                        ScopeOwnerKind.GDCC,
                        objectType,
                        "MissingWorker.marker",
                        "synthetic metadata-unknown object dynamic member write"
                )
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var instructions = allInstructions(markerContext.targetFunction());
        var packInsn = requireOnlyInstruction(markerContext.targetFunction(), PackVariantInsn.class, typedInstruction -> (PackVariantInsn<Lir>) typedInstruction);
        var setNamedInsn = requireOnlyInstruction(markerContext.targetFunction(), VariantSetNamedInsn.class, typedInstruction -> (VariantSetNamedInsn<Lir>) typedInstruction);
        var nameLiteral = requireOnlyInstruction(markerContext.targetFunction(), LiteralStringNameInsn.class, typedInstruction -> (LiteralStringNameInsn<Lir>) typedInstruction);

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertEquals("host", LirSlot.useId(packInsn.value())),
                () -> assertEquals(LirInstructionOps.resultId(packInsn), LirSlot.useId(setNamedInsn.namedVariant())),
                () -> assertEquals("marker", nameLiteral.value()),
                () -> assertEquals(LirInstructionOps.resultId(nameLiteral), LirSlot.useId(setNamedInsn.name())),
                () -> assertEquals(
                        FrontendBodyLoweringSupport.cfgTempSlotId(assignmentItem.rhsValueId()),
                        LirSlot.useId(setNamedInsn.value())
                ),
                () -> assertEquals(GdVariantType.VARIANT, requireVariableType(
                        markerContext.targetFunction(),
                        LirInstructionOps.resultId(packInsn)
                )),
                () -> assertEquals(0, countInstructions(instructions, LoadPropertyInsn.class)),
                () -> assertEquals(0, countInstructions(instructions, StorePropertyInsn.class)),
                () -> assertEquals(0, countInstructions(instructions, VariantGetNamedInsn.class))
        );
    }

    @Test
    void runPacksObjectDynamicMemberAssignmentWithConcreteValueBeforeVariantNamedSet() throws Exception {
        var prepared = prepareContext(
                "body_insn_object_dynamic_member_concrete_write.gd",
                """
                        class_name BodyInsnObjectDynamicMemberConcreteWrite
                        extends RefCounted
                        
                        func marker(host: Variant, value: int) -> void:
                            host.marker = value
                        """,
                Map.of(
                        "BodyInsnObjectDynamicMemberConcreteWrite",
                        "RuntimeBodyInsnObjectDynamicMemberConcreteWrite"
                ),
                true
        );
        var markerContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnObjectDynamicMemberConcreteWrite",
                "marker"
        );
        var assignmentItem = requireSingleSequenceItem(markerContext.requireFrontendCfgGraph(), AssignmentItem.class);
        var receiverValueId = assignmentItem.targetOperandValueIds().getFirst();
        var hostProducer = requireValueProducerByResultId(markerContext.requireFrontendCfgGraph(), receiverValueId);
        var objectType = new GdObjectType("MissingWorker");
        replaceParameterType(markerContext, "host", objectType);
        var leafAnchor = assignmentItem.writableRoutePayload().leaf().anchor();
        prepared.context().requireAnalysisData().expressionTypes().put(
                hostProducer.anchor(),
                FrontendExpressionType.resolved(objectType)
        );
        prepared.context().requireAnalysisData().expressionTypes().put(
                leafAnchor,
                FrontendExpressionType.dynamic("synthetic metadata-unknown object dynamic member concrete write")
        );
        prepared.context().requireAnalysisData().resolvedMembers().put(
                leafAnchor,
                FrontendResolvedMember.dynamic(
                        "marker",
                        FrontendBindingKind.UNKNOWN,
                        FrontendReceiverKind.INSTANCE,
                        ScopeOwnerKind.GDCC,
                        objectType,
                        "MissingWorker.marker",
                        "synthetic metadata-unknown object dynamic member concrete write"
                )
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var instructions = allInstructions(markerContext.targetFunction());
        var packInsns = instructions.stream()
                .filter(PackVariantInsn.class::isInstance)
                .map(typedInstruction -> (PackVariantInsn<Lir>) typedInstruction)
                .toList();
        var setNamedInsn = requireOnlyInstruction(markerContext.targetFunction(), VariantSetNamedInsn.class, typedInstruction -> (VariantSetNamedInsn<Lir>) typedInstruction);
        var nameLiteral = requireOnlyInstruction(markerContext.targetFunction(), LiteralStringNameInsn.class, typedInstruction -> (LiteralStringNameInsn<Lir>) typedInstruction);

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertEquals(2, packInsns.size()),
                () -> assertTrue(packInsns.stream().map(typedInstruction -> LirSlot.useId(typedInstruction.value())).toList().contains("host")),
                () -> assertTrue(packInsns.stream()
                        .map(typedInstruction -> LirSlot.useId(typedInstruction.value()))
                        .toList()
                        .contains(FrontendBodyLoweringSupport.cfgTempSlotId(assignmentItem.rhsValueId()))),
                () -> assertTrue(packInsns.stream().map(LirInstructionOps::resultId).toList().contains(
                        LirSlot.useId(setNamedInsn.namedVariant())
                )),
                () -> assertTrue(packInsns.stream().map(LirInstructionOps::resultId).toList().contains(
                        LirSlot.useId(setNamedInsn.value())
                )),
                () -> assertEquals("marker", nameLiteral.value()),
                () -> assertEquals(LirInstructionOps.resultId(nameLiteral), LirSlot.useId(setNamedInsn.name())),
                () -> assertEquals(GdVariantType.VARIANT, requireVariableType(
                        markerContext.targetFunction(),
                        LirSlot.useId(setNamedInsn.value())
                )),
                () -> assertEquals(0, countInstructions(instructions, LoadPropertyInsn.class)),
                () -> assertEquals(0, countInstructions(instructions, StorePropertyInsn.class)),
                () -> assertEquals(0, countInstructions(instructions, VariantGetNamedInsn.class))
        );
    }

    @Test
    void runLowersVariantDynamicMemberCompoundAssignmentThroughVariantNamedRoute() throws Exception {
        var prepared = prepareContext(
                "body_insn_variant_dynamic_member_compound_write.gd",
                """
                        class_name BodyInsnVariantDynamicMemberCompoundWrite
                        extends RefCounted
                        
                        func bump(host: Variant) -> void:
                            host.count += 1
                        """,
                Map.of(
                        "BodyInsnVariantDynamicMemberCompoundWrite",
                        "RuntimeBodyInsnVariantDynamicMemberCompoundWrite"
                ),
                true
        );
        var bumpContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnVariantDynamicMemberCompoundWrite",
                "bump"
        );
        var graph = bumpContext.requireFrontendCfgGraph();
        var memberLoad = requireSingleMemberLoadItem(graph, "count");
        var assignmentItem = requireSingleSequenceItem(graph, AssignmentItem.class);
        var receiverValueId = assignmentItem.targetOperandValueIds().getFirst();

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var instructions = allInstructions(bumpContext.targetFunction());
        var getNamedInsn = requireOnlyInstruction(bumpContext.targetFunction(), VariantGetNamedInsn.class, typedInstruction -> (VariantGetNamedInsn<Lir>) typedInstruction);
        var setNamedInsn = requireOnlyInstruction(bumpContext.targetFunction(), VariantSetNamedInsn.class, typedInstruction -> (VariantSetNamedInsn<Lir>) typedInstruction);
        var compoundInsn = requireOnlyInstruction(bumpContext.targetFunction(), BinaryOpInsn.class, typedInstruction -> (BinaryOpInsn<Lir>) typedInstruction);
        var stringNames = stringNameValuesByResultId(instructions);
        var frozenReceiverSlot = FrontendBodyLoweringSupport.cfgTempSlotId(receiverValueId);

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertEquals(GodotOperator.ADD, compoundInsn.op()),
                () -> assertEquals(receiverValueId, memberLoad.baseValueIdOrNull()),
                () -> assertEquals("count", stringNames.get(LirSlot.useId(getNamedInsn.name()))),
                () -> assertEquals("count", stringNames.get(LirSlot.useId(setNamedInsn.name()))),
                () -> assertEquals(frozenReceiverSlot, LirSlot.useId(getNamedInsn.namedVariant())),
                () -> assertEquals(requireParameterCopies(bumpContext, "host").get("host"), LirSlot.useId(setNamedInsn.namedVariant())),
                () -> assertEquals(LirSlot.useId(setNamedInsn.namedVariant()), assignSourcesByTarget(instructions).get(frozenReceiverSlot)),
                () -> assertEquals(LirInstructionOps.resultId(getNamedInsn), LirSlot.useId(compoundInsn.left())),
                () -> assertEquals(LirInstructionOps.resultId(compoundInsn), LirSlot.useId(setNamedInsn.value())),
                () -> assertEquals(0, countInstructions(instructions, PackVariantInsn.class)),
                () -> assertEquals(0, countInstructions(instructions, StorePropertyInsn.class)),
                () -> assertTrue(instructionIndex(instructions, getNamedInsn) < instructionIndex(instructions, compoundInsn)),
                () -> assertTrue(instructionIndex(instructions, compoundInsn) < instructionIndex(instructions, setNamedInsn))
        );
    }

    @Test
    void runLowersObjectDynamicMemberCompoundAssignmentThroughPackedVariantNamedRoute() throws Exception {
        var prepared = prepareContext(
                "body_insn_object_dynamic_member_compound_write.gd",
                """
                        class_name BodyInsnObjectDynamicMemberCompoundWrite
                        extends RefCounted
                        
                        func bump(host: Variant) -> void:
                            host.count += 1
                        """,
                Map.of(
                        "BodyInsnObjectDynamicMemberCompoundWrite",
                        "RuntimeBodyInsnObjectDynamicMemberCompoundWrite"
                ),
                true
        );
        var bumpContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnObjectDynamicMemberCompoundWrite",
                "bump"
        );
        var graph = bumpContext.requireFrontendCfgGraph();
        var memberLoad = requireSingleMemberLoadItem(graph, "count");
        var assignmentItem = requireSingleSequenceItem(graph, AssignmentItem.class);
        var receiverValueId = assignmentItem.targetOperandValueIds().getFirst();
        var hostProducer = requireValueProducerByResultId(graph, receiverValueId);
        var objectType = new GdObjectType("MissingWorker");
        replaceParameterType(bumpContext, "host", objectType);
        prepared.context().requireAnalysisData().expressionTypes().put(
                hostProducer.anchor(),
                FrontendExpressionType.resolved(objectType)
        );
        prepared.context().requireAnalysisData().expressionTypes().put(
                memberLoad.anchor(),
                FrontendExpressionType.dynamic("synthetic metadata-unknown object dynamic compound member")
        );
        prepared.context().requireAnalysisData().resolvedMembers().put(
                memberLoad.anchor(),
                FrontendResolvedMember.dynamic(
                        "count",
                        FrontendBindingKind.UNKNOWN,
                        FrontendReceiverKind.INSTANCE,
                        ScopeOwnerKind.GDCC,
                        objectType,
                        "MissingWorker.count",
                        "synthetic metadata-unknown object dynamic compound member"
                )
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var instructions = allInstructions(bumpContext.targetFunction());
        var packInsns = instructions.stream()
                .filter(PackVariantInsn.class::isInstance)
                .map(typedInstruction -> (PackVariantInsn<Lir>) typedInstruction)
                .toList();
        var getNamedInsn = requireOnlyInstruction(bumpContext.targetFunction(), VariantGetNamedInsn.class, typedInstruction -> (VariantGetNamedInsn<Lir>) typedInstruction);
        var setNamedInsn = requireOnlyInstruction(bumpContext.targetFunction(), VariantSetNamedInsn.class, typedInstruction -> (VariantSetNamedInsn<Lir>) typedInstruction);
        var compoundInsn = requireOnlyInstruction(bumpContext.targetFunction(), BinaryOpInsn.class, typedInstruction -> (BinaryOpInsn<Lir>) typedInstruction);
        var stringNames = stringNameValuesByResultId(instructions);
        var packValueIds = packInsns.stream().map(typedInstruction -> LirSlot.useId(typedInstruction.value())).toList();

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertEquals(GodotOperator.ADD, compoundInsn.op()),
                () -> assertEquals(2, packInsns.size()),
                () -> assertTrue(packValueIds.contains(FrontendBodyLoweringSupport.cfgTempSlotId(receiverValueId))),
                () -> assertTrue(packValueIds.contains("host")),
                () -> assertEquals("count", stringNames.get(LirSlot.useId(getNamedInsn.name()))),
                () -> assertEquals("count", stringNames.get(LirSlot.useId(setNamedInsn.name()))),
                () -> assertTrue(packInsns.stream().map(LirInstructionOps::resultId).toList().contains(LirSlot.useId(getNamedInsn.namedVariant()))),
                () -> assertTrue(packInsns.stream().map(LirInstructionOps::resultId).toList().contains(LirSlot.useId(setNamedInsn.namedVariant()))),
                () -> assertEquals(LirInstructionOps.resultId(getNamedInsn), LirSlot.useId(compoundInsn.left())),
                () -> assertEquals(LirInstructionOps.resultId(compoundInsn), LirSlot.useId(setNamedInsn.value())),
                () -> assertEquals(0, countInstructions(instructions, LoadPropertyInsn.class)),
                () -> assertEquals(0, countInstructions(instructions, StorePropertyInsn.class)),
                () -> assertTrue(instructionIndex(instructions, getNamedInsn) < instructionIndex(instructions, compoundInsn)),
                () -> assertTrue(instructionIndex(instructions, compoundInsn) < instructionIndex(instructions, setNamedInsn))
        );
    }

    @Test
    void runKeepsResolvedObjectPropertyCompoundAssignmentOnOrdinaryRoute() throws Exception {
        var prepared = prepareContext(
                "body_insn_resolved_object_property_write_guard.gd",
                """
                        class_name BodyInsnResolvedObjectPropertyWriteGuard
                        extends RefCounted
                        
                        var hp: int = 0
                        
                        func bump(box: BodyInsnResolvedObjectPropertyWriteGuard, delta: int) -> int:
                            box.hp += delta
                            return box.hp
                        """,
                Map.of(
                        "BodyInsnResolvedObjectPropertyWriteGuard",
                        "RuntimeBodyInsnResolvedObjectPropertyWriteGuard"
                ),
                true
        );
        var bumpContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnResolvedObjectPropertyWriteGuard",
                "bump"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var instructions = allInstructions(bumpContext.targetFunction());
        var stores = instructions.stream()
                .filter(StorePropertyInsn.class::isInstance)
                .map(typedInstruction -> (StorePropertyInsn<Lir>) typedInstruction)
                .filter(instruction -> instruction.propertyName().equals("hp"))
                .toList();
        var loads = instructions.stream()
                .filter(LoadPropertyInsn.class::isInstance)
                .map(typedInstruction -> (LoadPropertyInsn<Lir>) typedInstruction)
                .filter(instruction -> instruction.propertyName().equals("hp"))
                .toList();
        var compoundInsn = requireOnlyInstruction(bumpContext.targetFunction(), BinaryOpInsn.class, typedInstruction -> (BinaryOpInsn<Lir>) typedInstruction);

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertEquals(GodotOperator.ADD, compoundInsn.op()),
                () -> assertEquals(1, stores.size()),
                () -> assertEquals(2, loads.size()),
                () -> assertEquals(LirInstructionOps.resultId(compoundInsn), LirSlot.useId(stores.getFirst().value())),
                () -> assertEquals(0, countInstructions(instructions, VariantGetNamedInsn.class)),
                () -> assertEquals(0, countInstructions(instructions, VariantSetNamedInsn.class)),
                () -> assertEquals(0, countInstructions(instructions, LiteralStringNameInsn.class)),
                () -> assertEquals(0, countInstructions(instructions, PackVariantInsn.class))
        );
    }

    @Test
    void runThreadsContinuationBlockAfterRuntimeGatedDynamicOwnerWriteback() throws Exception {
        var prepared = prepareContext(
                "body_insn_dynamic_member_owner_writeback.gd",
                """
                        class_name BodyInsnDynamicMemberOwnerWriteback
                        extends RefCounted
                        
                        func write_path(host: Variant, value: Variant, next: Variant) -> void:
                            host.box.value = value
                            host.after = next
                        """,
                Map.of("BodyInsnDynamicMemberOwnerWriteback", "RuntimeBodyInsnDynamicMemberOwnerWriteback"),
                true
        );
        var writePathContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnDynamicMemberOwnerWriteback",
                "write_path"
        );
        var afterAssignmentItem = requireAssignmentItemForLeafMember(
                writePathContext.requireFrontendCfgGraph(),
                "after"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var function = writePathContext.targetFunction();
        var instructions = allInstructions(function);
        var stringNames = stringNameValuesByResultId(instructions);
        var boxGets = variantGetNamedInsnsForName(instructions, "box");
        var boxSets = variantSetNamedInsnsForName(instructions, "box");
        var valueSets = variantSetNamedInsnsForName(instructions, "value");
        var afterSets = variantSetNamedInsnsForName(instructions, "after");
        var entryBlock = requireBlock(function, "seq_0");
        var gateCalls = entryBlock.getNonTerminatorInstructions().stream()
                .filter(CallGlobalInsn.class::isInstance)
                .map(typedInstruction -> (CallGlobalInsn<Lir>) typedInstruction)
                .toList();
        var gateBranch = assertLirType(GoIfInsn.class, entryBlock.getTerminator(), typedInstruction -> (GoIfInsn<Lir>) typedInstruction);
        var applyBlock = requireBlock(function, LirEdge.labelOf(gateBranch.yes()));
        var skipBlock = requireBlock(function, LirEdge.labelOf(gateBranch.no()));
        var applyGoto = assertLirType(GotoInsn.class, applyBlock.getTerminator(), typedInstruction -> (GotoInsn<Lir>) typedInstruction);
        var skipGoto = assertLirType(GotoInsn.class, skipBlock.getTerminator(), typedInstruction -> (GotoInsn<Lir>) typedInstruction);
        var continuationBlock = requireBlock(function, LirEdge.labelOf(applyGoto.target()));
        var continuationNameIds = continuationBlock.getNonTerminatorInstructions().stream()
                .filter(LiteralStringNameInsn.class::isInstance)
                .map(typedInstruction -> (LiteralStringNameInsn<Lir>) typedInstruction)
                .map(LirInstructionOps::resultId)
                .toList();
        var entryNameIds = entryBlock.getNonTerminatorInstructions().stream()
                .filter(LiteralStringNameInsn.class::isInstance)
                .map(typedInstruction -> (LiteralStringNameInsn<Lir>) typedInstruction)
                .map(LirInstructionOps::resultId)
                .toList();
        var gateCallInsn = gateCalls.getFirst();

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertEquals(1, boxGets.size()),
                () -> assertEquals(1, boxSets.size()),
                () -> assertEquals(1, valueSets.size()),
                () -> assertEquals(1, afterSets.size()),
                () -> assertEquals("box", stringNames.get(LirSlot.useId(boxGets.getFirst().name()))),
                () -> assertEquals("box", stringNames.get(LirSlot.useId(boxSets.getFirst().name()))),
                () -> assertEquals("value", stringNames.get(LirSlot.useId(valueSets.getFirst().name()))),
                () -> assertEquals("after", stringNames.get(LirSlot.useId(afterSets.getFirst().name()))),
                () -> assertEquals(LirSlot.useId(valueSets.getFirst().namedVariant()), LirSlot.useId(boxSets.getFirst().value())),
                () -> assertEquals(
                        FrontendBodyLoweringSupport.cfgTempSlotId(afterAssignmentItem.rhsValueId()),
                        LirSlot.useId(afterSets.getFirst().value())
                ),
                () -> assertEquals(1, gateCalls.size()),
                () -> assertEquals("gdcc_variant_requires_writeback", gateCallInsn.functionName()),
                () -> assertEquals(LirSlot.useId(valueSets.getFirst().namedVariant()), onlyVariableOperandId(gateCallInsn.args())),
                () -> assertEquals(LirInstructionOps.resultId(gateCallInsn), LirSlot.useId(gateBranch.condition())),
                () -> assertEquals(LirEdge.labelOf(applyGoto.target()), LirEdge.labelOf(skipGoto.target())),
                () -> assertTrue(applyBlock.getNonTerminatorInstructions().stream().anyMatch(boxSets.getFirst()::equals)),
                () -> assertTrue(continuationBlock.getNonTerminatorInstructions().stream().anyMatch(afterSets.getFirst()::equals)),
                () -> assertTrue(continuationNameIds.stream().anyMatch(id -> stringNames.get(id).equals("after"))),
                () -> assertTrue(entryNameIds.stream().noneMatch(id -> stringNames.get(id).equals("after"))),
                () -> assertEquals(0, countInstructions(instructions, StorePropertyInsn.class)),
                () -> assertEquals(0, countInstructions(instructions, PackVariantInsn.class)),
                () -> assertTrue(instructionIndex(instructions, boxGets.getFirst()) < instructionIndex(instructions, valueSets.getFirst())),
                () -> assertTrue(instructionIndex(instructions, valueSets.getFirst()) < instructionIndex(instructions, gateCallInsn)),
                () -> assertTrue(instructionIndex(instructions, gateCallInsn) < instructionIndex(instructions, boxSets.getFirst())),
                () -> assertTrue(instructionIndex(instructions, boxSets.getFirst()) < instructionIndex(instructions, afterSets.getFirst()))
        );
    }

    @Test
    void runAppendsDynamicMemberAssignmentValueAfterRuntimeGatedOwnerWriteback() throws Exception {
        var prepared = prepareContext(
                "body_insn_dynamic_member_assignment_value_writeback.gd",
                """
                        class_name BodyInsnDynamicMemberAssignmentValueWriteback
                        extends RefCounted
                        
                        func write_path(host: Variant, value: Variant) -> void:
                            host.box.value = value
                        """,
                Map.of(
                        "BodyInsnDynamicMemberAssignmentValueWriteback",
                        "RuntimeBodyInsnDynamicMemberAssignmentValueWriteback"
                ),
                true
        );
        var originalContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnDynamicMemberAssignmentValueWriteback",
                "write_path"
        );
        var originalGraph = originalContext.requireFrontendCfgGraph();
        var entryNode = assertInstanceOf(
                FrontendCfgGraph.SequenceNode.class,
                originalGraph.requireNode(originalGraph.entryNodeId())
        );
        var originalAssignment = requireAssignmentItemForLeafMember(originalGraph, "value");
        var assignmentResultValueId = "v_assignment_value";
        var mutatedAssignment = new AssignmentItem(
                originalAssignment.assignment(),
                originalAssignment.targetOperandValueIds(),
                originalAssignment.rhsValueId(),
                assignmentResultValueId,
                originalAssignment.writableRoutePayload()
        );
        // Source assignment statements are void today; this mutation models a value-producing
        // assignment while preserving the same frozen dynamic writable route payload.
        originalContext.analysisData().expressionTypes().put(
                originalAssignment.assignment(),
                FrontendExpressionType.dynamic("synthetic assignment-as-value dynamic writable route")
        );
        var mutatedItems = entryNode.items().stream()
                .map(item -> item == originalAssignment ? mutatedAssignment : item)
                .toList();
        var mutatedNodes = new LinkedHashMap<>(originalGraph.nodes());
        mutatedNodes.put(
                entryNode.id(),
                new FrontendCfgGraph.SequenceNode(entryNode.id(), mutatedItems, entryNode.nextId())
        );
        var mutatedContext = new FunctionLoweringContext(
                originalContext.kind(),
                originalContext.sourcePath(),
                originalContext.sourceClassRelation(),
                originalContext.owningClass(),
                originalContext.targetFunction(),
                originalContext.sourceOwner(),
                originalContext.loweringRoot(),
                originalContext.analysisData()
        );
        mutatedContext.publishFrontendCfgGraph(new FrontendCfgGraph(originalGraph.entryNodeId(), mutatedNodes));

        new FrontendBodyLoweringSession(
                mutatedContext,
                new ClassRegistry(ExtensionApiLoader.loadDefault())
        ).run();

        var function = mutatedContext.targetFunction();
        var entryBlock = requireBlock(function, "seq_0");
        var gateBranch = assertLirType(GoIfInsn.class, entryBlock.getTerminator(), typedInstruction -> (GoIfInsn<Lir>) typedInstruction);
        var applyBlock = requireBlock(function, LirEdge.labelOf(gateBranch.yes()));
        var skipBlock = requireBlock(function, LirEdge.labelOf(gateBranch.no()));
        var applyGoto = assertLirType(GotoInsn.class, applyBlock.getTerminator(), typedInstruction -> (GotoInsn<Lir>) typedInstruction);
        var skipGoto = assertLirType(GotoInsn.class, skipBlock.getTerminator(), typedInstruction -> (GotoInsn<Lir>) typedInstruction);
        var continuationBlock = requireBlock(function, LirEdge.labelOf(applyGoto.target()));
        var assignmentResultSlotId = FrontendBodyLoweringSupport.cfgTempSlotId(assignmentResultValueId);
        var continuationAssigns = continuationBlock.getNonTerminatorInstructions().stream()
                .filter(AssignInsn.class::isInstance)
                .map(AssignInsn.class::cast)
                .toList();
        var allAssignSources = assignSourcesByTarget(allInstructions(function));

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertEquals(LirEdge.labelOf(applyGoto.target()), LirEdge.labelOf(skipGoto.target())),
                () -> assertEquals(
                        FrontendBodyLoweringSupport.cfgTempSlotId(originalAssignment.rhsValueId()),
                        allAssignSources.get(assignmentResultSlotId)
                ),
                () -> assertTrue(continuationAssigns.stream()
                        .anyMatch(assign -> LirInstructionOps.resultId(assign).equals(assignmentResultSlotId))),
                () -> assertTrue(entryBlock.getNonTerminatorInstructions().stream()
                        .filter(AssignInsn.class::isInstance)
                        .map(AssignInsn.class::cast)
                        .noneMatch(assign -> LirInstructionOps.resultId(assign).equals(assignmentResultSlotId))),
                () -> assertEquals(1, variantSetNamedInsnsForName(allInstructions(function), "box").size()),
                () -> assertEquals(1, variantSetNamedInsnsForName(allInstructions(function), "value").size())
        );
    }

    @Test
    void runPacksObjectDynamicOwnerBeforeRuntimeGatedReverseCommit() throws Exception {
        var prepared = prepareContext(
                "body_insn_object_dynamic_member_owner_writeback.gd",
                """
                        class_name BodyInsnObjectDynamicMemberOwnerWriteback
                        extends RefCounted
                        
                        func write_path(host: Variant, value: Variant) -> void:
                            host.box.value = value
                        """,
                Map.of(
                        "BodyInsnObjectDynamicMemberOwnerWriteback",
                        "RuntimeBodyInsnObjectDynamicMemberOwnerWriteback"
                ),
                true
        );
        var writePathContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnObjectDynamicMemberOwnerWriteback",
                "write_path"
        );
        var graph = writePathContext.requireFrontendCfgGraph();
        var boxLoad = requireSingleMemberLoadItem(graph, "box");
        var assignmentItem = requireAssignmentItemForLeafMember(graph, "value");
        var hostValueId = boxLoad.baseValueIdOrNull();
        assertNotNull(hostValueId);
        var hostProducer = requireValueProducerByResultId(graph, hostValueId);
        var objectType = new GdObjectType("MissingWorker");
        replaceParameterType(writePathContext, "host", objectType);
        prepared.context().requireAnalysisData().expressionTypes().put(
                hostProducer.anchor(),
                FrontendExpressionType.resolved(objectType)
        );
        prepared.context().requireAnalysisData().expressionTypes().put(
                boxLoad.anchor(),
                FrontendExpressionType.dynamic("synthetic metadata-unknown object dynamic owner")
        );
        prepared.context().requireAnalysisData().expressionTypes().put(
                assignmentItem.writableRoutePayload().leaf().anchor(),
                FrontendExpressionType.dynamic("synthetic metadata-unknown object dynamic leaf")
        );
        prepared.context().requireAnalysisData().resolvedMembers().put(
                boxLoad.anchor(),
                FrontendResolvedMember.dynamic(
                        "box",
                        FrontendBindingKind.UNKNOWN,
                        FrontendReceiverKind.INSTANCE,
                        ScopeOwnerKind.GDCC,
                        objectType,
                        "MissingWorker.box",
                        "synthetic metadata-unknown object dynamic owner"
                )
        );
        prepared.context().requireAnalysisData().resolvedMembers().put(
                assignmentItem.writableRoutePayload().leaf().anchor(),
                FrontendResolvedMember.dynamic(
                        "value",
                        FrontendBindingKind.UNKNOWN,
                        FrontendReceiverKind.INSTANCE,
                        ScopeOwnerKind.GDCC,
                        GdVariantType.VARIANT,
                        "Variant.value",
                        "synthetic metadata-unknown object dynamic leaf"
                )
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var function = writePathContext.targetFunction();
        var instructions = allInstructions(function);
        var packInsns = instructions.stream()
                .filter(PackVariantInsn.class::isInstance)
                .map(typedInstruction -> (PackVariantInsn<Lir>) typedInstruction)
                .toList();
        var packValueIds = packInsns.stream().map(typedInstruction -> LirSlot.useId(typedInstruction.value())).toList();
        var packedResultIds = packInsns.stream().map(LirInstructionOps::resultId).toList();
        var boxGets = variantGetNamedInsnsForName(instructions, "box");
        var boxSets = variantSetNamedInsnsForName(instructions, "box");
        var valueSets = variantSetNamedInsnsForName(instructions, "value");
        var entryBlock = requireBlock(function, "seq_0");
        var gateBranch = assertLirType(GoIfInsn.class, entryBlock.getTerminator(), typedInstruction -> (GoIfInsn<Lir>) typedInstruction);
        var applyBlock = requireBlock(function, LirEdge.labelOf(gateBranch.yes()));
        var applyGoto = assertLirType(GotoInsn.class, applyBlock.getTerminator(), typedInstruction -> (GotoInsn<Lir>) typedInstruction);
        var continuationBlock = requireBlock(function, LirEdge.labelOf(applyGoto.target()));

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertEquals(2, packInsns.size()),
                () -> assertTrue(packValueIds.contains(FrontendBodyLoweringSupport.cfgTempSlotId(hostValueId))),
                () -> assertTrue(packValueIds.contains("host")),
                () -> assertEquals(1, boxGets.size()),
                () -> assertEquals(1, boxSets.size()),
                () -> assertEquals(1, valueSets.size()),
                () -> assertTrue(packedResultIds.contains(LirSlot.useId(boxGets.getFirst().namedVariant()))),
                () -> assertTrue(packedResultIds.contains(LirSlot.useId(boxSets.getFirst().namedVariant()))),
                () -> assertEquals(LirSlot.useId(valueSets.getFirst().namedVariant()), LirSlot.useId(boxSets.getFirst().value())),
                () -> assertTrue(applyBlock.getNonTerminatorInstructions().stream().anyMatch(boxSets.getFirst()::equals)),
                () -> assertTrue(continuationBlock.getNonTerminatorInstructions().stream()
                        .noneMatch(boxSets.getFirst()::equals)),
                () -> assertEquals(0, countInstructions(instructions, StorePropertyInsn.class))
        );
    }

    @Test
    void runPacksObjectDynamicAttributeSubscriptReceiverBeforeNamedBaseWriteback() throws Exception {
        var prepared = prepareContext(
                "body_insn_object_dynamic_attribute_subscript_writeback.gd",
                """
                        class_name BodyInsnObjectDynamicAttributeSubscriptWriteback
                        extends RefCounted
                        
                        func write_path(host: Variant, index: int, value: Variant) -> void:
                            host.payloads[index].value = value
                        """,
                Map.of(
                        "BodyInsnObjectDynamicAttributeSubscriptWriteback",
                        "RuntimeBodyInsnObjectDynamicAttributeSubscriptWriteback"
                ),
                true
        );
        var writePathContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnObjectDynamicAttributeSubscriptWriteback",
                "write_path"
        );
        var graph = writePathContext.requireFrontendCfgGraph();
        var payloadsLoad = requireSingleSequenceItem(graph, MemberLoadItem.class);
        assertEquals("payloads", payloadsLoad.memberName());
        var assignmentItem = requireAssignmentItemForLeafMember(graph, "value");
        var hostValueId = Objects.requireNonNull(payloadsLoad.baseValueIdOrNull());
        var hostProducer = requireValueProducerByResultId(graph, hostValueId);
        var objectType = new GdObjectType("MissingWorker");
        replaceParameterType(writePathContext, "host", objectType);
        prepared.context().requireAnalysisData().expressionTypes().put(
                hostProducer.anchor(),
                FrontendExpressionType.resolved(objectType)
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var function = writePathContext.targetFunction();
        var instructions = allInstructions(function);
        var packInsns = instructions.stream()
                .filter(PackVariantInsn.class::isInstance)
                .map(typedInstruction -> (PackVariantInsn<Lir>) typedInstruction)
                .toList();
        var payloadsGets = variantGetNamedInsnsForName(instructions, "payloads");
        var payloadsSets = variantSetNamedInsnsForName(instructions, "payloads");
        var valueSets = variantSetNamedInsnsForName(instructions, "value");
        var indexedStores = instructions.stream()
                .filter(VariantSetIndexedInsn.class::isInstance)
                .map(typedInstruction -> (VariantSetIndexedInsn<Lir>) typedInstruction)
                .toList();
        var hostPrefixPackResults = packInsns.stream()
                .filter(pack -> LirSlot.useId(pack.value()).equals(FrontendBodyLoweringSupport.cfgTempSlotId(hostValueId)))
                .map(LirInstructionOps::resultId)
                .toList();
        var hostSlotPackResults = packInsns.stream()
                .filter(pack -> LirSlot.useId(pack.value()).equals("host"))
                .map(LirInstructionOps::resultId)
                .toList();
        var entryBlock = requireBlock(function, "seq_0");
        var gateCalls = entryBlock.getNonTerminatorInstructions().stream()
                .filter(CallGlobalInsn.class::isInstance)
                .map(typedInstruction -> (CallGlobalInsn<Lir>) typedInstruction)
                .toList();
        var gateBranch = assertLirType(GoIfInsn.class, entryBlock.getTerminator(), typedInstruction -> (GoIfInsn<Lir>) typedInstruction);
        var applyBlock = requireBlock(function, LirEdge.labelOf(gateBranch.yes()));
        var applyGoto = assertLirType(GotoInsn.class, applyBlock.getTerminator(), typedInstruction -> (GotoInsn<Lir>) typedInstruction);
        var continuationBlock = requireBlock(function, LirEdge.labelOf(applyGoto.target()));
        var outerGate = assertLirType(GoIfInsn.class, continuationBlock.getTerminator(), insn -> (GoIfInsn<Lir>) insn);
        var outerApply = requireBlock(function, LirEdge.labelOf(outerGate.yes()));
        var outerSkip = requireBlock(function, LirEdge.labelOf(outerGate.no()));
        var ownerGateCall = continuationBlock.getNonTerminatorInstructions().stream()
                .filter(CallGlobalInsn.class::isInstance).map(insn -> (CallGlobalInsn<Lir>) insn)
                .findFirst().orElseThrow();

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertEquals("value", assignmentItem.writableRoutePayload().leaf().memberNameOrNull()),
                () -> assertEquals(2, packInsns.size()),
                () -> assertEquals(1, hostPrefixPackResults.size()),
                () -> assertEquals(1, hostSlotPackResults.size()),
                () -> assertEquals(1, payloadsGets.size()),
                () -> assertEquals(1, payloadsSets.size()),
                () -> assertEquals(1, valueSets.size()),
                () -> assertEquals(1, indexedStores.size()),
                () -> assertTrue(payloadsGets.stream()
                        .anyMatch(get -> LirSlot.useId(get.namedVariant()).equals(hostPrefixPackResults.getFirst()))),
                () -> assertEquals(hostSlotPackResults.getFirst(), LirSlot.useId(payloadsSets.getFirst().namedVariant())),
                () -> assertEquals(LirSlot.useId(payloadsSets.getFirst().value()), LirSlot.useId(indexedStores.getFirst().variant())),
                () -> assertEquals(LirSlot.useId(valueSets.getFirst().namedVariant()), LirSlot.useId(indexedStores.getFirst().value())),
                () -> assertEquals(1, gateCalls.size()),
                () -> assertEquals("gdcc_variant_requires_writeback", gateCalls.getFirst().functionName()),
                () -> assertEquals(LirSlot.useId(valueSets.getFirst().namedVariant()), onlyVariableOperandId(gateCalls.getFirst().args())),
                () -> assertEquals(2, countInstructions(instructions, GoIfInsn.class)),
                () -> assertTrue(applyBlock.getNonTerminatorInstructions().contains(indexedStores.getFirst())),
                () -> assertEquals(LirInstructionOps.resultId(payloadsGets.getFirst()), onlyVariableOperandId(ownerGateCall.args())),
                () -> assertEquals("gdcc_variant_requires_writeback", ownerGateCall.functionName()),
                () -> assertEquals(LirInstructionOps.resultId(ownerGateCall), LirSlot.useId(outerGate.condition())),
                () -> assertTrue(outerApply.getNonTerminatorInstructions().contains(payloadsSets.getFirst())),
                () -> assertTrue(outerSkip.getNonTerminatorInstructions().isEmpty()),
                () -> assertEquals(gotoTarget(outerApply), gotoTarget(outerSkip)),
                () -> assertEquals(0, countInstructions(instructions, LoadPropertyInsn.class)),
                () -> assertEquals(0, countInstructions(instructions, StorePropertyInsn.class))
        );
    }

    @Test
    void runFailsFastWhenDynamicMemberWriteHasNonVariantNonObjectReceiver() throws Exception {
        var prepared = prepareContext(
                "body_insn_dynamic_member_write_invalid_receiver.gd",
                """
                        class_name BodyInsnDynamicMemberWriteInvalidReceiver
                        extends RefCounted
                        
                        func axis_x(vector: Vector3, value: float) -> void:
                            vector.x = value
                        """,
                Map.of(
                        "BodyInsnDynamicMemberWriteInvalidReceiver",
                        "RuntimeBodyInsnDynamicMemberWriteInvalidReceiver"
                ),
                true
        );
        var axisContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnDynamicMemberWriteInvalidReceiver",
                "axis_x"
        );
        var assignmentItem = requireSingleSequenceItem(axisContext.requireFrontendCfgGraph(), AssignmentItem.class);
        var leafAnchor = assignmentItem.writableRoutePayload().leaf().anchor();
        prepared.context().requireAnalysisData().expressionTypes().put(
                leafAnchor,
                FrontendExpressionType.dynamic("synthetic illegal dynamic writable member receiver")
        );
        prepared.context().requireAnalysisData().resolvedMembers().put(
                leafAnchor,
                FrontendResolvedMember.dynamic(
                        "x",
                        FrontendBindingKind.UNKNOWN,
                        FrontendReceiverKind.INSTANCE,
                        ScopeOwnerKind.BUILTIN,
                        GdFloatVectorType.VECTOR3,
                        "Vector3.x",
                        "synthetic illegal dynamic writable member receiver"
                )
        );

        var exception = assertThrows(
                IllegalStateException.class,
                () -> new FrontendLoweringBodyInsnPass().run(prepared.context())
        );

        assertAll(
                () -> assertTrue(exception.getMessage().contains("Variant named member route"), exception.getMessage()),
                () -> assertTrue(exception.getMessage().contains("Variant or Object-family receiver"), exception.getMessage()),
                () -> assertTrue(exception.getMessage().contains("Vector3"), exception.getMessage())
        );
    }

    @Test
    void runFailsFastWhenDynamicMemberWriteUsesTypeMetaRoute() throws Exception {
        var prepared = prepareContext(
                "body_insn_dynamic_member_write_type_meta_route.gd",
                """
                        class_name BodyInsnDynamicMemberWriteTypeMetaRoute
                        extends RefCounted
                        
                        func marker(host: Variant, value: Variant) -> void:
                            host.marker = value
                        """,
                Map.of(
                        "BodyInsnDynamicMemberWriteTypeMetaRoute",
                        "RuntimeBodyInsnDynamicMemberWriteTypeMetaRoute"
                ),
                true
        );
        var markerContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnDynamicMemberWriteTypeMetaRoute",
                "marker"
        );
        var assignmentItem = requireSingleSequenceItem(markerContext.requireFrontendCfgGraph(), AssignmentItem.class);
        var leafAnchor = assignmentItem.writableRoutePayload().leaf().anchor();
        prepared.context().requireAnalysisData().resolvedMembers().put(
                leafAnchor,
                FrontendResolvedMember.dynamic(
                        "marker",
                        FrontendBindingKind.UNKNOWN,
                        FrontendReceiverKind.TYPE_META,
                        ScopeOwnerKind.GDCC,
                        GdVariantType.VARIANT,
                        "Variant.marker",
                        "synthetic type-meta dynamic writable member route"
                )
        );

        var exception = assertThrows(
                IllegalStateException.class,
                () -> new FrontendLoweringBodyInsnPass().run(prepared.context())
        );

        assertAll(
                () -> assertTrue(exception.getMessage().contains("Dynamic writable"), exception.getMessage()),
                () -> assertTrue(exception.getMessage().contains("instance receiver route"), exception.getMessage()),
                () -> assertTrue(exception.getMessage().contains("TYPE_META"), exception.getMessage())
        );
    }

    @Test
    void runKeepsResolvedBuiltinPropertyReadOnOrdinaryPropertyRoute() throws Exception {
        var prepared = prepareContext(
                "body_insn_resolved_property_route_guard.gd",
                """
                        class_name BodyInsnResolvedPropertyRouteGuard
                        extends RefCounted
                        
                        func axis_x(vector: Vector3) -> float:
                            return vector.x
                        """,
                Map.of("BodyInsnResolvedPropertyRouteGuard", "RuntimeBodyInsnResolvedPropertyRouteGuard"),
                true
        );
        var axisContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnResolvedPropertyRouteGuard",
                "axis_x"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var instructions = allInstructions(axisContext.targetFunction());
        var loadInsn = requireOnlyInstruction(axisContext.targetFunction(), LoadPropertyInsn.class, typedInstruction -> (LoadPropertyInsn<Lir>) typedInstruction);
        var memberLoad = requireSingleMemberLoadItem(axisContext.requireFrontendCfgGraph(), "x");
        var receiverValueId = memberLoad.baseValueIdOrNull();
        assertNotNull(receiverValueId);

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertEquals("x", loadInsn.propertyName()),
                () -> assertEquals(
                        FrontendBodyLoweringSupport.cfgTempSlotId(receiverValueId),
                        LirSlot.useId(loadInsn.object())
                ),
                () -> assertEquals(0, countInstructions(instructions, VariantGetNamedInsn.class)),
                () -> assertEquals(0, countInstructions(instructions, LiteralStringNameInsn.class)),
                () -> assertEquals(0, countInstructions(instructions, PackVariantInsn.class))
        );
    }

    @Test
    void runFailsFastWhenDynamicMemberReadHasNonVariantNonObjectReceiver() throws Exception {
        var prepared = prepareContext(
                "body_insn_dynamic_member_invalid_receiver.gd",
                """
                        class_name BodyInsnDynamicMemberInvalidReceiver
                        extends RefCounted
                        
                        func axis_x(vector: Vector3) -> float:
                            return vector.x
                        """,
                Map.of("BodyInsnDynamicMemberInvalidReceiver", "RuntimeBodyInsnDynamicMemberInvalidReceiver"),
                true
        );
        var axisContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnDynamicMemberInvalidReceiver",
                "axis_x"
        );
        var memberLoad = requireSingleMemberLoadItem(axisContext.requireFrontendCfgGraph(), "x");
        prepared.context().requireAnalysisData().expressionTypes().put(
                memberLoad.anchor(),
                FrontendExpressionType.dynamic("synthetic illegal dynamic member receiver")
        );
        prepared.context().requireAnalysisData().resolvedMembers().put(
                memberLoad.anchor(),
                FrontendResolvedMember.dynamic(
                        "x",
                        FrontendBindingKind.UNKNOWN,
                        FrontendReceiverKind.INSTANCE,
                        ScopeOwnerKind.BUILTIN,
                        GdFloatVectorType.VECTOR3,
                        "Vector3.x",
                        "synthetic illegal dynamic member receiver"
                )
        );

        var exception = assertThrows(
                IllegalStateException.class,
                () -> new FrontendLoweringBodyInsnPass().run(prepared.context())
        );

        assertAll(
                () -> assertTrue(exception.getMessage().contains("dynamic member load"), exception.getMessage()),
                () -> assertTrue(exception.getMessage().contains("Variant or Object-family receiver"), exception.getMessage()),
                () -> assertTrue(exception.getMessage().contains("Vector3"), exception.getMessage())
        );
    }

    @Test
    void runFailsFastWhenDynamicMemberReadUsesTypeMetaRoute() throws Exception {
        var prepared = prepareContext(
                "body_insn_dynamic_member_type_meta_route.gd",
                """
                        class_name BodyInsnDynamicMemberTypeMetaRoute
                        extends RefCounted
                        
                        func zero() -> Vector3:
                            return Vector3.ZERO
                        """,
                Map.of("BodyInsnDynamicMemberTypeMetaRoute", "RuntimeBodyInsnDynamicMemberTypeMetaRoute"),
                true
        );
        var zeroContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnDynamicMemberTypeMetaRoute",
                "zero"
        );
        var memberLoad = requireSingleMemberLoadItem(zeroContext.requireFrontendCfgGraph(), "ZERO");
        var originalMember = prepared.context().requireAnalysisData().resolvedMembers().get(memberLoad.anchor());
        assertNotNull(originalMember);
        prepared.context().requireAnalysisData().resolvedMembers().put(
                memberLoad.anchor(),
                FrontendResolvedMember.dynamic(
                        originalMember.memberName(),
                        FrontendBindingKind.UNKNOWN,
                        FrontendReceiverKind.TYPE_META,
                        originalMember.ownerKind(),
                        originalMember.receiverType(),
                        originalMember.declarationSite(),
                        "synthetic type-meta dynamic member route"
                )
        );

        var exception = assertThrows(
                IllegalStateException.class,
                () -> new FrontendLoweringBodyInsnPass().run(prepared.context())
        );

        assertAll(
                () -> assertTrue(exception.getMessage().contains("dynamic member load"), exception.getMessage()),
                () -> assertTrue(exception.getMessage().contains("instance receiver route"), exception.getMessage()),
                () -> assertTrue(exception.getMessage().contains("TYPE_META"), exception.getMessage())
        );
    }

    @Test
    void runFailsFastWhenDynamicMemberReadLosesReceiverValueId() throws Exception {
        var prepared = prepareContext(
                "body_insn_dynamic_member_missing_receiver_id.gd",
                """
                        class_name BodyInsnDynamicMemberMissingReceiverId
                        extends RefCounted
                        
                        func marker(host: Variant) -> Variant:
                            return host.marker
                        """,
                Map.of("BodyInsnDynamicMemberMissingReceiverId", "RuntimeBodyInsnDynamicMemberMissingReceiverId"),
                true
        );
        var originalContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnDynamicMemberMissingReceiverId",
                "marker"
        );
        var originalGraph = originalContext.requireFrontendCfgGraph();
        var originalMemberLoad = requireSingleMemberLoadItem(originalGraph, "marker");
        var entryNode = assertInstanceOf(
                FrontendCfgGraph.SequenceNode.class,
                originalGraph.requireNode(originalGraph.entryNodeId())
        );
        var mutatedMemberLoad = new MemberLoadItem(
                originalMemberLoad.anchor(),
                originalMemberLoad.memberName(),
                null,
                originalMemberLoad.resultValueId()
        );
        var mutatedItems = entryNode.items().stream()
                .map(item -> item == originalMemberLoad ? mutatedMemberLoad : item)
                .toList();
        var mutatedNodes = new LinkedHashMap<>(originalGraph.nodes());
        mutatedNodes.put(
                entryNode.id(),
                new FrontendCfgGraph.SequenceNode(entryNode.id(), mutatedItems, entryNode.nextId())
        );
        var mutatedContext = new FunctionLoweringContext(
                originalContext.kind(),
                originalContext.sourcePath(),
                originalContext.sourceClassRelation(),
                originalContext.owningClass(),
                originalContext.targetFunction(),
                originalContext.sourceOwner(),
                originalContext.loweringRoot(),
                originalContext.analysisData()
        );
        mutatedContext.publishFrontendCfgGraph(new FrontendCfgGraph(originalGraph.entryNodeId(), mutatedNodes));

        var exception = assertThrows(
                IllegalStateException.class,
                () -> new FrontendBodyLoweringSession(
                        mutatedContext,
                        new ClassRegistry(ExtensionApiLoader.loadDefault())
                ).run()
        );

        assertAll(
                () -> assertTrue(exception.getMessage().contains("dynamic member load"), exception.getMessage()),
                () -> assertTrue(exception.getMessage().contains("missing a receiver value id"), exception.getMessage())
        );
    }

    @Test
    void runKeepsGenericSubscriptInstructionsWhenOnlyVariantKeyKindIsKnown() throws Exception {
        var prepared = prepareContext(
                "body_insn_subscript_variant_key.gd",
                """
                        class_name BodyInsnSubscriptVariantKey
                        extends RefCounted
                        
                        func ping(box: Variant, key: Variant, value: Variant) -> Variant:
                            box[key] = value
                            return box[key]
                        """,
                Map.of("BodyInsnSubscriptVariantKey", "RuntimeBodyInsnSubscriptVariantKey"),
                true
        );
        var pingContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnSubscriptVariantKey",
                "ping"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var allInstructions = allInstructions(pingContext.targetFunction());

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertEquals(1, countInstructions(allInstructions, VariantSetInsn.class)),
                () -> assertEquals(1, countInstructions(allInstructions, VariantGetInsn.class)),
                () -> assertFalse(allInstructions.stream().anyMatch(VariantSetIndexedInsn.class::isInstance)),
                () -> assertFalse(allInstructions.stream().anyMatch(VariantSetKeyedInsn.class::isInstance)),
                () -> assertFalse(allInstructions.stream().anyMatch(VariantSetNamedInsn.class::isInstance)),
                () -> assertFalse(allInstructions.stream().anyMatch(VariantGetIndexedInsn.class::isInstance)),
                () -> assertFalse(allInstructions.stream().anyMatch(VariantGetKeyedInsn.class::isInstance)),
                () -> assertFalse(allInstructions.stream().anyMatch(VariantGetNamedInsn.class::isInstance))
        );
    }

    @Test
    void runSkipsOuterWritebackForSharedArrayPropertyBackedSubscriptAssignments() throws Exception {
        var prepared = prepareContext(
                "body_insn_property_subscript_writeback.gd",
                """
                        class_name BodyInsnPropertySubscriptWriteback
                        extends RefCounted
                        
                        var payloads: Array[int]
                        
                        func ping(idx: int, value: int) -> void:
                            payloads[idx] = value
                        """,
                Map.of("BodyInsnPropertySubscriptWriteback", "RuntimeBodyInsnPropertySubscriptWriteback"),
                true
        );
        var pingContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnPropertySubscriptWriteback",
                "ping"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var instructions = allInstructions(pingContext.targetFunction());
        var propertyStoreValueIds = storeValueIdsForProperty(instructions, "payloads");

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertEquals(1, countInstructions(instructions, VariantSetIndexedInsn.class)),
                () -> assertEquals(0, propertyStoreValueIds.size())
        );
    }

    @Test
    void runWritesBackValueSemanticBuiltinPropertyChainAssignmentRoute() throws Exception {
        var prepared = prepareContext(
                "body_insn_builtin_property_writeback.gd",
                """
                        class_name BodyInsnBuiltinPropertyWriteback
                        extends Node2D
                        
                        func ping(seed: float) -> float:
                            position.x = seed
                            return position.x
                        """,
                Map.of("BodyInsnBuiltinPropertyWriteback", "RuntimeBodyInsnBuiltinPropertyWriteback"),
                true
        );
        var pingContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnBuiltinPropertyWriteback",
                "ping"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var instructions = allInstructions(pingContext.targetFunction());
        var propertyStores = instructions.stream()
                .filter(StorePropertyInsn.class::isInstance)
                .map(typedInstruction -> (StorePropertyInsn<Lir>) typedInstruction)
                .toList();

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertEquals(List.of("x", "position"), propertyStores.stream().map(StorePropertyInsn::propertyName).toList()),
                () -> assertEquals(LirSlot.useId(propertyStores.getFirst().object()), LirSlot.useId(propertyStores.getLast().value())),
                () -> assertEquals("self", LirSlot.useId(propertyStores.getLast().object())),
                () -> assertEquals(0, countInstructions(instructions, PackVariantInsn.class)),
                () -> assertEquals(0, countInstructions(instructions, UnpackVariantInsn.class))
        );
    }

    @Test
    void runLowersLiteralPropertyInitializerIntoExecutableInitFunction() throws Exception {
        var prepared = prepareContext(
                "body_insn_property_literal.gd",
                """
                        class_name BodyInsnPropertyLiteral
                        extends RefCounted
                        
                        var ready_value: int = 7
                        
                        func ping() -> int:
                            return ready_value
                        """,
                Map.of("BodyInsnPropertyLiteral", "RuntimeBodyInsnPropertyLiteral"),
                true
        );
        var initContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.PROPERTY_INIT,
                "RuntimeBodyInsnPropertyLiteral",
                "_field_init_ready_value"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var initFunction = initContext.targetFunction();
        var literalInsn = requireOnlyInstruction(initFunction, LiteralIntInsn.class, typedInstruction -> (LiteralIntInsn<Lir>) typedInstruction);
        var returnInsn = requireOnlyReturnInsn(initFunction);
        var selfParameter = initFunction.getParameter(0);
        var selfParameterName = selfParameter == null ? null : selfParameter.name();

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertEquals("seq_0", initFunction.getEntryBlockId()),
                () -> assertEquals(2, initFunction.getBasicBlockCount()),
                () -> assertEquals(1, initFunction.getParameters().size()),
                () -> assertInstanceOf(LirParameterDef.class, selfParameter),
                () -> assertEquals("self", selfParameterName),
                () -> assertEquals(LirInstructionOps.resultId(literalInsn), LirSlot.useId(returnInsn.returnValue()))
        );
    }

    @Test
    void runLowersGlobalConstantIdentifierIntoInt64Literal() throws Exception {
        var prepared = prepareContext(
                "body_insn_global_constant.gd",
                """
                        class_name BodyInsnGlobalConstant
                        extends RefCounted
                        
                        func ping() -> int:
                            return GDCC_TEST_BIG_FLAG
                        """,
                Map.of("BodyInsnGlobalConstant", "RuntimeBodyInsnGlobalConstant"),
                true,
                new ClassRegistry(createGlobalConstantFixtureApi())
        );
        var pingContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnGlobalConstant",
                "ping"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var literalInsn = requireOnlyInstruction(pingContext.targetFunction(), LiteralIntInsn.class, typedInstruction -> (LiteralIntInsn<Lir>) typedInstruction);
        var returnInsn = requireOnlyReturnInsn(pingContext.targetFunction());

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertEquals(4_294_967_296L, literalInsn.value()),
                () -> assertEquals(LirInstructionOps.resultId(literalInsn), LirSlot.useId(returnInsn.returnValue()))
        );
    }

    @Test
    void runLowersBareGlobalEnumValueIdentifierIntoIntLiteral() throws Exception {
        var prepared = prepareContext(
                "body_insn_bare_enum_value.gd",
                """
                        class_name BodyInsnBareEnumValue
                        extends RefCounted
                        
                        func ping() -> int:
                            return TYPE_NIL
                        """,
                Map.of("BodyInsnBareEnumValue", "RuntimeBodyInsnBareEnumValue"),
                true
        );
        var pingContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnBareEnumValue",
                "ping"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var literalInsn = requireOnlyInstruction(pingContext.targetFunction(), LiteralIntInsn.class, typedInstruction -> (LiteralIntInsn<Lir>) typedInstruction);
        var returnInsn = requireOnlyReturnInsn(pingContext.targetFunction());

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertEquals(0L, literalInsn.value()),
                () -> assertEquals(LirInstructionOps.resultId(literalInsn), LirSlot.useId(returnInsn.returnValue()))
        );
    }

    @Test
    void runLowersBareGdScriptLanguageConstantIdentifierIntoFloatLiteral() throws Exception {
        var prepared = prepareContext(
                "body_insn_bare_language_constant.gd",
                """
                        class_name BodyInsnBareLanguageConstant
                        extends RefCounted
                        
                        func ping() -> float:
                            return PI
                        """,
                Map.of("BodyInsnBareLanguageConstant", "RuntimeBodyInsnBareLanguageConstant"),
                true
        );
        var pingContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnBareLanguageConstant",
                "ping"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var literalInsn = requireOnlyInstruction(pingContext.targetFunction(), LiteralFloatInsn.class, typedInstruction -> (LiteralFloatInsn<Lir>) typedInstruction);
        var returnInsn = requireOnlyReturnInsn(pingContext.targetFunction());

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertEquals(Math.PI, literalInsn.value()),
                () -> assertEquals(LirInstructionOps.resultId(literalInsn), LirSlot.useId(returnInsn.returnValue()))
        );
    }

    @Test
    void runLowersBareAnonymousEnumMemberIntoIntLiteral() throws Exception {
        var prepared = prepareContext(
                "body_insn_enum_anon_member.gd",
                """
                        class_name BodyInsnEnumAnonMember
                        extends RefCounted
                        
                        enum { IDLE, JUMP = 5 }
                        
                        func pick() -> int:
                            return JUMP
                        """,
                Map.of("BodyInsnEnumAnonMember", "RuntimeBodyInsnEnumAnonMember"),
                true
        );
        var pickContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnEnumAnonMember",
                "pick"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var literalInsn = requireOnlyInstruction(pickContext.targetFunction(), LiteralIntInsn.class, typedInstruction -> (LiteralIntInsn<Lir>) typedInstruction);
        var returnInsn = requireOnlyReturnInsn(pickContext.targetFunction());

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertEquals(5L, literalInsn.value()),
                () -> assertEquals(LirInstructionOps.resultId(literalInsn), LirSlot.useId(returnInsn.returnValue()))
        );
    }

    /// `State.JUMP` takes the enum-group value route (receiverless `MemberLoadItem`); body
    /// lowering must fold it to the frozen member value without materializing the group
    /// Dictionary or touching runtime static storage.
    @Test
    void runLowersEnumGroupMemberValueRouteIntoIntLiteral() throws Exception {
        var prepared = prepareContext(
                "body_insn_enum_value_route.gd",
                """
                        class_name BodyInsnEnumValueRoute
                        extends RefCounted
                        
                        enum State { IDLE, JUMP = 5 }
                        
                        func pick() -> int:
                            return State.JUMP
                        """,
                Map.of("BodyInsnEnumValueRoute", "RuntimeBodyInsnEnumValueRoute"),
                true
        );
        var pickContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnEnumValueRoute",
                "pick"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var literalInsn = requireOnlyInstruction(pickContext.targetFunction(), LiteralIntInsn.class, typedInstruction -> (LiteralIntInsn<Lir>) typedInstruction);
        var returnInsn = requireOnlyReturnInsn(pickContext.targetFunction());

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertEquals(5L, literalInsn.value()),
                () -> assertEquals(LirInstructionOps.resultId(literalInsn), LirSlot.useId(returnInsn.returnValue())),
                () -> assertTrue(
                        allInstructions(pickContext.targetFunction()).stream()
                                .noneMatch(ConstructContainerLiteralInsn.class::isInstance),
                        "value route must not materialize the enum group Dictionary"
                ),
                () -> assertTrue(
                        allInstructions(pickContext.targetFunction()).stream()
                                .noneMatch(LoadStaticInsn.class::isInstance),
                        "script enum constants must not read runtime static storage"
                )
        );
    }

    /// A bare named enum group materializes as the Godot-shaped `{"NAME": value, ...}` generic
    /// Dictionary: per member one String key literal and one int value literal in source order,
    /// then a single `construct_container_literal` with alternating `VariableOperand`s.
    @Test
    void runLowersBareEnumGroupIntoDictionaryLiteral() throws Exception {
        var prepared = prepareContext(
                "body_insn_enum_bare_group.gd",
                """
                        class_name BodyInsnEnumBareGroup
                        extends RefCounted
                        
                        enum State { IDLE, JUMP = 5 }
                        
                        func pick() -> Dictionary:
                            return State
                        """,
                Map.of("BodyInsnEnumBareGroup", "RuntimeBodyInsnEnumBareGroup"),
                true
        );
        var pickContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnEnumBareGroup",
                "pick"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var construct = requireOnlyInstruction(pickContext.targetFunction(), ConstructContainerLiteralInsn.class, typedInstruction -> (ConstructContainerLiteralInsn<Lir>) typedInstruction);
        var returnInsn = requireOnlyReturnInsn(pickContext.targetFunction());

        assertEnumGroupDictionaryEmission(
                pickContext.targetFunction(),
                List.of(Map.entry("IDLE", 0L), Map.entry("JUMP", 5L))
        );
        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertEquals(LirInstructionOps.resultId(construct), LirSlot.useId(returnInsn.returnValue())),
                () -> assertInstanceOf(
                        GdDictionaryType.class,
                        pickContext.targetFunction().getVariableById(requireResultId(construct)).type()
                )
        );
    }

    /// `Other.State.JUMP` keeps the cross-class group elimination: the group step never
    /// materializes and the member folds to its int value, exactly like the value route.
    @Test
    void runLowersCrossClassEnumGroupMemberIntoIntLiteral() throws Exception {
        var prepared = prepareContext(
                "body_insn_enum_cross_member.gd",
                """
                        class_name BodyInsnEnumCrossMember
                        extends RefCounted
                        
                        class Other:
                            enum State { IDLE, JUMP = 5 }
                        
                        func pick() -> int:
                            return Other.State.JUMP
                        """,
                Map.of("BodyInsnEnumCrossMember", "RuntimeBodyInsnEnumCrossMember"),
                true
        );
        var pickContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnEnumCrossMember",
                "pick"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var literalInsn = requireOnlyInstruction(pickContext.targetFunction(), LiteralIntInsn.class, typedInstruction -> (LiteralIntInsn<Lir>) typedInstruction);
        var returnInsn = requireOnlyReturnInsn(pickContext.targetFunction());

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertEquals(5L, literalInsn.value()),
                () -> assertEquals(LirInstructionOps.resultId(literalInsn), LirSlot.useId(returnInsn.returnValue())),
                () -> assertTrue(
                        allInstructions(pickContext.targetFunction()).stream()
                                .noneMatch(ConstructContainerLiteralInsn.class::isInstance),
                        "cross-class group elimination must not materialize the Dictionary"
                ),
                () -> assertTrue(
                        allInstructions(pickContext.targetFunction()).stream()
                                .noneMatch(LoadStaticInsn.class::isInstance),
                        "script enum constants must not read runtime static storage"
                )
        );
    }

    /// Direct cross-class enum constants (`Other.IDLE`) and inherited ones (`Other.PARENT_IDLE`)
    /// resolve to `GdScriptEnumConstant` members through the ordinary type-meta route and fold
    /// to their int values just like the group-qualified forms.
    @Test
    void runLowersCrossClassDirectEnumConstantsIntoIntLiteral() throws Exception {
        var prepared = prepareContext(
                "body_insn_enum_cross_direct.gd",
                """
                        class_name BodyInsnEnumCrossDirect
                        extends RefCounted
                        
                        class Base:
                            enum { PARENT_IDLE = 7 }
                        
                        class Other extends Base:
                            enum { IDLE = 3 }
                        
                        func own() -> int:
                            return Other.IDLE
                        
                        func inherited() -> int:
                            return Other.PARENT_IDLE
                        """,
                Map.of("BodyInsnEnumCrossDirect", "RuntimeBodyInsnEnumCrossDirect"),
                true
        );
        var ownContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnEnumCrossDirect",
                "own"
        );
        var inheritedContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnEnumCrossDirect",
                "inherited"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var ownLiteral = requireOnlyInstruction(ownContext.targetFunction(), LiteralIntInsn.class, typedInstruction -> (LiteralIntInsn<Lir>) typedInstruction);
        var ownReturn = requireOnlyReturnInsn(ownContext.targetFunction());
        var inheritedLiteral = requireOnlyInstruction(inheritedContext.targetFunction(), LiteralIntInsn.class, typedInstruction -> (LiteralIntInsn<Lir>) typedInstruction);
        var inheritedReturn = requireOnlyReturnInsn(inheritedContext.targetFunction());

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertEquals(3L, ownLiteral.value()),
                () -> assertEquals(LirInstructionOps.resultId(ownLiteral), LirSlot.useId(ownReturn.returnValue())),
                () -> assertEquals(7L, inheritedLiteral.value()),
                () -> assertEquals(LirInstructionOps.resultId(inheritedLiteral), LirSlot.useId(inheritedReturn.returnValue())),
                () -> assertTrue(
                        allInstructions(inheritedContext.targetFunction()).stream()
                                .noneMatch(LoadStaticInsn.class::isInstance),
                        "inherited script enum constants must not read runtime static storage"
                )
        );
    }

    /// The cross-class group chain tail (`Other.State` used as a value) keeps the group load and
    /// must emit the exact same Dictionary literal sequence as the bare-group opaque route.
    @Test
    void runLowersCrossClassEnumGroupTailIntoDictionaryLiteral() throws Exception {
        var prepared = prepareContext(
                "body_insn_enum_cross_group_tail.gd",
                """
                        class_name BodyInsnEnumCrossGroupTail
                        extends RefCounted
                        
                        class Other:
                            enum State { IDLE, JUMP = 5 }
                        
                        func pick() -> Dictionary:
                            return Other.State
                        """,
                Map.of("BodyInsnEnumCrossGroupTail", "RuntimeBodyInsnEnumCrossGroupTail"),
                true
        );
        var pickContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnEnumCrossGroupTail",
                "pick"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var construct = requireOnlyInstruction(pickContext.targetFunction(), ConstructContainerLiteralInsn.class, typedInstruction -> (ConstructContainerLiteralInsn<Lir>) typedInstruction);
        var returnInsn = requireOnlyReturnInsn(pickContext.targetFunction());

        assertEnumGroupDictionaryEmission(
                pickContext.targetFunction(),
                List.of(Map.entry("IDLE", 0L), Map.entry("JUMP", 5L))
        );
        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertEquals(LirInstructionOps.resultId(construct), LirSlot.useId(returnInsn.returnValue())),
                () -> assertInstanceOf(
                        GdDictionaryType.class,
                        pickContext.targetFunction().getVariableById(requireResultId(construct)).type()
                )
        );
    }

    /// `Other.State["IDLE"]` keeps Dictionary semantics end to end: the group materializes, the
    /// subscript reads from the materialized Dictionary at runtime (the generic Variant get with
    /// a packed key is the existing subscript-route shape for this chain form), and the member
    /// value must not fold into the returned slot (only the two Dictionary value literals may
    /// exist).
    @Test
    void runLowersCrossClassEnumGroupSubscriptThroughDictionarySemantics() throws Exception {
        var prepared = prepareContext(
                "body_insn_enum_cross_subscript.gd",
                """
                        class_name BodyInsnEnumCrossSubscript
                        extends RefCounted
                        
                        class Other:
                            enum State { IDLE, JUMP = 5 }
                        
                        func pick() -> int:
                            return Other.State["IDLE"]
                        """,
                Map.of("BodyInsnEnumCrossSubscript", "RuntimeBodyInsnEnumCrossSubscript"),
                true
        );
        var pickContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnEnumCrossSubscript",
                "pick"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var construct = requireOnlyInstruction(pickContext.targetFunction(), ConstructContainerLiteralInsn.class, typedInstruction -> (ConstructContainerLiteralInsn<Lir>) typedInstruction);
        var variantGet = requireOnlyInstruction(pickContext.targetFunction(), VariantGetInsn.class, typedInstruction -> (VariantGetInsn<Lir>) typedInstruction);
        var intLiterals = allInstructions(pickContext.targetFunction()).stream()
                .filter(LiteralIntInsn.class::isInstance)
                .map(typedInstruction -> (LiteralIntInsn<Lir>) typedInstruction)
                .toList();

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertEquals(4, construct.elements().size()),
                () -> assertEquals(
                        List.of(0L, 5L),
                        intLiterals.stream().map(LiteralIntInsn::value).toList(),
                        "only the two Dictionary value literals may be emitted; no folded member constant"
                ),
                () -> assertEquals(
                        LirInstructionOps.resultId(construct),
                        LirSlot.useId(variantGet.variant()),
                        "subscript must read from the materialized enum group Dictionary"
                ),
                () -> assertTrue(
                        intLiterals.stream().noneMatch(insn -> LirInstructionOps.resultId(insn).equals(LirInstructionOps.resultId(variantGet))),
                        "subscript result must come from the Dictionary read, not a folded literal"
                )
        );
    }

    /// Engine enum members (`Side.SIDE_LEFT`) must keep the existing TYPE_META `LoadStaticInsn`
    /// route: the script-enum fold branches key on `GdScriptEnumConstant`/`GdScriptEnumGroup`
    /// declaration sites and must not reroute engine metadata to a literal.
    @Test
    void runKeepsEngineEnumMemberOnStaticLoadRoute() throws Exception {
        var prepared = prepareContext(
                "body_insn_engine_enum_route.gd",
                """
                        class_name BodyInsnEngineEnumRoute
                        extends RefCounted
                        
                        func side() -> int:
                            return Side.SIDE_LEFT
                        """,
                Map.of("BodyInsnEngineEnumRoute", "RuntimeBodyInsnEngineEnumRoute"),
                true
        );
        var sideContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnEngineEnumRoute",
                "side"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var staticLoad = requireOnlyInstruction(sideContext.targetFunction(), LoadStaticInsn.class, typedInstruction -> (LoadStaticInsn<Lir>) typedInstruction);

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertEquals("SIDE_LEFT", staticLoad.staticName()),
                () -> assertTrue(
                        allInstructions(sideContext.targetFunction()).stream()
                                .noneMatch(ConstructContainerLiteralInsn.class::isInstance)
                )
        );
    }

    /// Two group materializations in one function must not share key/value temp slots: the
    /// dedicated allocator counter never rewinds, so each emission owns a fresh slot set.
    @Test
    void runAllocatesDistinctTempsForRepeatedEnumGroupMaterialization() throws Exception {
        var prepared = prepareContext(
                "body_insn_enum_group_twice.gd",
                """
                        class_name BodyInsnEnumGroupTwice
                        extends RefCounted
                        
                        enum State { IDLE, JUMP = 5 }
                        
                        func pair() -> Dictionary:
                            var first = State
                            var second = State
                            return first
                        """,
                Map.of("BodyInsnEnumGroupTwice", "RuntimeBodyInsnEnumGroupTwice"),
                true
        );
        var pairContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnEnumGroupTwice",
                "pair"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var constructs = allInstructions(pairContext.targetFunction()).stream()
                .filter(ConstructContainerLiteralInsn.class::isInstance)
                .map(typedInstruction -> (ConstructContainerLiteralInsn<Lir>) typedInstruction)
                .toList();
        var operandSlotIds = constructs.stream()
                .flatMap(construct -> construct.elements().stream())
                .map(operand -> ((LirSlot) operand).id())
                .toList();

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertEquals(2, constructs.size()),
                () -> assertNotEquals(LirInstructionOps.resultId(constructs.getFirst()), LirInstructionOps.resultId(constructs.get(1))),
                () -> assertEquals(8, operandSlotIds.size()),
                () -> assertEquals(
                        8,
                        operandSlotIds.stream().distinct().count(),
                        "each materialization must own a fresh key/value temp slot set"
                ),
                () -> assertTrue(
                        operandSlotIds.stream()
                                .allMatch(slotId -> pairContext.targetFunction().getVariableById(slotId) != null),
                        "every key/value temp slot must be registered on the function"
                )
        );
    }

    /// The call continuation `Other.State.keys()` materializes the group Dictionary once and
    /// calls `keys` on that very slot, closing the group -> call receiver chain end to end.
    @Test
    void runLowersEnumGroupCallContinuationOnMaterializedDictionary() throws Exception {
        var prepared = prepareContext(
                "body_insn_enum_group_keys.gd",
                """
                        class_name BodyInsnEnumGroupKeys
                        extends RefCounted
                        
                        class Other:
                            enum State { IDLE, JUMP = 5 }
                        
                        func names() -> Array:
                            return Other.State.keys()
                        """,
                Map.of("BodyInsnEnumGroupKeys", "RuntimeBodyInsnEnumGroupKeys"),
                true
        );
        var namesContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnEnumGroupKeys",
                "names"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var construct = requireOnlyInstruction(namesContext.targetFunction(), ConstructContainerLiteralInsn.class, typedInstruction -> (ConstructContainerLiteralInsn<Lir>) typedInstruction);
        var call = requireOnlyInstruction(namesContext.targetFunction(), CallMethodInsn.class, typedInstruction -> (CallMethodInsn<Lir>) typedInstruction);
        var returnInsn = requireOnlyReturnInsn(namesContext.targetFunction());

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertEquals("keys", call.methodName()),
                () -> assertEquals(
                        LirInstructionOps.resultId(construct),
                        LirSlot.useId(call.object()),
                        "keys() must be called on the materialized enum group Dictionary slot"
                ),
                () -> assertEquals(LirInstructionOps.resultId(call), LirSlot.useId(returnInsn.returnValue()))
        );
    }

    @Test
    void runLowersMinimumIntegerLocalAndReturnAsDirectSignedLiterals() throws Exception {
        var module = parseModule(
                List.of(new SourceFixture("body_insn_minimum_integer.gd", """
                        class_name BodyInsnMinimumInteger
                        extends RefCounted
                        
                        func ping() -> int:
                            var minimum = -9223372036854775808
                            return -0x8000000000000000
                        
                        func ordinary() -> int:
                            return -7
                        """)),
                Map.of("BodyInsnMinimumInteger", "RuntimeBodyInsnMinimumInteger")
        );
        var source = module.units().getFirst().ast().statements().stream()
                .filter(FunctionDeclaration.class::isInstance)
                .map(FunctionDeclaration.class::cast)
                .filter(declaration -> declaration.name().equals("ping"))
                .findFirst()
                .orElseThrow();
        var local = assertInstanceOf(VariableDeclaration.class, source.body().statements().getFirst());
        var returnStatement = assertInstanceOf(ReturnStatement.class, source.body().statements().getLast());
        var initializer = assertInstanceOf(UnaryExpression.class, local.value());
        var returnValue = assertInstanceOf(UnaryExpression.class, returnStatement.value());
        var defaultProcedures = new FrontendBodyOwnerProcedures();
        var suiteResolver = new FrontendSuiteResolver(new FrontendStatementResolver(new FrontendStatementResolver.OwnerProcedures() {
            @Override
            public void runExprType(@NotNull FrontendSuiteContext context, @NotNull Node root) {
                if (root == local || root == returnStatement) {
                    // Publish signed roots only so any attempted CFG read of a magnitude fails.
                    context.typedEnvironment().putExpressionType(
                            FrontendSemanticStage.EXPR_TYPE,
                            root == local ? initializer : returnValue,
                            FrontendExpressionType.resolved(GdIntType.INT)
                    );
                } else {
                    defaultProcedures.runExprType(context, root);
                }
            }

            @Override
            public void runVarTypePost(@NotNull FrontendSuiteContext context, @NotNull Node root) {
                defaultProcedures.runVarTypePost(context, root);
            }
        }));
        var diagnostics = new DiagnosticManager();
        var lowering = new FrontendLoweringContext(module, new ClassRegistry(ExtensionApiLoader.loadDefault()), diagnostics);
        new FrontendLoweringAnalysisPass(new FrontendSemanticAnalyzer(new FrontendInterfacePhase(), suiteResolver)).run(lowering);
        assertFalse(diagnostics.hasErrors(), () -> diagnostics.snapshot().toString());
        var expressionTypes = lowering.requireAnalysisData().expressionTypes();
        assertFalse(expressionTypes.containsKey(initializer.operand()));
        assertFalse(expressionTypes.containsKey(returnValue.operand()));
        new FrontendLoweringClassSkeletonPass().run(lowering);
        new FrontendLoweringFunctionPreparationPass().run(lowering);
        new FrontendLoweringBuildCfgPass().run(lowering);

        var contexts = lowering.requireFunctionLoweringContexts();
        var ping = requireContext(
                contexts, FunctionLoweringContext.Kind.EXECUTABLE_BODY, "RuntimeBodyInsnMinimumInteger", "ping"
        ).targetFunction();
        var ordinary = requireContext(
                contexts, FunctionLoweringContext.Kind.EXECUTABLE_BODY, "RuntimeBodyInsnMinimumInteger", "ordinary"
        ).targetFunction();
        new FrontendLoweringBodyInsnPass().run(lowering);

        var instructions = allInstructions(ping);
        var literals = instructions.stream().filter(LiteralIntInsn.class::isInstance).map(typedInstruction -> (LiteralIntInsn<Lir>) typedInstruction).toList();
        var initializerPack = instructions.stream()
                .filter(PackVariantInsn.class::isInstance)
                .map(typedInstruction -> (PackVariantInsn<Lir>) typedInstruction)
                .filter(pack -> LirSlot.useId(pack.value()).equals(LirInstructionOps.resultId(literals.getFirst())))
                .findFirst()
                .orElseThrow();
        assertAll(
                () -> assertFalse(diagnostics.hasErrors()),
                () -> assertEquals(List.of(Long.MIN_VALUE, Long.MIN_VALUE), literals.stream().map(LiteralIntInsn::value).toList()),
                () -> assertEquals("cfg_tmp_minimum_0", LirInstructionOps.resultId(literals.getFirst())),
                () -> assertEquals(LirInstructionOps.resultId(initializerPack), assignSourcesByTarget(instructions).get("minimum")),
                () -> assertEquals(LirInstructionOps.resultId(literals.getLast()), LirSlot.useId(requireOnlyReturnInsn(ping).returnValue())),
                () -> assertEquals(0, countInstructions(instructions, UnaryOpInsn.class)),
                () -> assertEquals(1, countInstructions(allInstructions(ordinary), UnaryOpInsn.class))
        );
    }

    @Test
    void runLowersSourceMinimumIntegerLocalAndReturnAsDirectSignedLiterals() throws Exception {
        var ping = lowerSourcePingFunction("body_insn_source_minimum_integer.gd", "BodyInsnSourceMinimumInteger", """
                class_name BodyInsnSourceMinimumInteger
                extends RefCounted

                func ping() -> int:
                    var minimum = -9223372036854775808
                    return -9223372036854775808
                """);
        var declaration = assertInstanceOf(FunctionDeclaration.class, ping.sourceOwner());
        var local = assertInstanceOf(VariableDeclaration.class, declaration.body().statements().getFirst());
        var returned = assertInstanceOf(ReturnStatement.class, declaration.body().statements().getLast());
        var initializer = assertInstanceOf(UnaryExpression.class, local.value());
        var returnedValue = assertInstanceOf(UnaryExpression.class, returned.value());
        var types = ping.analysisData().expressionTypes();
        var resolvedInt = FrontendExpressionType.resolved(GdIntType.INT);
        var valueOps = ping.requireFrontendCfgGraph().nodes().values().stream()
                .filter(FrontendCfgGraph.SequenceNode.class::isInstance)
                .map(FrontendCfgGraph.SequenceNode.class::cast)
                .flatMap(sequence -> sequence.items().stream())
                .filter(ValueOpItem.class::isInstance)
                .map(ValueOpItem.class::cast)
                .toList();
        var constants = valueOps.stream().filter(IntConstantItem.class::isInstance).map(IntConstantItem.class::cast).toList();
        assertEquals(2, constants.size());

        var function = ping.targetFunction();
        var instructions = allInstructions(function);
        var literals = instructions.stream().filter(LiteralIntInsn.class::isInstance).map(typedInstruction -> (LiteralIntInsn<Lir>) typedInstruction).toList();
        assertEquals(List.of(Long.MIN_VALUE, Long.MIN_VALUE), literals.stream().map(LiteralIntInsn::value).toList());
        var localLiteralId = LirInstructionOps.resultId(literals.getFirst());
        assertNotNull(localLiteralId);
        var localPack = requirePackOf(function, localLiteralId);
        assertAll(
                () -> assertEquals(resolvedInt, types.get(initializer)),
                () -> assertEquals(resolvedInt, types.get(returnedValue)),
                () -> assertEquals(resolvedInt, types.get(initializer.operand()), "Sema claims the local magnitude"),
                () -> assertEquals(resolvedInt, types.get(returnedValue.operand()), "Sema claims the return magnitude"),
                () -> assertFalse(valueOps.stream().anyMatch(item ->
                        item.anchor() == initializer.operand() || item.anchor() == returnedValue.operand()
                ), "CFG must not evaluate either magnitude separately"),
                () -> assertSame(initializer, constants.getFirst().anchor()),
                () -> assertSame(returnedValue, constants.getLast().anchor()),
                () -> assertEquals(List.of(Long.MIN_VALUE, Long.MIN_VALUE), constants.stream().map(IntConstantItem::value).toList()),
                () -> assertEquals("cfg_tmp_minimum_0", localLiteralId),
                () -> assertEquals(LirInstructionOps.resultId(localPack), assignSourcesByTarget(instructions).get("minimum")),
                () -> assertEquals(LirInstructionOps.resultId(literals.getLast()), LirSlot.useId(requireOnlyReturnInsn(function).returnValue())),
                () -> assertEquals(0, countInstructions(instructions, UnaryOpInsn.class))
        );
    }

    @Test
    void runLowersIntegerLiteralsAcrossRadixesAndSeparators() throws Exception {
        var prepared = prepareContext(
                "body_insn_int_literal_lexemes.gd",
                """
                        class_name BodyInsnIntLiteralLexemes
                        extends RefCounted
                        
                        func ping() -> int:
                            var hex = 0xF0
                            var bin = 0b101
                            var decimal = 15
                            var sep = 1_000_000
                            return hex + bin + decimal + sep
                        """,
                Map.of("BodyInsnIntLiteralLexemes", "RuntimeBodyInsnIntLiteralLexemes"),
                true
        );
        var pingContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnIntLiteralLexemes",
                "ping"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var literalValues = allInstructions(pingContext.targetFunction()).stream()
                .filter(LiteralIntInsn.class::isInstance)
                .map(typedInstruction -> (LiteralIntInsn<Lir>) typedInstruction)
                .map(LiteralIntInsn::value)
                .toList();
        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertEquals(List.of(0xF0L, 0b101L, 15L, 1_000_000L), literalValues)
        );
    }

    /// Octal remains supported by the integer lexeme utility, not by the source parser.
    @Test
    void parserRejectsOctalSourceAndRetainsFollowingDeclaration() {
        var diagnostics = new DiagnosticManager();
        var unit = new GdScriptParserService().parseUnit(
                Path.of("tmp", "body_insn_octal_source.gd"),
                """
                        var bad = 0o17
                        var after = 1
                        """,
                diagnostics
        );
        var published = diagnostics.snapshot().asList();
        var lexicalErrorRanges = published.stream()
                .filter(diagnostic -> DiagnosticCodes.LEXICAL_ERROR.equals(diagnostic.category())
                        && diagnostic.severity() == FrontendDiagnosticSeverity.ERROR)
                .map(FrontendDiagnostic::range)
                .toList();
        var after = assertInstanceOf(VariableDeclaration.class, unit.ast().statements().getLast());

        assertAll(
                () -> assertFalse(unit.parseFailed()),
                () -> assertEquals(
                        List.of(new FrontendRange(10, 11, new FrontendPoint(1, 11), new FrontendPoint(1, 12))),
                        lexicalErrorRanges
                ),
                () -> assertFalse(published.stream().anyMatch(diagnostic -> "parse.internal".equals(diagnostic.category()))),
                () -> assertEquals("after", after.name()),
                () -> assertEquals("1", assertInstanceOf(LiteralExpression.class, after.value()).sourceText())
        );
    }

    @Test
    void runLowersFloatLiteralsWithSeparatorsAndExponents() throws Exception {
        var prepared = prepareContext(
                "body_insn_float_literal_lexemes.gd",
                """
                        class_name BodyInsnFloatLiteralLexemes
                        extends RefCounted
                        
                        func ping() -> float:
                            var frac = 1.5
                            var sep = 1_000.5
                            var exp = 1.5e-2
                            return frac + sep + exp
                        """,
                Map.of("BodyInsnFloatLiteralLexemes", "RuntimeBodyInsnFloatLiteralLexemes"),
                true
        );
        var pingContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnFloatLiteralLexemes",
                "ping"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var literalValues = allInstructions(pingContext.targetFunction()).stream()
                .filter(LiteralFloatInsn.class::isInstance)
                .map(typedInstruction -> (LiteralFloatInsn<Lir>) typedInstruction)
                .map(LiteralFloatInsn::value)
                .toList();
        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertEquals(List.of(1.5, 1_000.5, 1.5e-2), literalValues)
        );
    }

    @Test
    void runLowersBareExtremeConstantIdentifierIntoInt64Literal() throws Exception {
        var prepared = prepareContext(
                "body_insn_bare_extreme_constant.gd",
                """
                        class_name BodyInsnBareExtremeConstant
                        extends RefCounted
                        
                        func ping() -> int:
                            return INT64_MAX
                        """,
                Map.of("BodyInsnBareExtremeConstant", "RuntimeBodyInsnBareExtremeConstant"),
                true
        );
        var pingContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnBareExtremeConstant",
                "ping"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var literalInsn = requireOnlyInstruction(pingContext.targetFunction(), LiteralIntInsn.class, typedInstruction -> (LiteralIntInsn<Lir>) typedInstruction);
        var returnInsn = requireOnlyReturnInsn(pingContext.targetFunction());

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertEquals(Long.MAX_VALUE, literalInsn.value()),
                () -> assertEquals(LirInstructionOps.resultId(literalInsn), LirSlot.useId(returnInsn.returnValue()))
        );
    }

    @Test
    void runLowersStringLiteralPropertyInitializerIntoNormalizedPayloadWhileAstKeepsRawLexeme() throws Exception {
        var prepared = prepareContext(
                "body_insn_property_string_literal.gd",
                """
                        class_name BodyInsnPropertyStringLiteral
                        extends RefCounted
                        
                        var ready_value: String = "line\\nbreak"
                        
                        func ping() -> String:
                            return ready_value
                        """,
                Map.of("BodyInsnPropertyStringLiteral", "RuntimeBodyInsnPropertyStringLiteral"),
                true
        );
        var initContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.PROPERTY_INIT,
                "RuntimeBodyInsnPropertyStringLiteral",
                "_field_init_ready_value"
        );
        var sourceLiteral = findLiteralExpression(prepared.module().units().getFirst().ast(), "\"line\\nbreak\"");

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var initFunction = initContext.targetFunction();
        var instructions = allInstructions(initFunction);
        var literalInsn = requireOnlyInstruction(initFunction, LiteralStringInsn.class, typedInstruction -> (LiteralStringInsn<Lir>) typedInstruction);
        var returnInsn = requireOnlyReturnInsn(initFunction);
        var selfParameter = initFunction.getParameter(0);
        var selfParameterName = selfParameter == null ? null : selfParameter.name();

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertEquals("\"line\\nbreak\"", sourceLiteral.sourceText()),
                () -> assertEquals("line\nbreak", literalInsn.value()),
                () -> assertNotEquals(sourceLiteral.sourceText(), literalInsn.value()),
                () -> assertEquals("seq_0", initFunction.getEntryBlockId()),
                () -> assertEquals(2, initFunction.getBasicBlockCount()),
                () -> assertEquals(1, initFunction.getParameters().size()),
                () -> assertInstanceOf(LirParameterDef.class, selfParameter),
                () -> assertEquals("self", selfParameterName),
                () -> assertEquals(0, countInstructions(instructions, PackVariantInsn.class)),
                () -> assertEquals(0, countInstructions(instructions, UnpackVariantInsn.class)),
                () -> assertEquals(LirInstructionOps.resultId(literalInsn), LirSlot.useId(returnInsn.returnValue()))
        );
    }

    @Test
    void runLowersStringNameLiteralReturnIntoNormalizedPayloadWhileAstKeepsRawLexeme() throws Exception {
        var prepared = prepareContext(
                "body_insn_string_name_literal.gd",
                """
                        class_name BodyInsnStringNameLiteral
                        extends RefCounted
                        
                        func ping() -> StringName:
                            return &"Hero_Node"
                        """,
                Map.of("BodyInsnStringNameLiteral", "RuntimeBodyInsnStringNameLiteral"),
                true
        );
        var pingContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnStringNameLiteral",
                "ping"
        );
        var sourceLiteral = findLiteralExpression(prepared.module().units().getFirst().ast(), "&\"Hero_Node\"");

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var pingFunction = pingContext.targetFunction();
        var instructions = allInstructions(pingFunction);
        var literalInsn = requireOnlyInstruction(pingFunction, LiteralStringNameInsn.class, typedInstruction -> (LiteralStringNameInsn<Lir>) typedInstruction);
        var returnInsn = requireOnlyReturnInsn(pingFunction);
        var selfParameter = pingFunction.getParameter(0);
        var selfParameterName = selfParameter == null ? null : selfParameter.name();

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertEquals("&\"Hero_Node\"", sourceLiteral.sourceText()),
                () -> assertEquals("Hero_Node", literalInsn.value()),
                () -> assertNotEquals(sourceLiteral.sourceText(), literalInsn.value()),
                () -> assertEquals("seq_0", pingFunction.getEntryBlockId()),
                () -> assertEquals(2, pingFunction.getBasicBlockCount()),
                () -> assertEquals(1, pingFunction.getParameters().size()),
                () -> assertInstanceOf(LirParameterDef.class, selfParameter),
                () -> assertEquals("self", selfParameterName),
                () -> assertEquals(0, countInstructions(instructions, PackVariantInsn.class)),
                () -> assertEquals(0, countInstructions(instructions, UnpackVariantInsn.class)),
                () -> assertEquals(LirInstructionOps.resultId(literalInsn), LirSlot.useId(returnInsn.returnValue()))
        );
    }

    @Test
    void runLowersNodePathLiteralReturnIntoNormalizedPayloadWhileAstKeepsRawLexeme() throws Exception {
        var prepared = prepareContext(
                "body_insn_node_path_literal.gd",
                """
                        class_name BodyInsnNodePathLiteral
                        extends RefCounted
                        
                        func ping() -> NodePath:
                            return ^"Scene Child"
                        """,
                Map.of("BodyInsnNodePathLiteral", "RuntimeBodyInsnNodePathLiteral"),
                true
        );
        var pingContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnNodePathLiteral",
                "ping"
        );
        var sourceLiteral = findLiteralExpression(
                prepared.module().units().getFirst().ast(),
                "^\"Scene Child\""
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var pingFunction = pingContext.targetFunction();
        var literalInsn = requireOnlyInstruction(pingFunction, LiteralNodePathInsn.class, typedInstruction -> (LiteralNodePathInsn<Lir>) typedInstruction);
        var returnInsn = requireOnlyReturnInsn(pingFunction);

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertEquals("^\"Scene Child\"", sourceLiteral.sourceText()),
                () -> assertEquals("Scene Child", literalInsn.value()),
                () -> assertNotEquals(sourceLiteral.sourceText(), literalInsn.value()),
                () -> assertEquals(GdNodePathType.NODE_PATH, requireVariableType(pingFunction, LirInstructionOps.resultId(literalInsn))),
                () -> assertEquals(LirInstructionOps.resultId(literalInsn), LirSlot.useId(returnInsn.returnValue()))
        );
    }

    @Test
    void runLowersNodePathLiteralPropertyInitializer() throws Exception {
        var prepared = prepareContext(
                "body_insn_property_node_path_literal.gd",
                """
                        class_name BodyInsnPropertyNodePathLiteral
                        extends RefCounted
                        
                        var spawn_path: NodePath = ^"Spawns/Enemy"
                        """,
                Map.of("BodyInsnPropertyNodePathLiteral", "RuntimeBodyInsnPropertyNodePathLiteral"),
                true
        );
        var initContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.PROPERTY_INIT,
                "RuntimeBodyInsnPropertyNodePathLiteral",
                "_field_init_spawn_path"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var initFunction = initContext.targetFunction();
        var literalInsn = requireOnlyInstruction(initFunction, LiteralNodePathInsn.class, typedInstruction -> (LiteralNodePathInsn<Lir>) typedInstruction);
        var returnInsn = requireOnlyReturnInsn(initFunction);

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertEquals("Spawns/Enemy", literalInsn.value()),
                () -> assertEquals(GdNodePathType.NODE_PATH, requireVariableType(initFunction, LirInstructionOps.resultId(literalInsn))),
                () -> assertEquals(LirInstructionOps.resultId(literalInsn), LirSlot.useId(returnInsn.returnValue()))
        );
    }

    @Test
    void runLowersNodePathLiteralStaticVarInitializer() throws Exception {
        var prepared = prepareContext(
                "body_insn_static_node_path_literal.gd",
                """
                        class_name BodyInsnStaticNodePathLiteral
                        extends RefCounted
                        
                        static var shared_path: NodePath = ^"Shared/Path"
                        """,
                Map.of("BodyInsnStaticNodePathLiteral", "RuntimeBodyInsnStaticNodePathLiteral"),
                true
        );
        var initContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.PROPERTY_INIT,
                "RuntimeBodyInsnStaticNodePathLiteral",
                "_field_init_shared_path"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var initFunction = initContext.targetFunction();
        var literalInsn = requireOnlyInstruction(initFunction, LiteralNodePathInsn.class, typedInstruction -> (LiteralNodePathInsn<Lir>) typedInstruction);

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertTrue(initFunction.isStatic()),
                () -> assertEquals(0, initFunction.getParameterCount()),
                () -> assertEquals("Shared/Path", literalInsn.value()),
                () -> assertEquals(GdNodePathType.NODE_PATH, requireVariableType(initFunction, LirInstructionOps.resultId(literalInsn)))
        );
    }

    @Test
    void runLowersNodePathLiteralAsEngineCallArgument() throws Exception {
        var prepared = prepareContext(
                "body_insn_node_path_call_arg.gd",
                """
                        class_name BodyInsnNodePathCallArg
                        extends Node
                        
                        func ping() -> Node:
                            return get_node_or_null(^"SceneChild")
                        """,
                Map.of("BodyInsnNodePathCallArg", "RuntimeBodyInsnNodePathCallArg"),
                true
        );
        var pingContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnNodePathCallArg",
                "ping"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var pingFunction = pingContext.targetFunction();
        var literalInsn = requireOnlyInstruction(pingFunction, LiteralNodePathInsn.class, typedInstruction -> (LiteralNodePathInsn<Lir>) typedInstruction);
        var callInsn = requireOnlyInstruction(pingFunction, CallMethodInsn.class, typedInstruction -> (CallMethodInsn<Lir>) typedInstruction);
        var returnInsn = requireOnlyReturnInsn(pingFunction);

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertEquals("SceneChild", literalInsn.value()),
                () -> assertEquals(GdNodePathType.NODE_PATH, requireVariableType(pingFunction, LirInstructionOps.resultId(literalInsn))),
                () -> assertEquals("get_node_or_null", callInsn.methodName()),
                () -> assertEquals(LirInstructionOps.resultId(literalInsn), onlyVariableOperandId(callInsn.args())),
                () -> assertEquals(LirInstructionOps.resultId(callInsn), LirSlot.useId(returnInsn.returnValue()))
        );
    }

    @Test
    void runLowersNodePathLiteralAsHasNodeArgument() throws Exception {
        var prepared = prepareContext(
                "body_insn_node_path_has_node.gd",
                """
                        class_name BodyInsnNodePathHasNode
                        extends Node
                        
                        func ping() -> bool:
                            return has_node(^"SceneChild")
                        """,
                Map.of("BodyInsnNodePathHasNode", "RuntimeBodyInsnNodePathHasNode"),
                true
        );
        var pingContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnNodePathHasNode",
                "ping"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var pingFunction = pingContext.targetFunction();
        var literalInsn = requireOnlyInstruction(pingFunction, LiteralNodePathInsn.class, typedInstruction -> (LiteralNodePathInsn<Lir>) typedInstruction);
        var callInsn = requireOnlyInstruction(pingFunction, CallMethodInsn.class, typedInstruction -> (CallMethodInsn<Lir>) typedInstruction);
        var returnInsn = requireOnlyReturnInsn(pingFunction);

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertEquals("SceneChild", literalInsn.value()),
                () -> assertEquals("has_node", callInsn.methodName()),
                () -> assertEquals(LirInstructionOps.resultId(literalInsn), onlyVariableOperandId(callInsn.args())),
                () -> assertEquals(LirInstructionOps.resultId(callInsn), LirSlot.useId(returnInsn.returnValue()))
        );
    }

    @Test
    void runLowersNodePathLiteralAsTypedDictionaryValueElement() throws Exception {
        var prepared = prepareContext(
                "body_insn_node_path_dictionary_value.gd",
                """
                        class_name BodyInsnNodePathDictionaryValue
                        extends RefCounted
                        
                        func ping() -> Dictionary:
                            var table: Dictionary[int, NodePath] = {1: ^"a/b"}
                            return table
                        """,
                Map.of("BodyInsnNodePathDictionaryValue", "RuntimeBodyInsnNodePathDictionaryValue"),
                true
        );
        var pingContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnNodePathDictionaryValue",
                "ping"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var pingFunction = pingContext.targetFunction();
        var literalInsn = requireOnlyInstruction(pingFunction, LiteralNodePathInsn.class, typedInstruction -> (LiteralNodePathInsn<Lir>) typedInstruction);
        var constructInsn = requireOnlyInstruction(pingFunction, ConstructContainerLiteralInsn.class, typedInstruction -> (ConstructContainerLiteralInsn<Lir>) typedInstruction);

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertEquals("a/b", literalInsn.value()),
                () -> assertEquals(GdNodePathType.NODE_PATH, requireVariableType(pingFunction, LirInstructionOps.resultId(literalInsn))),
                // The typed dictionary's value operand is the literal slot directly (no Variant pack).
                () -> assertEquals(2, constructInsn.elements().size()),
                () -> assertEquals(
                        LirInstructionOps.resultId(literalInsn),
                        assertInstanceOf(LirSlot.class, constructInsn.elements().get(1)).id()
                )
        );
    }

    @Test
    void runLowersGetNodeShorthandAsEngineGetNodeCallTriple() throws Exception {
        var prepared = prepareContext(
                "body_insn_get_node_shorthand.gd",
                """
                        class_name BodyInsnGetNodeShorthand
                        extends Node
                        
                        func probe() -> Node:
                            return $Camera3D
                        """,
                Map.of("BodyInsnGetNodeShorthand", "RuntimeBodyInsnGetNodeShorthand"),
                true
        );
        var probeContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnGetNodeShorthand",
                "probe"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var probeFunction = probeContext.targetFunction();
        var literalInsn = requireOnlyInstruction(probeFunction, LiteralNodePathInsn.class, typedInstruction -> (LiteralNodePathInsn<Lir>) typedInstruction);
        var assignInsn = requireOnlyInstruction(probeFunction, AssignInsn.class, AssignInsn.class::cast);
        var callInsn = requireOnlyInstruction(probeFunction, CallMethodInsn.class, typedInstruction -> (CallMethodInsn<Lir>) typedInstruction);
        var returnInsn = requireOnlyReturnInsn(probeFunction);
        var orderedInsns = allInstructions(probeFunction);

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors(), prepared.diagnostics().snapshot()::toString),
                // 1. literal_node_path carries the decoded payload (no `$` prefix, no quotes).
                () -> assertEquals("Camera3D", literalInsn.value()),
                () -> assertEquals(GdNodePathType.NODE_PATH, requireVariableType(probeFunction, LirInstructionOps.resultId(literalInsn))),
                // 2. The receiver temp is statically typed `Node` — not the GDCC class type of
                // `self` — so backend method resolution pins the ENGINE `Node.get_node` route.
                () -> assertEquals("self", LirSlot.useId(assignInsn.source())),
                () -> assertEquals(
                        new GdObjectType("Node"),
                        requireVariableType(probeFunction, LirInstructionOps.resultId(assignInsn))
                ),
                // 3. call_method "get_node" on the upcast receiver with the path as only argument.
                () -> assertEquals("get_node", callInsn.methodName()),
                () -> assertEquals(LirInstructionOps.resultId(assignInsn), LirSlot.useId(callInsn.object())),
                () -> assertEquals(
                        LirInstructionOps.resultId(literalInsn),
                        onlyVariableOperandId(callInsn.args())
                ),
                () -> assertEquals(new GdObjectType("Node"), requireVariableType(probeFunction, LirInstructionOps.resultId(callInsn))),
                () -> assertEquals(LirInstructionOps.resultId(callInsn), LirSlot.useId(returnInsn.returnValue())),
                // Ordering: both operands must materialize before the call.
                () -> assertTrue(orderedInsns.indexOf(literalInsn) < orderedInsns.indexOf(callInsn)),
                () -> assertTrue(orderedInsns.indexOf(assignInsn) < orderedInsns.indexOf(callInsn))
        );
    }

    @Test
    void runLowersGetNodeUniqueNameAndQuotedForms() throws Exception {
        var prepared = prepareContext(
                "body_insn_get_node_forms.gd",
                """
                        class_name BodyInsnGetNodeForms
                        extends Node
                        
                        func probe() -> Node:
                            var spaced = $"Name With Space"
                            var unique = %Unique
                            var unique_spaced = %"Wide Name"
                            return unique
                        """,
                Map.of("BodyInsnGetNodeForms", "RuntimeBodyInsnGetNodeForms"),
                true
        );
        var probeContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnGetNodeForms",
                "probe"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var probeFunction = probeContext.targetFunction();
        var literalPayloads = allInstructions(probeFunction).stream()
                .filter(LiteralNodePathInsn.class::isInstance)
                .map(typedInstruction -> (LiteralNodePathInsn<Lir>) typedInstruction)
                .map(LiteralNodePathInsn::value)
                .toList();

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors(), prepared.diagnostics().snapshot()::toString),
                // Quoted forms are decoded (quotes stripped); the `%` unique-name prefix is kept
                // verbatim because the runtime Node implementation resolves it.
                () -> assertEquals(List.of("Name With Space", "%Unique", "%Wide Name"), literalPayloads),
                () -> assertEquals(3, allInstructions(probeFunction).stream()
                        .filter(CallMethodInsn.class::isInstance)
                        .map(typedInstruction -> (CallMethodInsn<Lir>) typedInstruction)
                        .filter(insn -> insn.methodName().equals("get_node"))
                        .count())
        );
    }

    @Test
    void runLowersOnreadyGetNodeFormsThroughPropertyInitHelpers() throws Exception {
        // The fixture also declares a same-name `get_node(NodePath)` script method: the
        // shorthand must still take the native `Node.get_node` route because its receiver
        // temp is statically pinned to `Node`, not the script class.
        var prepared = prepareContext(
                "body_insn_onready_get_node_init.gd",
                """
                        class_name BodyInsnOnreadyGetNodeInit
                        extends Node
                        
                        func get_node(path: NodePath) -> Node:
                            return self
                        
                        @onready var child: Node = $Child
                        @onready var nested: Node = $Branch/Leaf
                        @onready var spaced: Node = $"Name With Space"
                        @onready var unique: Node = %Unique
                        @onready var unique_spaced: Node = %"Wide Name"
                        @onready var untyped_child = $Child
                        """,
                Map.of("BodyInsnOnreadyGetNodeInit", "RuntimeBodyInsnOnreadyGetNodeInit"),
                true
        );
        var contexts = prepared.context().requireFunctionLoweringContexts();
        var classDef = prepared.context().requireLirModule().getClassDefs().stream()
                .filter(candidate -> candidate.getName().equals("RuntimeBodyInsnOnreadyGetNodeInit"))
                .findFirst()
                .orElseThrow(() -> new AssertionError("Missing RuntimeBodyInsnOnreadyGetNodeInit class def"));

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var expectedPayloads = Map.of(
                "child", "Child",
                "nested", "Branch/Leaf",
                "spaced", "Name With Space",
                "unique", "%Unique",
                "unique_spaced", "%Wide Name"
        );
        assertFalse(prepared.diagnostics().hasErrors(), prepared.diagnostics().snapshot()::toString);
        for (var entry : expectedPayloads.entrySet()) {
            var propertyName = entry.getKey();
            var initContext = requireContext(
                    contexts,
                    FunctionLoweringContext.Kind.PROPERTY_INIT,
                    "RuntimeBodyInsnOnreadyGetNodeInit",
                    "_field_init_" + propertyName
            );
            var initFunction = initContext.targetFunction();
            var literalInsn = requireOnlyInstruction(initFunction, LiteralNodePathInsn.class, typedInstruction -> (LiteralNodePathInsn<Lir>) typedInstruction);
            var assignInsn = requireOnlyInstruction(initFunction, AssignInsn.class, AssignInsn.class::cast);
            var callInsn = requireOnlyInstruction(initFunction, CallMethodInsn.class, typedInstruction -> (CallMethodInsn<Lir>) typedInstruction);
            var returnInsn = requireOnlyReturnInsn(initFunction);
            var orderedInsns = allInstructions(initFunction);
            var initProperty = classDef.getProperties().stream()
                    .filter(candidate -> candidate.getName().equals(propertyName))
                    .findFirst()
                    .orElseThrow(() -> new AssertionError("Missing property " + propertyName));
            var entryBlock = requireBlock(initFunction, initFunction.getEntryBlockId());
            var entryGoto = assertLirType(GotoInsn.class, entryBlock.getTerminator(), typedInstruction -> (GotoInsn<Lir>) typedInstruction);

            assertAll(
                    // The initFunc contract: a hidden, non-static helper that takes the
                    // owning-class `self` and returns the property type.
                    () -> assertEquals("_field_init_" + propertyName, initProperty.getInitFunc()),
                    () -> assertTrue(initFunction.isHidden()),
                    () -> assertFalse(initFunction.isStatic()),
                    () -> assertEquals("Node", initFunction.getReturnType().getTypeName()),
                    () -> assertEquals(1, initFunction.getParameterCount()),
                    () -> assertEquals("self", initFunction.getParameter(0).name()),
                    () -> assertEquals(
                            "RuntimeBodyInsnOnreadyGetNodeInit",
                            initFunction.getParameter(0).type().getTypeName()
                    ),
                    // Real CFG materialization: the entry sequence block forwards to the
                    // RETURN stop block.
                    () -> assertEquals("seq_0", initFunction.getEntryBlockId()),
                    () -> assertEquals(2, initFunction.getBasicBlockCount()),
                    () -> assertLirType(
                            ReturnInsn.class,
                            requireBlock(initFunction, LirEdge.labelOf(entryGoto.target())).getTerminator(), typedInstruction -> (ReturnInsn<Lir>) typedInstruction
                    ),
                    // The fixed get_node triple: decoded payload, `self` upcast into a
                    // Node-typed receiver (the script override above cannot shadow it),
                    // single-argument call, then direct typed boundary to the return.
                    () -> assertEquals(entry.getValue(), literalInsn.value()),
                    () -> assertEquals("self", LirSlot.useId(assignInsn.source())),
                    () -> assertEquals(
                            new GdObjectType("Node"),
                            requireVariableType(initFunction, LirInstructionOps.resultId(assignInsn))
                    ),
                    () -> assertEquals("get_node", callInsn.methodName()),
                    () -> assertEquals(LirInstructionOps.resultId(assignInsn), LirSlot.useId(callInsn.object())),
                    () -> assertEquals(LirInstructionOps.resultId(literalInsn), onlyVariableOperandId(callInsn.args())),
                    () -> assertEquals(
                            new GdObjectType("Node"),
                            requireVariableType(initFunction, LirInstructionOps.resultId(callInsn))
                    ),
                    () -> assertEquals(LirInstructionOps.resultId(callInsn), LirSlot.useId(returnInsn.returnValue())),
                    () -> assertTrue(orderedInsns.indexOf(literalInsn) < orderedInsns.indexOf(callInsn)),
                    () -> assertTrue(orderedInsns.indexOf(assignInsn) < orderedInsns.indexOf(callInsn)),
                    // A leaf lookup has no explicit receiver suffix, so no liveness guard.
                    () -> assertEquals(0, countInstructions(orderedInsns, AssertObjectLiveInsn.class))
            );
        }

        // The untyped helper keeps a Variant return type: the `Node` get_node result is
        // packed once at the existing Variant boundary and the pack result is returned.
        var untypedContext = requirePropertyInitContext(
                contexts,
                "RuntimeBodyInsnOnreadyGetNodeInit",
                "_field_init_untyped_child"
        );
        var untypedFunction = untypedContext.targetFunction();
        var untypedCall = requireCallNamed(untypedFunction, "get_node");
        var untypedPack = requirePackOf(untypedFunction, requireResultId(untypedCall));
        var untypedInsns = allInstructions(untypedFunction);
        assertAll(
                () -> assertTrue(untypedFunction.isHidden()),
                () -> assertFalse(untypedFunction.isStatic()),
                () -> assertInstanceOf(GdVariantType.class, untypedFunction.getReturnType()),
                () -> assertEquals(
                        "Child",
                        requireOnlyInstruction(untypedFunction, LiteralNodePathInsn.class, typedInstruction -> (LiteralNodePathInsn<Lir>) typedInstruction).value()
                ),
                () -> assertTrue(untypedInsns.indexOf(untypedCall) < untypedInsns.indexOf(untypedPack)),
                () -> assertEquals(LirInstructionOps.resultId(untypedPack), LirSlot.useId(requireOnlyReturnInsn(untypedFunction).returnValue()))
        );
    }

    @Test
    void runLowersOnreadyGetNodeSuffixRoutesAfterEngineGetNode() throws Exception {
        var prepared = prepareContext(
                "body_insn_onready_get_node_suffix.gd",
                """
                        class_name BodyInsnOnreadyGetNodeSuffix
                        extends Node
                        
                        @onready var child_name: StringName = $Child.name
                        @onready var unique_name: StringName = %Unique.get_name()
                        @onready var name_callable: Callable = $Child.get_name
                        @onready var renamed_signal: Signal = $Child.renamed
                        @onready var parent_name: StringName = $Child.get_parent().get_name()
                        @onready var self_name: StringName = $".".get_name()
                        """,
                Map.of("BodyInsnOnreadyGetNodeSuffix", "RuntimeBodyInsnOnreadyGetNodeSuffix"),
                true
        );
        var contexts = prepared.context().requireFunctionLoweringContexts();
        var childNameContext = requirePropertyInitContext(contexts, "RuntimeBodyInsnOnreadyGetNodeSuffix", "_field_init_child_name");
        var uniqueNameContext = requirePropertyInitContext(contexts, "RuntimeBodyInsnOnreadyGetNodeSuffix", "_field_init_unique_name");
        var callableContext = requirePropertyInitContext(contexts, "RuntimeBodyInsnOnreadyGetNodeSuffix", "_field_init_name_callable");
        var signalContext = requirePropertyInitContext(contexts, "RuntimeBodyInsnOnreadyGetNodeSuffix", "_field_init_renamed_signal");
        var parentNameContext = requirePropertyInitContext(contexts, "RuntimeBodyInsnOnreadyGetNodeSuffix", "_field_init_parent_name");
        var selfNameContext = requirePropertyInitContext(contexts, "RuntimeBodyInsnOnreadyGetNodeSuffix", "_field_init_self_name");

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        assertFalse(prepared.diagnostics().hasErrors(), prepared.diagnostics().snapshot()::toString);

        // Property read route: get_node -> assert_object_live -> load_property.
        var childNameFunction = childNameContext.targetFunction();
        var childNameInsns = allInstructions(childNameFunction);
        var childNameGetNode = requireCallNamed(childNameFunction, "get_node");
        var childNameLive = requireOnlyInstruction(childNameFunction, AssertObjectLiveInsn.class, typedInstruction -> (AssertObjectLiveInsn<Lir>) typedInstruction);
        var childNameLoad = requireOnlyInstruction(childNameFunction, LoadPropertyInsn.class, typedInstruction -> (LoadPropertyInsn<Lir>) typedInstruction);
        assertAll(
                () -> assertEquals("Child", requireOnlyInstruction(childNameFunction, LiteralNodePathInsn.class, typedInstruction -> (LiteralNodePathInsn<Lir>) typedInstruction).value()),
                () -> assertEquals(LirInstructionOps.resultId(childNameGetNode), LirSlot.useId(childNameLive.object())),
                () -> assertEquals(LirInstructionOps.resultId(childNameGetNode), LirSlot.useId(childNameLoad.object())),
                () -> assertEquals("name", childNameLoad.propertyName()),
                () -> assertEquals(LirInstructionOps.resultId(childNameLoad), LirSlot.useId(requireOnlyReturnInsn(childNameFunction).returnValue())),
                () -> assertTrue(childNameInsns.indexOf(childNameGetNode) < childNameInsns.indexOf(childNameLive)),
                () -> assertTrue(childNameInsns.indexOf(childNameLive) < childNameInsns.indexOf(childNameLoad))
        );

        // Instance call route: get_node -> assert_object_live -> call_method.
        var uniqueNameFunction = uniqueNameContext.targetFunction();
        var uniqueNameInsns = allInstructions(uniqueNameFunction);
        var uniqueNameGetNode = requireCallNamed(uniqueNameFunction, "get_node");
        var uniqueNameLive = requireOnlyInstruction(uniqueNameFunction, AssertObjectLiveInsn.class, typedInstruction -> (AssertObjectLiveInsn<Lir>) typedInstruction);
        var uniqueNameCall = requireCallNamed(uniqueNameFunction, "get_name");
        assertAll(
                () -> assertEquals("%Unique", requireOnlyInstruction(uniqueNameFunction, LiteralNodePathInsn.class, typedInstruction -> (LiteralNodePathInsn<Lir>) typedInstruction).value()),
                () -> assertEquals(LirInstructionOps.resultId(uniqueNameGetNode), LirSlot.useId(uniqueNameLive.object())),
                () -> assertEquals(LirInstructionOps.resultId(uniqueNameGetNode), LirSlot.useId(uniqueNameCall.object())),
                () -> assertTrue(uniqueNameCall.args().isEmpty()),
                () -> assertEquals(LirInstructionOps.resultId(uniqueNameCall), LirSlot.useId(requireOnlyReturnInsn(uniqueNameFunction).returnValue())),
                () -> assertTrue(uniqueNameInsns.indexOf(uniqueNameGetNode) < uniqueNameInsns.indexOf(uniqueNameLive)),
                () -> assertTrue(uniqueNameInsns.indexOf(uniqueNameLive) < uniqueNameInsns.indexOf(uniqueNameCall))
        );

        // Method-reference route: get_node -> assert_object_live -> construct_callable.
        var callableFunction = callableContext.targetFunction();
        var callableInsns = allInstructions(callableFunction);
        var callableGetNode = requireCallNamed(callableFunction, "get_node");
        var callableLive = requireOnlyInstruction(callableFunction, AssertObjectLiveInsn.class, typedInstruction -> (AssertObjectLiveInsn<Lir>) typedInstruction);
        var callableConstruct = requireOnlyInstruction(callableFunction, ConstructCallableInsn.class, typedInstruction -> (ConstructCallableInsn<Lir>) typedInstruction);
        assertAll(
                () -> assertEquals(LirInstructionOps.resultId(callableGetNode), LirSlot.useId(callableLive.object())),
                () -> assertEquals(LirInstructionOps.resultId(callableGetNode), LirSlot.useId(callableConstruct.receiver())),
                () -> assertEquals("get_name", callableConstruct.methodName()),
                () -> assertEquals(LirInstructionOps.resultId(callableConstruct), LirSlot.useId(requireOnlyReturnInsn(callableFunction).returnValue())),
                () -> assertTrue(callableInsns.indexOf(callableGetNode) < callableInsns.indexOf(callableLive)),
                () -> assertTrue(callableInsns.indexOf(callableLive) < callableInsns.indexOf(callableConstruct))
        );

        // Signal route: get_node -> assert_object_live -> construct_signal.
        var signalFunction = signalContext.targetFunction();
        var signalInsns = allInstructions(signalFunction);
        var signalGetNode = requireCallNamed(signalFunction, "get_node");
        var signalLive = requireOnlyInstruction(signalFunction, AssertObjectLiveInsn.class, typedInstruction -> (AssertObjectLiveInsn<Lir>) typedInstruction);
        var signalConstruct = requireOnlyInstruction(signalFunction, ConstructSignalInsn.class, typedInstruction -> (ConstructSignalInsn<Lir>) typedInstruction);
        assertAll(
                () -> assertEquals(LirInstructionOps.resultId(signalGetNode), LirSlot.useId(signalLive.object())),
                () -> assertEquals(LirInstructionOps.resultId(signalGetNode), LirSlot.useId(signalConstruct.receiver())),
                () -> assertEquals("renamed", signalConstruct.signalName()),
                () -> assertEquals(LirInstructionOps.resultId(signalConstruct), LirSlot.useId(requireOnlyReturnInsn(signalFunction).returnValue())),
                () -> assertTrue(signalInsns.indexOf(signalGetNode) < signalInsns.indexOf(signalLive)),
                () -> assertTrue(signalInsns.indexOf(signalLive) < signalInsns.indexOf(signalConstruct))
        );

        // Nested chain: each hop re-enters the same receiver pipeline (live guard then
        // call), so `get_parent()` may return self at runtime without any special-casing.
        var parentNameFunction = parentNameContext.targetFunction();
        var parentNameInsns = allInstructions(parentNameFunction);
        var parentNameCalls = parentNameInsns.stream()
                .filter(CallMethodInsn.class::isInstance)
                .map(typedInstruction -> (CallMethodInsn<Lir>) typedInstruction)
                .toList();
        var parentNameLives = parentNameInsns.stream()
                .filter(AssertObjectLiveInsn.class::isInstance)
                .map(typedInstruction -> (AssertObjectLiveInsn<Lir>) typedInstruction)
                .toList();
        assertAll(
                () -> assertEquals(
                        List.of("get_node", "get_parent", "get_name"),
                        parentNameCalls.stream().map(CallMethodInsn::methodName).toList()
                ),
                () -> assertEquals(2, parentNameLives.size()),
                () -> assertEquals(LirInstructionOps.resultId(parentNameCalls.getFirst()), LirSlot.useId(parentNameCalls.get(1).object())),
                () -> assertEquals(LirInstructionOps.resultId(parentNameCalls.get(1)), LirSlot.useId(parentNameCalls.get(2).object())),
                () -> assertEquals(LirInstructionOps.resultId(parentNameCalls.getFirst()), LirSlot.useId(parentNameLives.getFirst().object())),
                () -> assertEquals(LirInstructionOps.resultId(parentNameCalls.get(1)), LirSlot.useId(parentNameLives.get(1).object())),
                () -> assertEquals(LirInstructionOps.resultId(parentNameCalls.get(2)), LirSlot.useId(requireOnlyReturnInsn(parentNameFunction).returnValue()))
        );

        // `$"."` aliases self at runtime, yet it is an explicit expression receiver, so it
        // takes the identical literal -> assign -> call -> guard -> suffix pipeline with no
        // provenance or identity-guard instructions.
        var selfNameFunction = selfNameContext.targetFunction();
        var selfNameInsns = allInstructions(selfNameFunction);
        var selfNameGetNode = requireCallNamed(selfNameFunction, "get_node");
        var selfNameLive = requireOnlyInstruction(selfNameFunction, AssertObjectLiveInsn.class, typedInstruction -> (AssertObjectLiveInsn<Lir>) typedInstruction);
        var selfNameCall = requireCallNamed(selfNameFunction, "get_name");
        assertAll(
                () -> assertEquals(".", requireOnlyInstruction(selfNameFunction, LiteralNodePathInsn.class, typedInstruction -> (LiteralNodePathInsn<Lir>) typedInstruction).value()),
                () -> assertEquals(LirInstructionOps.resultId(selfNameGetNode), LirSlot.useId(selfNameLive.object())),
                () -> assertEquals(LirInstructionOps.resultId(selfNameGetNode), LirSlot.useId(selfNameCall.object())),
                () -> assertEquals(LirInstructionOps.resultId(selfNameCall), LirSlot.useId(requireOnlyReturnInsn(selfNameFunction).returnValue())),
                () -> assertTrue(selfNameInsns.indexOf(selfNameGetNode) < selfNameInsns.indexOf(selfNameLive)),
                () -> assertTrue(selfNameInsns.indexOf(selfNameLive) < selfNameInsns.indexOf(selfNameCall))
        );
    }

    @Test
    void runLowersOnreadyGetNodeContainerOperandsInSourceOrder() throws Exception {
        var prepared = prepareContext(
                "body_insn_onready_get_node_container.gd",
                """
                        class_name BodyInsnOnreadyGetNodeContainer
                        extends Node
                        
                        @onready var pair: Array = [$Child, %Unique]
                        """,
                Map.of("BodyInsnOnreadyGetNodeContainer", "RuntimeBodyInsnOnreadyGetNodeContainer"),
                true
        );
        var pairContext = requirePropertyInitContext(
                prepared.context().requireFunctionLoweringContexts(),
                "RuntimeBodyInsnOnreadyGetNodeContainer",
                "_field_init_pair"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var pairFunction = pairContext.targetFunction();
        var pairInsns = allInstructions(pairFunction);
        var literals = pairInsns.stream()
                .filter(LiteralNodePathInsn.class::isInstance)
                .map(typedInstruction -> (LiteralNodePathInsn<Lir>) typedInstruction)
                .toList();
        var getNodeCalls = pairInsns.stream()
                .filter(CallMethodInsn.class::isInstance)
                .map(typedInstruction -> (CallMethodInsn<Lir>) typedInstruction)
                .filter(insn -> insn.methodName().equals("get_node"))
                .toList();
        var constructInsn = requireOnlyInstruction(pairFunction, ConstructContainerLiteralInsn.class, typedInstruction -> (ConstructContainerLiteralInsn<Lir>) typedInstruction);
        // Untyped `Array` elements cross the Variant boundary: each get_node result is
        // packed once and the packs feed the constructor in source order.
        var firstPack = requirePackOf(pairFunction, requireResultId(getNodeCalls.getFirst()));
        var secondPack = requirePackOf(pairFunction, requireResultId(getNodeCalls.get(1)));

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors(), prepared.diagnostics().snapshot()::toString),
                // Each operand lowers its own lookup once, strictly in source order.
                () -> assertEquals(List.of("Child", "%Unique"), literals.stream().map(LiteralNodePathInsn::value).toList()),
                () -> assertEquals(2, getNodeCalls.size()),
                () -> assertEquals(
                        LirInstructionOps.resultId(literals.getFirst()),
                        onlyVariableOperandId(getNodeCalls.getFirst().args())
                ),
                () -> assertEquals(
                        LirInstructionOps.resultId(literals.get(1)),
                        onlyVariableOperandId(getNodeCalls.get(1).args())
                ),
                () -> assertTrue(pairInsns.indexOf(getNodeCalls.getFirst()) < pairInsns.indexOf(literals.get(1))),
                () -> assertTrue(pairInsns.indexOf(literals.get(1)) < pairInsns.indexOf(getNodeCalls.get(1))),
                () -> assertTrue(pairInsns.indexOf(firstPack) < pairInsns.indexOf(constructInsn)),
                () -> assertTrue(pairInsns.indexOf(secondPack) < pairInsns.indexOf(constructInsn)),
                () -> assertEquals(
                        List.of(
                                new LirSlot(requireResultId(firstPack)),
                                new LirSlot(requireResultId(secondPack))
                        ),
                        constructInsn.elements()
                ),
                () -> assertEquals(LirInstructionOps.resultId(constructInsn), LirSlot.useId(requireOnlyReturnInsn(pairFunction).returnValue()))
        );
    }

    @Test
    void runLowersOnreadyConditionalGetNodeArmsInsideBranchBlocks() throws Exception {
        var prepared = prepareContext(
                "body_insn_onready_get_node_conditional.gd",
                """
                        class_name BodyInsnOnreadyGetNodeConditional
                        extends Node
                        
                        @onready var selected: Node = $Child if true else %Unique
                        @onready var selected_name: StringName = $Child.name if true else %Unique.get_name()
                        """,
                Map.of("BodyInsnOnreadyGetNodeConditional", "RuntimeBodyInsnOnreadyGetNodeConditional"),
                true
        );
        var contexts = prepared.context().requireFunctionLoweringContexts();
        var selectedContext = requirePropertyInitContext(contexts, "RuntimeBodyInsnOnreadyGetNodeConditional", "_field_init_selected");
        var selectedNameContext = requirePropertyInitContext(contexts, "RuntimeBodyInsnOnreadyGetNodeConditional", "_field_init_selected_name");
        var selectedMergeValueId = requireSingleMergeValueId(selectedContext.requireFrontendCfgGraph());
        var selectedNameMergeValueId = requireSingleMergeValueId(selectedNameContext.requireFrontendCfgGraph());

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        assertFalse(prepared.diagnostics().hasErrors(), prepared.diagnostics().snapshot()::toString);

        // Both lookups stay inside their arm blocks: the unselected arm is never evaluated,
        // so nothing may be hoisted into the branch block.
        var selectedFunction = selectedContext.targetFunction();
        var selectedBranch = requireSingleGoIfBlock(selectedFunction);
        var selectedGoIf = (GoIfInsn<Lir>) selectedBranch.getTerminator();
        var selectedTrueBlock = requireBlock(selectedFunction, LirEdge.labelOf(selectedGoIf.yes()));
        var selectedFalseBlock = requireBlock(selectedFunction, LirEdge.labelOf(selectedGoIf.no()));
        var selectedMergeSlot = "cfg_merge_" + selectedMergeValueId;
        var selectedTrueGetNode = requireGetNodeCall(selectedTrueBlock);
        var selectedFalseGetNode = requireGetNodeCall(selectedFalseBlock);
        var selectedTrueWrites = mergeSlotWrites(selectedTrueBlock, selectedMergeSlot);
        var selectedFalseWrites = mergeSlotWrites(selectedFalseBlock, selectedMergeSlot);
        assertAll(
                () -> assertTrue(selectedBranch.getInstructions().stream()
                        .noneMatch(LiteralNodePathInsn.class::isInstance)),
                () -> assertTrue(selectedBranch.getInstructions().stream()
                        .noneMatch(insn -> insn instanceof CallMethodInsn<Lir> call && call.methodName().equals("get_node"))),
                () -> assertTrue(selectedBranch.getInstructions().stream()
                        .noneMatch(AssertObjectLiveInsn.class::isInstance)),
                () -> assertEquals(List.of("Child"), literalNodePathValues(selectedTrueBlock)),
                () -> assertEquals(List.of("%Unique"), literalNodePathValues(selectedFalseBlock)),
                // Each arm writes its own get_node result into the shared merge slot once,
                // then both arms fall through to the same merge block on the return path.
                () -> assertEquals(1, selectedTrueWrites.size()),
                () -> assertEquals(1, selectedFalseWrites.size()),
                () -> assertEquals(LirInstructionOps.resultId(selectedTrueGetNode), LirSlot.useId(selectedTrueWrites.getFirst().source())),
                () -> assertEquals(LirInstructionOps.resultId(selectedFalseGetNode), LirSlot.useId(selectedFalseWrites.getFirst().source())),
                () -> assertEquals(gotoTarget(selectedTrueBlock), gotoTarget(selectedFalseBlock)),
                () -> assertEquals(selectedMergeSlot, LirSlot.useId(requireOnlyReturnInsn(selectedFunction).returnValue()))
        );

        // Suffix instructions obey the same laziness: each arm keeps its own get_node,
        // liveness guard and suffix instructions inside its block.
        var selectedNameFunction = selectedNameContext.targetFunction();
        var selectedNameBranch = requireSingleGoIfBlock(selectedNameFunction);
        var selectedNameGoIf = (GoIfInsn<Lir>) selectedNameBranch.getTerminator();
        var selectedNameTrueBlock = requireBlock(selectedNameFunction, LirEdge.labelOf(selectedNameGoIf.yes()));
        var selectedNameFalseBlock = requireBlock(selectedNameFunction, LirEdge.labelOf(selectedNameGoIf.no()));
        var selectedNameMergeSlot = "cfg_merge_" + selectedNameMergeValueId;
        var selectedNameTrueGetNode = requireGetNodeCall(selectedNameTrueBlock);
        var selectedNameFalseGetNode = requireGetNodeCall(selectedNameFalseBlock);
        var selectedNameTrueLive = requireOnlyBlockInstruction(selectedNameTrueBlock, AssertObjectLiveInsn.class, typedInstruction -> (AssertObjectLiveInsn<Lir>) typedInstruction);
        var selectedNameFalseLive = requireOnlyBlockInstruction(selectedNameFalseBlock, AssertObjectLiveInsn.class, typedInstruction -> (AssertObjectLiveInsn<Lir>) typedInstruction);
        var selectedNameTrueLoad = requireOnlyBlockInstruction(selectedNameTrueBlock, LoadPropertyInsn.class, typedInstruction -> (LoadPropertyInsn<Lir>) typedInstruction);
        var selectedNameFalseCall = requireCallNamed(selectedNameFalseBlock, "get_name");
        var selectedNameTrueWrites = mergeSlotWrites(selectedNameTrueBlock, selectedNameMergeSlot);
        var selectedNameFalseWrites = mergeSlotWrites(selectedNameFalseBlock, selectedNameMergeSlot);
        assertAll(
                () -> assertTrue(selectedNameBranch.getInstructions().stream()
                        .noneMatch(insn -> insn instanceof CallMethodInsn<Lir> call
                                && (call.methodName().equals("get_node") || call.methodName().equals("get_name")))),
                () -> assertTrue(selectedNameBranch.getInstructions().stream()
                        .noneMatch(LoadPropertyInsn.class::isInstance)),
                () -> assertTrue(selectedNameBranch.getInstructions().stream()
                        .noneMatch(AssertObjectLiveInsn.class::isInstance)),
                () -> assertEquals(List.of("Child"), literalNodePathValues(selectedNameTrueBlock)),
                () -> assertEquals(List.of("%Unique"), literalNodePathValues(selectedNameFalseBlock)),
                // Each arm wires its own lookup -> guard -> suffix chain on the arm's
                // get_node result, then merges that suffix result.
                () -> assertEquals(LirInstructionOps.resultId(selectedNameTrueGetNode), LirSlot.useId(selectedNameTrueLive.object())),
                () -> assertEquals(LirInstructionOps.resultId(selectedNameTrueGetNode), LirSlot.useId(selectedNameTrueLoad.object())),
                () -> assertEquals(LirInstructionOps.resultId(selectedNameFalseGetNode), LirSlot.useId(selectedNameFalseLive.object())),
                () -> assertEquals(LirInstructionOps.resultId(selectedNameFalseGetNode), LirSlot.useId(selectedNameFalseCall.object())),
                () -> assertEquals(1, selectedNameTrueWrites.size()),
                () -> assertEquals(1, selectedNameFalseWrites.size()),
                () -> assertEquals(LirInstructionOps.resultId(selectedNameTrueLoad), LirSlot.useId(selectedNameTrueWrites.getFirst().source())),
                () -> assertEquals(LirInstructionOps.resultId(selectedNameFalseCall), LirSlot.useId(selectedNameFalseWrites.getFirst().source())),
                () -> assertEquals(gotoTarget(selectedNameTrueBlock), gotoTarget(selectedNameFalseBlock)),
                () -> assertEquals(selectedNameMergeSlot, LirSlot.useId(requireOnlyReturnInsn(selectedNameFunction).returnValue()))
        );
    }

    private static @NotNull FunctionLoweringContext requirePropertyInitContext(
            @NotNull List<FunctionLoweringContext> contexts,
            @NotNull String owningClassName,
            @NotNull String functionName
    ) {
        return requireContext(contexts, FunctionLoweringContext.Kind.PROPERTY_INIT, owningClassName, functionName);
    }

    private static @NotNull CallMethodInsn<Lir> requireCallNamed(
            @NotNull LirFunctionDef function,
            @NotNull String methodName
    ) {
        var matches = allInstructions(function).stream()
                .filter(CallMethodInsn.class::isInstance)
                .map(typedInstruction -> (CallMethodInsn<Lir>) typedInstruction)
                .filter(insn -> insn.methodName().equals(methodName))
                .toList();
        assertEquals(1, matches.size(), () -> "Expected exactly one call_method named " + methodName);
        return matches.getFirst();
    }

    private static @NotNull LirBasicBlock requireSingleGoIfBlock(@NotNull LirFunctionDef function) {
        var matches = new ArrayList<LirBasicBlock>();
        for (var block : function) {
            if (block.getTerminator() instanceof GoIfInsn<Lir>) {
                matches.add(block);
            }
        }
        assertEquals(1, matches.size(), "Expected exactly one GoIf-terminated basic block");
        return matches.getFirst();
    }

    private static @NotNull CallMethodInsn<Lir> requireCallNamed(
            @NotNull LirBasicBlock block,
            @NotNull String methodName
    ) {
        var matches = block.getInstructions().stream()
                .filter(insn -> insn instanceof CallMethodInsn<Lir> call && call.methodName().equals(methodName))
                .map(insn -> (CallMethodInsn<Lir>) insn)
                .toList();
        assertEquals(1, matches.size(), () -> "Expected exactly one call_method named " + methodName);
        return matches.getFirst();
    }

    private static @NotNull CallMethodInsn<Lir> requireGetNodeCall(@NotNull LirBasicBlock block) {
        return requireCallNamed(block, "get_node");
    }

    private static <T extends LirInstruction<Lir>> @NotNull T requireOnlyBlockInstruction(
            @NotNull LirBasicBlock block,
            @NotNull Class<?> instructionType, Function<LirInstruction<Lir>, T> narrow
    ) {
        var matches = block.getInstructions().stream()
                .filter(instructionType::isInstance)
                .map(narrow)
                .toList();
        assertEquals(1, matches.size(), () -> "Expected exactly one " + instructionType.getSimpleName());
        return matches.getFirst();
    }

    private static @NotNull List<AssignInsn> mergeSlotWrites(
            @NotNull LirBasicBlock block,
            @NotNull String mergeSlotId
    ) {
        return block.getInstructions().stream()
                .filter(insn -> insn instanceof AssignInsn assign && LirInstructionOps.resultId(assign).equals(mergeSlotId))
                .map(insn -> (AssignInsn) insn)
                .toList();
    }

    private static @NotNull String gotoTarget(@NotNull LirBasicBlock block) {
        var jump = assertLirType(GotoInsn.class, block.getTerminator(), typedInstruction -> (GotoInsn<Lir>) typedInstruction);
        return Objects.requireNonNull(LirEdge.labelOf(jump.target()), () -> "Missing goto target in " + block.id());
    }

    private static @NotNull List<String> literalNodePathValues(@NotNull LirBasicBlock block) {
        return block.getInstructions().stream()
                .filter(LiteralNodePathInsn.class::isInstance)
                .map(typedInstruction -> (LiteralNodePathInsn<Lir>) typedInstruction)
                .map(LiteralNodePathInsn::value)
                .toList();
    }

    @Test
    void runPinsGetNodeReceiverToEngineNodeAboveScriptOverride() throws Exception {
        // A GDCC subclass may declare a same-signature `get_node(NodePath)`. The `$` shorthand
        // must still resolve to the ENGINE `Node.get_node` (Godot compiler parity), while the
        // explicit `self.get_node(...)` call keeps ordinary resolution and lets the override win.
        // Both behaviors are locked by the receiver slot's static type.
        var prepared = prepareContext(
                "body_insn_get_node_override.gd",
                """
                        class_name BodyInsnGetNodeOverride
                        extends Node
                        
                        func get_node(path: NodePath) -> Node:
                            return self
                        
                        func probe() -> Node:
                            var shorthand = $Child
                            var explicit = self.get_node(^"Other")
                            return shorthand
                        """,
                Map.of("BodyInsnGetNodeOverride", "RuntimeBodyInsnGetNodeOverride"),
                true
        );
        var probeContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnGetNodeOverride",
                "probe"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var probeFunction = probeContext.targetFunction();
        var getNodeCalls = allInstructions(probeFunction).stream()
                .filter(CallMethodInsn.class::isInstance)
                .map(typedInstruction -> (CallMethodInsn<Lir>) typedInstruction)
                .filter(insn -> insn.methodName().equals("get_node"))
                .toList();
        assertEquals(2, getNodeCalls.size());
        var shorthandCall = getNodeCalls.stream()
                .filter(insn -> !LirSlot.useId(insn.object()).equals("self"))
                .findFirst()
                .orElseThrow();
        var explicitCall = getNodeCalls.stream()
                .filter(insn -> LirSlot.useId(insn.object()).equals("self"))
                .findFirst()
                .orElseThrow();
        var upcastAssigns = allInstructions(probeFunction).stream()
                .filter(AssignInsn.class::isInstance)
                .map(AssignInsn.class::cast)
                .filter(insn -> LirSlot.useId(insn.source()).equals("self"))
                .toList();
        assertEquals(1, upcastAssigns.size());
        var upcastAssign = upcastAssigns.getFirst();

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors(), prepared.diagnostics().snapshot()::toString),
                // Shorthand: the receiver is the upcast temp statically typed `Node`, so the
                // backend cannot see the script override from this receiver type.
                () -> assertEquals("self", LirSlot.useId(upcastAssign.source())),
                () -> assertEquals(LirInstructionOps.resultId(upcastAssign), LirSlot.useId(shorthandCall.object())),
                () -> assertEquals(
                        new GdObjectType("Node"),
                        requireVariableType(probeFunction, LirSlot.useId(shorthandCall.object()))
                ),
                // Explicit call: the receiver stays the canonical `self` slot typed with the GDCC
                // class, so the override applies through ordinary resolution.
                () -> assertEquals(
                        new GdObjectType("RuntimeBodyInsnGetNodeOverride"),
                        requireVariableType(probeFunction, LirSlot.useId(explicitCall.object()))
                )
        );
    }

    @Test
    void runFailsFastWhenGetNodeOpaqueItemCarriesOperands() throws Exception {
        var prepared = prepareContext(
                "body_insn_get_node_operand_count.gd",
                """
                        class_name BodyInsnGetNodeOperandCount
                        extends Node
                        
                        func probe() -> Node:
                            return $Camera3D
                        """,
                Map.of("BodyInsnGetNodeOperandCount", "RuntimeBodyInsnGetNodeOperandCount"),
                true
        );
        var originalContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnGetNodeOperandCount",
                "probe"
        );
        var originalGraph = originalContext.requireFrontendCfgGraph();
        var originalGetNodeItem = requireSingleValueProducerItem(originalGraph, OpaqueExprValueItem.class);
        var entryNode = assertInstanceOf(
                FrontendCfgGraph.SequenceNode.class,
                originalGraph.requireNode(originalGraph.entryNodeId())
        );
        var stopNode = assertInstanceOf(
                FrontendCfgGraph.StopNode.class,
                originalGraph.requireNode(entryNode.nextId())
        );
        // Get-node is a leaf: any operand on the opaque item is a protocol violation.
        var mutatedGetNodeItem = new OpaqueExprValueItem(
                originalGetNodeItem.expression(),
                List.of(originalGetNodeItem.resultValueId()),
                originalGetNodeItem.resultValueId()
        );
        var mutatedItems = entryNode.items().stream()
                .map(item -> item == originalGetNodeItem ? mutatedGetNodeItem : item)
                .toList();
        var mutatedGraph = new FrontendCfgGraph(
                originalGraph.entryNodeId(),
                Map.of(
                        entryNode.id(),
                        new FrontendCfgGraph.SequenceNode(entryNode.id(), mutatedItems, entryNode.nextId()),
                        stopNode.id(),
                        stopNode
                )
        );
        var mutatedContext = new FunctionLoweringContext(
                originalContext.kind(),
                originalContext.sourcePath(),
                originalContext.sourceClassRelation(),
                originalContext.owningClass(),
                originalContext.targetFunction(),
                originalContext.sourceOwner(),
                originalContext.loweringRoot(),
                originalContext.analysisData()
        );
        mutatedContext.publishFrontendCfgGraph(mutatedGraph);

        var exception = assertThrows(
                IllegalStateException.class,
                () -> new FrontendBodyLoweringSession(
                        mutatedContext,
                        new ClassRegistry(ExtensionApiLoader.loadDefault())
                ).run()
        );

        assertTrue(exception.getMessage().contains("operand"), exception.getMessage());
    }

    @Test
    void runFailsFastWhenGetNodeHasNoSelfSlot() throws Exception {
        var prepared = prepareContext(
                "body_insn_get_node_no_self.gd",
                """
                        class_name BodyInsnGetNodeNoSelf
                        extends Node
                        
                        func probe() -> Node:
                            return $Camera3D
                        """,
                Map.of("BodyInsnGetNodeNoSelf", "RuntimeBodyInsnGetNodeNoSelf"),
                true
        );
        var originalContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnGetNodeNoSelf",
                "probe"
        );
        var originalFunction = originalContext.targetFunction();
        // Simulate a broken shell that lost the canonical self slot: a static skeleton never
        // declares one, so the get-node processor must fail fast instead of inventing a receiver.
        var staticFunction = new LirFunctionDef(
                originalFunction.getName(),
                true,
                false,
                false,
                false,
                false,
                Map.of(),
                List.of(),
                Map.of(),
                originalFunction.getReturnType(),
                Map.of(),
                new LinkedHashMap<>()
        );
        var mutatedContext = new FunctionLoweringContext(
                originalContext.kind(),
                originalContext.sourcePath(),
                originalContext.sourceClassRelation(),
                originalContext.owningClass(),
                staticFunction,
                originalContext.sourceOwner(),
                originalContext.loweringRoot(),
                originalContext.analysisData()
        );
        mutatedContext.publishFrontendCfgGraph(originalContext.requireFrontendCfgGraph());

        var exception = assertThrows(
                IllegalStateException.class,
                () -> new FrontendBodyLoweringSession(
                        mutatedContext,
                        new ClassRegistry(ExtensionApiLoader.loadDefault())
                ).run()
        );

        assertTrue(exception.getMessage().contains("self"), exception.getMessage());
    }

    @Test
    void runRejectsNodePathLiteralWhereStringIsExpected() throws Exception {
        // The NodePath conversion matrix stays unchanged: no implicit NodePath -> String route.
        var prepared = prepareContext(
                "body_insn_node_path_string_mismatch.gd",
                """
                        class_name BodyInsnNodePathStringMismatch
                        extends RefCounted
                        
                        func ping() -> String:
                            return ^"a/b"
                        """,
                Map.of("BodyInsnNodePathStringMismatch", "RuntimeBodyInsnNodePathStringMismatch"),
                true
        );

        assertTrue(
                prepared.diagnostics().hasErrors(),
                "returning a NodePath literal from a String function must stay a type error"
        );
    }

    @Test
    void runFailsFastWhenPublishedNodePathLiteralLexemeIsMalformed() throws Exception {
        var prepared = prepareContext(
                "body_insn_bad_node_path_lexeme.gd",
                """
                        class_name BodyInsnBadNodePathLexeme
                        extends RefCounted
                        
                        func ping() -> NodePath:
                            return ^"ok"
                        """,
                Map.of("BodyInsnBadNodePathLexeme", "RuntimeBodyInsnBadNodePathLexeme"),
                true
        );
        var originalContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnBadNodePathLexeme",
                "ping"
        );
        var originalGraph = originalContext.requireFrontendCfgGraph();
        var originalLiteralItem = requireSingleValueProducerItem(originalGraph, OpaqueExprValueItem.class);
        var entryNode = assertInstanceOf(
                FrontendCfgGraph.SequenceNode.class,
                originalGraph.requireNode(originalGraph.entryNodeId())
        );
        var stopNode = assertInstanceOf(
                FrontendCfgGraph.StopNode.class,
                originalGraph.requireNode(entryNode.nextId())
        );
        var mutatedLiteralItem = new OpaqueExprValueItem(
                new LiteralExpression("node_path", "^\"unterminated", SYNTHETIC_RANGE),
                originalLiteralItem.operandValueIds(),
                originalLiteralItem.resultValueId()
        );
        var mutatedItems = entryNode.items().stream()
                .map(item -> item == originalLiteralItem ? mutatedLiteralItem : item)
                .toList();
        var mutatedGraph = new FrontendCfgGraph(
                originalGraph.entryNodeId(),
                Map.of(
                        entryNode.id(),
                        new FrontendCfgGraph.SequenceNode(entryNode.id(), mutatedItems, entryNode.nextId()),
                        stopNode.id(),
                        stopNode
                )
        );
        var publishedType = originalContext.analysisData().expressionTypes().get(originalLiteralItem.expression());
        assertNotNull(publishedType);
        originalContext.analysisData().expressionTypes().put(mutatedLiteralItem.expression(), publishedType);
        var mutatedContext = new FunctionLoweringContext(
                originalContext.kind(),
                originalContext.sourcePath(),
                originalContext.sourceClassRelation(),
                originalContext.owningClass(),
                originalContext.targetFunction(),
                originalContext.sourceOwner(),
                originalContext.loweringRoot(),
                originalContext.analysisData()
        );
        mutatedContext.publishFrontendCfgGraph(mutatedGraph);

        var exception = assertThrows(
                IllegalArgumentException.class,
                () -> new FrontendBodyLoweringSession(
                        mutatedContext,
                        new ClassRegistry(ExtensionApiLoader.loadDefault())
                ).run()
        );

        assertEquals("Invalid GDScript node path lexeme: ^\"unterminated", exception.getMessage());
    }

    @Test
    void runFailsFastWhenLiteralKindIsUnknownToBodyLowering() throws Exception {
        // The default branch stays a hard error so newly introduced parser literal kinds cannot
        // silently lower to nothing.
        var prepared = prepareContext(
                "body_insn_unknown_literal_kind.gd",
                """
                        class_name BodyInsnUnknownLiteralKind
                        extends RefCounted
                        
                        func ping() -> NodePath:
                            return ^"ok"
                        """,
                Map.of("BodyInsnUnknownLiteralKind", "RuntimeBodyInsnUnknownLiteralKind"),
                true
        );
        var originalContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnUnknownLiteralKind",
                "ping"
        );
        var originalGraph = originalContext.requireFrontendCfgGraph();
        var originalLiteralItem = requireSingleValueProducerItem(originalGraph, OpaqueExprValueItem.class);
        var entryNode = assertInstanceOf(
                FrontendCfgGraph.SequenceNode.class,
                originalGraph.requireNode(originalGraph.entryNodeId())
        );
        var stopNode = assertInstanceOf(
                FrontendCfgGraph.StopNode.class,
                originalGraph.requireNode(entryNode.nextId())
        );
        var mutatedLiteralItem = new OpaqueExprValueItem(
                new LiteralExpression("bogus_kind", "^\"ok\"", SYNTHETIC_RANGE),
                originalLiteralItem.operandValueIds(),
                originalLiteralItem.resultValueId()
        );
        var mutatedItems = entryNode.items().stream()
                .map(item -> item == originalLiteralItem ? mutatedLiteralItem : item)
                .toList();
        var mutatedGraph = new FrontendCfgGraph(
                originalGraph.entryNodeId(),
                Map.of(
                        entryNode.id(),
                        new FrontendCfgGraph.SequenceNode(entryNode.id(), mutatedItems, entryNode.nextId()),
                        stopNode.id(),
                        stopNode
                )
        );
        var publishedType = originalContext.analysisData().expressionTypes().get(originalLiteralItem.expression());
        assertNotNull(publishedType);
        originalContext.analysisData().expressionTypes().put(mutatedLiteralItem.expression(), publishedType);
        var mutatedContext = new FunctionLoweringContext(
                originalContext.kind(),
                originalContext.sourcePath(),
                originalContext.sourceClassRelation(),
                originalContext.owningClass(),
                originalContext.targetFunction(),
                originalContext.sourceOwner(),
                originalContext.loweringRoot(),
                originalContext.analysisData()
        );
        mutatedContext.publishFrontendCfgGraph(mutatedGraph);

        var exception = assertThrows(
                IllegalStateException.class,
                () -> new FrontendBodyLoweringSession(
                        mutatedContext,
                        new ClassRegistry(ExtensionApiLoader.loadDefault())
                ).run()
        );

        assertTrue(
                exception.getMessage().contains("literal kind is not supported by frontend body lowering: bogus_kind"),
                exception.getMessage()
        );
    }

    @Test
    void runFailsFastWhenPublishedStringLiteralLexemeIsMalformed() throws Exception {
        var prepared = prepareContext(
                "body_insn_bad_string_lexeme.gd",
                """
                        class_name BodyInsnBadStringLexeme
                        extends RefCounted
                        
                        func ping() -> String:
                            return "ok"
                        """,
                Map.of("BodyInsnBadStringLexeme", "RuntimeBodyInsnBadStringLexeme"),
                true
        );
        var originalContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnBadStringLexeme",
                "ping"
        );
        var originalGraph = originalContext.requireFrontendCfgGraph();
        var originalLiteralItem = requireSingleValueProducerItem(originalGraph, OpaqueExprValueItem.class);
        var entryNode = assertInstanceOf(
                FrontendCfgGraph.SequenceNode.class,
                originalGraph.requireNode(originalGraph.entryNodeId())
        );
        var stopNode = assertInstanceOf(
                FrontendCfgGraph.StopNode.class,
                originalGraph.requireNode(entryNode.nextId())
        );
        var mutatedLiteralItem = new OpaqueExprValueItem(
                new LiteralExpression("string", "\"unterminated", SYNTHETIC_RANGE),
                originalLiteralItem.operandValueIds(),
                originalLiteralItem.resultValueId()
        );
        var mutatedItems = entryNode.items().stream()
                .map(item -> item == originalLiteralItem ? mutatedLiteralItem : item)
                .toList();
        var mutatedGraph = new FrontendCfgGraph(
                originalGraph.entryNodeId(),
                Map.of(
                        entryNode.id(),
                        new FrontendCfgGraph.SequenceNode(entryNode.id(), mutatedItems, entryNode.nextId()),
                        stopNode.id(),
                        stopNode
                )
        );
        var publishedType = originalContext.analysisData().expressionTypes().get(originalLiteralItem.expression());
        assertNotNull(publishedType);
        originalContext.analysisData().expressionTypes().put(mutatedLiteralItem.expression(), publishedType);
        var mutatedContext = new FunctionLoweringContext(
                originalContext.kind(),
                originalContext.sourcePath(),
                originalContext.sourceClassRelation(),
                originalContext.owningClass(),
                originalContext.targetFunction(),
                originalContext.sourceOwner(),
                originalContext.loweringRoot(),
                originalContext.analysisData()
        );
        mutatedContext.publishFrontendCfgGraph(mutatedGraph);

        var exception = assertThrows(
                IllegalArgumentException.class,
                () -> new FrontendBodyLoweringSession(
                        mutatedContext,
                        new ClassRegistry(ExtensionApiLoader.loadDefault())
                ).run()
        );

        assertEquals("Invalid GDScript string lexeme: \"unterminated", exception.getMessage());
    }

    @Test
    void runLowersCallPropertyInitializerIntoExecutableInitFunction() throws Exception {
        var prepared = prepareContext(
                "body_insn_property_call.gd",
                """
                        class_name BodyInsnPropertyCall
                        extends RefCounted
                        
                        var ready_value: float = abs(1.0)
                        
                        func ping() -> float:
                            return ready_value
                        """,
                Map.of("BodyInsnPropertyCall", "RuntimeBodyInsnPropertyCall"),
                true
        );
        var initContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.PROPERTY_INIT,
                "RuntimeBodyInsnPropertyCall",
                "_field_init_ready_value"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var initFunction = initContext.targetFunction();
        var globalInsn = requireOnlyInstruction(initFunction, CallGlobalInsn.class, typedInstruction -> (CallGlobalInsn<Lir>) typedInstruction);
        var packInsn = requireOnlyInstruction(initFunction, PackVariantInsn.class, typedInstruction -> (PackVariantInsn<Lir>) typedInstruction);
        var unpackInsn = requireOnlyInstruction(initFunction, UnpackVariantInsn.class, typedInstruction -> (UnpackVariantInsn<Lir>) typedInstruction);
        var returnInsn = requireOnlyReturnInsn(initFunction);
        var instructions = allInstructions(initFunction);
        var selfParameter = initFunction.getParameter(0);
        var selfParameterName = selfParameter == null ? null : selfParameter.name();

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertEquals("seq_0", initFunction.getEntryBlockId()),
                () -> assertEquals(2, initFunction.getBasicBlockCount()),
                () -> assertEquals(1, initFunction.getParameters().size()),
                () -> assertInstanceOf(LirParameterDef.class, selfParameter),
                () -> assertEquals("self", selfParameterName),
                () -> assertEquals("abs", globalInsn.functionName()),
                () -> assertEquals(0, countInstructions(instructions, CallMethodInsn.class)),
                () -> assertEquals(0, countInstructions(instructions, ConstructBuiltinInsn.class)),
                () -> assertEquals(LirInstructionOps.resultId(packInsn), onlyVariableOperandId(globalInsn.args())),
                () -> assertEquals(LirInstructionOps.resultId(globalInsn), LirSlot.useId(unpackInsn.variant())),
                () -> assertEquals(LirInstructionOps.resultId(unpackInsn), LirSlot.useId(returnInsn.returnValue()))
        );
    }

    @Test
    void runLowersPropertyInitializerThroughMemberAndGlobalHelperRoutes() throws Exception {
        var prepared = prepareContext(
                "body_insn_property_helper_call.gd",
                """
                        class_name BodyInsnPropertyHelperCall
                        extends RefCounted
                        
                        var ready_value: float = abs(Vector3.ZERO.length())
                        
                        func ping() -> float:
                            return ready_value
                        """,
                Map.of("BodyInsnPropertyHelperCall", "RuntimeBodyInsnPropertyHelperCall"),
                true
        );
        var initContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.PROPERTY_INIT,
                "RuntimeBodyInsnPropertyHelperCall",
                "_field_init_ready_value"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var initFunction = initContext.targetFunction();
        var instructions = allInstructions(initFunction);
        var loadStaticInsn = requireOnlyInstruction(initFunction, LoadStaticInsn.class, typedInstruction -> (LoadStaticInsn<Lir>) typedInstruction);
        var methodInsn = requireOnlyInstruction(initFunction, CallMethodInsn.class, typedInstruction -> (CallMethodInsn<Lir>) typedInstruction);
        var globalInsn = requireOnlyInstruction(initFunction, CallGlobalInsn.class, typedInstruction -> (CallGlobalInsn<Lir>) typedInstruction);
        var packInsn = requireOnlyInstruction(initFunction, PackVariantInsn.class, typedInstruction -> (PackVariantInsn<Lir>) typedInstruction);
        var unpackInsn = requireOnlyInstruction(initFunction, UnpackVariantInsn.class, typedInstruction -> (UnpackVariantInsn<Lir>) typedInstruction);
        var returnInsn = requireOnlyReturnInsn(initFunction);

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertEquals("seq_0", initFunction.getEntryBlockId()),
                () -> assertEquals(2, initFunction.getBasicBlockCount()),
                () -> assertEquals("ZERO", loadStaticInsn.staticName()),
                () -> assertEquals("length", methodInsn.methodName()),
                () -> assertEquals(LirInstructionOps.resultId(loadStaticInsn), LirSlot.useId(methodInsn.object())),
                () -> assertEquals("abs", globalInsn.functionName()),
                () -> assertEquals(1, countInstructions(instructions, PackVariantInsn.class)),
                () -> assertEquals(1, countInstructions(instructions, UnpackVariantInsn.class)),
                () -> assertEquals(LirInstructionOps.resultId(methodInsn), LirSlot.useId(packInsn.value())),
                () -> assertEquals(LirInstructionOps.resultId(packInsn), onlyVariableOperandId(globalInsn.args())),
                () -> assertEquals(LirInstructionOps.resultId(globalInsn), LirSlot.useId(unpackInsn.variant())),
                () -> assertEquals(LirInstructionOps.resultId(unpackInsn), LirSlot.useId(returnInsn.returnValue()))
        );
    }

    @Test
    void runLowersSingletonReceiverPropertyInitializerIntoExecutableInitFunction() throws Exception {
        var prepared = prepareContext(
                "body_insn_property_singleton_receiver_call.gd",
                """
                        class_name BodyInsnPropertySingletonReceiverCall
                        extends RefCounted
                        
                        var frames: int = Engine.get_frames_drawn()
                        
                        func ping() -> int:
                            return frames
                        """,
                Map.of(
                        "BodyInsnPropertySingletonReceiverCall",
                        "RuntimeBodyInsnPropertySingletonReceiverCall"
                ),
                true
        );
        var initContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.PROPERTY_INIT,
                "RuntimeBodyInsnPropertySingletonReceiverCall",
                "_field_init_frames"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var initFunction = initContext.targetFunction();
        var instructions = allInstructions(initFunction);
        var receiverLoad = requireOnlyInstruction(initFunction, LoadStaticInsn.class, typedInstruction -> (LoadStaticInsn<Lir>) typedInstruction);
        var methodCall = requireOnlyInstruction(initFunction, CallMethodInsn.class, typedInstruction -> (CallMethodInsn<Lir>) typedInstruction);
        var returnInsn = requireOnlyReturnInsn(initFunction);

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertEquals("seq_0", initFunction.getEntryBlockId()),
                () -> assertTrue(initFunction.getBasicBlockCount() > 0),
                () -> assertEquals("@GlobalScope", receiverLoad.className()),
                () -> assertEquals("Engine", receiverLoad.staticName()),
                () -> assertEquals("get_frames_drawn", methodCall.methodName()),
                () -> assertEquals(LirInstructionOps.resultId(receiverLoad), LirSlot.useId(methodCall.object())),
                () -> assertEquals(LirInstructionOps.resultId(methodCall), LirSlot.useId(returnInsn.returnValue())),
                () -> assertEquals(0, countInstructions(instructions, CallGlobalInsn.class))
        );
    }

    @Test
    void runFailsFastWhenPropertyInitializerCallFactIsMissingDuringBodyLowering() throws Exception {
        var prepared = prepareContext(
                "body_insn_property_missing_call_fact.gd",
                """
                        class_name BodyInsnPropertyMissingCallFact
                        extends RefCounted
                        
                        var ready_value: float = abs(1.0)
                        
                        func ping() -> float:
                            return ready_value
                        """,
                Map.of("BodyInsnPropertyMissingCallFact", "RuntimeBodyInsnPropertyMissingCallFact"),
                true
        );
        var initContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.PROPERTY_INIT,
                "RuntimeBodyInsnPropertyMissingCallFact",
                "_field_init_ready_value"
        );
        var callAnchor = requireSingleCallAnchor(initContext.requireFrontendCfgGraph());
        prepared.context().requireAnalysisData().resolvedCalls().remove(callAnchor);

        var exception = assertThrows(
                IllegalStateException.class,
                () -> new FrontendLoweringBodyInsnPass().run(prepared.context())
        );

        assertTrue(exception.getMessage().contains("Missing published resolved call"), exception.getMessage());
    }

    @Test
    void runRejectsExecutableBodyWithoutPublishedFrontendCfgGraph() throws Exception {
        var prepared = prepareContext(
                "body_insn_missing_graph.gd",
                """
                        class_name BodyInsnMissingGraph
                        extends RefCounted
                        
                        func ping(seed: int) -> int:
                            return seed
                        """,
                Map.of("BodyInsnMissingGraph", "RuntimeBodyInsnMissingGraph"),
                false
        );

        var exception = assertThrows(
                IllegalStateException.class,
                () -> new FrontendLoweringBodyInsnPass().run(prepared.context())
        );

        assertTrue(exception.getMessage().contains("Frontend CFG graph has not been published"), exception.getMessage());
    }

    @Test
    void runLowersInstanceParameterDefaultIntoSelfReadingShell() throws Exception {
        var prepared = prepareContext(
                "body_insn_parameter_default.gd",
                """
                        class_name BodyInsnParameterDefault
                        extends RefCounted
                        
                        var hp: int = 10
                        
                        func restore(amount: int = self.hp):
                            pass
                        """,
                Map.of("BodyInsnParameterDefault", "RuntimeBodyInsnParameterDefault"),
                true
        );
        var defaultContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.PARAMETER_DEFAULT_INIT,
                "RuntimeBodyInsnParameterDefault",
                "_default_restore$amount"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var shell = defaultContext.targetFunction();
        var instructions = allInstructions(shell);
        var loadInsn = requireOnlyInstruction(shell, LoadPropertyInsn.class, typedInstruction -> (LoadPropertyInsn<Lir>) typedInstruction);
        var returnInsn = requireOnlyReturnInsn(shell);
        var selfParameter = shell.getParameter(0);
        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertEquals("seq_0", shell.getEntryBlockId()),
                () -> assertEquals(2, shell.getBasicBlockCount()),
                () -> assertEquals(1, shell.getParameters().size()),
                () -> assertEquals("self", selfParameter == null ? null : selfParameter.name()),
                // The island's `self` reads the shell's own leading parameter slot: the
                // SelfExpression materializes as a plain copy from the "self" variable.
                () -> assertTrue(assignSourcesByTarget(instructions).containsValue("self")),
                () -> assertEquals("hp", loadInsn.propertyName()),
                () -> assertEquals(LirInstructionOps.resultId(loadInsn), LirSlot.useId(returnInsn.returnValue()))
        );
    }

    @Test
    void runLowersStaticParameterDefaultIntoZeroParamShell() throws Exception {
        var prepared = prepareContext(
                "body_insn_static_parameter_default.gd",
                """
                        class_name BodyInsnStaticParameterDefault
                        extends RefCounted
                        
                        static func build(code: int = 7):
                            pass
                        """,
                Map.of("BodyInsnStaticParameterDefault", "RuntimeBodyInsnStaticParameterDefault"),
                true
        );
        var defaultContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.PARAMETER_DEFAULT_INIT,
                "RuntimeBodyInsnStaticParameterDefault",
                "_default_s_build$code"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var shell = defaultContext.targetFunction();
        var literalInsn = requireOnlyInstruction(shell, LiteralIntInsn.class, typedInstruction -> (LiteralIntInsn<Lir>) typedInstruction);
        var returnInsn = requireOnlyReturnInsn(shell);
        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertEquals("seq_0", shell.getEntryBlockId()),
                () -> assertEquals(2, shell.getBasicBlockCount()),
                () -> assertTrue(shell.isStatic()),
                () -> assertTrue(shell.getParameters().isEmpty()),
                // A static default island never observes `self`, so no self slot is declared or read.
                () -> assertTrue(assignSourcesByTarget(allInstructions(shell)).values().stream()
                        .noneMatch("self"::equals)),
                () -> assertEquals(LirInstructionOps.resultId(literalInsn), LirSlot.useId(returnInsn.returnValue()))
        );
    }

    @Test
    void runLowersWideningParameterDefaultThroughReturnBoundary() throws Exception {
        var prepared = prepareContext(
                "body_insn_widening_parameter_default.gd",
                """
                        class_name BodyInsnWideningParameterDefault
                        extends RefCounted
                        
                        func ping(value: float = 1):
                            pass
                        """,
                Map.of("BodyInsnWideningParameterDefault", "RuntimeBodyInsnWideningParameterDefault"),
                true
        );
        var defaultContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.PARAMETER_DEFAULT_INIT,
                "RuntimeBodyInsnWideningParameterDefault",
                "_default_ping$value"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        // The shell returns the parameter slot type (`float`), so the int literal default crosses
        // the shared return boundary as a widening intrinsic cast instead of a Variant round-trip.
        var shell = defaultContext.targetFunction();
        var literalInsn = requireOnlyInstruction(shell, LiteralIntInsn.class, typedInstruction -> (LiteralIntInsn<Lir>) typedInstruction);
        var castInsn = requireOnlyInstruction(shell, CallIntrinsicInsn.class, typedInstruction -> (CallIntrinsicInsn<Lir>) typedInstruction);
        var returnInsn = requireOnlyReturnInsn(shell);
        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertEquals("c_int_to_float", castInsn.intrinsicName()),
                () -> assertEquals(LirInstructionOps.resultId(literalInsn), onlyVariableOperandId(castInsn.args())),
                () -> assertEquals(LirInstructionOps.resultId(castInsn), LirSlot.useId(returnInsn.returnValue())),
                () -> assertEquals(0, countInstructions(allInstructions(shell), PackVariantInsn.class))
        );
    }

    @Test
    void lowerParameterDefaultModuleCompletesFullDefaultPipeline() throws Exception {
        var diagnostics = new DiagnosticManager();
        // The default pass-manager chain (analysis → skeleton → preparation → CFG → body) must
        // materialize accepted parameter defaults end to end instead of failing fast on the
        // PARAMETER_DEFAULT_INIT kind.
        var lowered = new FrontendLoweringPassManager().lower(
                parseModule(
                        List.of(new SourceFixture(
                                "body_insn_parameter_default_pipeline.gd",
                                """
                                        class_name BodyInsnParameterDefaultPipeline
                                        extends RefCounted
                                        
                                        var hp: int = 10
                                        
                                        func restore(amount: int = self.hp, tag = "x"):
                                            pass
                                        """
                        )),
                        Map.of()
                ),
                new ClassRegistry(ExtensionApiLoader.loadDefault()),
                diagnostics
        );

        assertFalse(diagnostics.hasErrors(), diagnostics.snapshot()::toString);
        assertNotNull(lowered);
        var classDef = lowered.getClassDefs().stream()
                .filter(candidate -> candidate.getName().equals("BodyInsnParameterDefaultPipeline"))
                .findFirst()
                .orElseThrow(() -> new AssertionError("class not found"));
        for (var shellName : List.of("_default_restore$amount", "_default_restore$tag")) {
            var shell = classDef.getFunctions().stream()
                    .filter(function -> function.getName().equals(shellName))
                    .findFirst()
                    .orElseThrow(() -> new AssertionError("shell not found: " + shellName));
            assertTrue(shell.getBasicBlockCount() > 0, shellName);
            assertFalse(shell.getEntryBlockId().isEmpty(), shellName);
            requireOnlyReturnInsn(shell);
        }
    }

    @Test
    void runLowersRangeCallForLoopIntoIntrinsicSequenceAndHiddenStateLocals() throws Exception {
        var prepared = prepareContext(
                "body_insn_for_range.gd",
                """
                        class_name BodyInsnForRange
                        extends RefCounted
                        
                        func ping():
                            for i in range(3):
                                print(i)
                        """,
                Map.of("BodyInsnForRange", "RuntimeBodyInsnForRange"),
                true
        );
        var pingContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnForRange",
                "ping"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var function = pingContext.targetFunction();
        var init = forRangeIntrinsics(function, "init");
        var shouldContinue = forRangeIntrinsics(function, "should_continue");
        var get = forRangeIntrinsics(function, "get");
        var next = forRangeIntrinsics(function, "next");
        var assigns = assignSourcesByTarget(allInstructions(function));

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                // hidden state, next temp and source iterator locals are declared with distinct ids and types
                () -> assertEquals(GdccForRangeIterType.FOR_RANGE_ITER, requireVariableType(function, "cfg_for_iter_0")),
                () -> assertEquals(GdccForRangeIterType.FOR_RANGE_ITER, requireVariableType(function, "cfg_for_iter_next_0")),
                () -> assertEquals(GdIntType.INT, requireVariableType(function, "i")),
                // each route operation lowers to exactly one intrinsic
                () -> assertEquals(1, init.size()),
                () -> assertEquals(1, shouldContinue.size()),
                () -> assertEquals(1, get.size()),
                () -> assertEquals(1, next.size()),
                // init writes the hidden state slot and takes the normalized (start, end, step) triple
                () -> assertEquals("cfg_for_iter_0", LirInstructionOps.resultId(init.getFirst())),
                () -> assertEquals(3, init.getFirst().args().size()),
                // should_continue reads the state slot and produces the bool condition temp
                () -> assertEquals("cfg_for_iter_0", onlyVariableOperandId(shouldContinue.getFirst().args())),
                () -> assertEquals(GdBoolType.BOOL, requireIntrinsicResultType(function, shouldContinue.getFirst())),
                // get reads the state slot, produces the raw int element, then commits the source local directly
                () -> assertEquals("cfg_for_iter_0", onlyVariableOperandId(get.getFirst().args())),
                () -> assertEquals(GdIntType.INT, requireIntrinsicResultType(function, get.getFirst())),
                () -> assertEquals(LirInstructionOps.resultId(get.getFirst()), assigns.get("i")),
                // next writes the distinct temp first, then commits it back into the state slot
                () -> assertEquals("cfg_for_iter_next_0", LirInstructionOps.resultId(next.getFirst())),
                () -> assertEquals("cfg_for_iter_0", onlyVariableOperandId(next.getFirst().args())),
                () -> assertEquals("cfg_for_iter_next_0", assigns.get("cfg_for_iter_0")),
                // the loop condition branches on the bool result without compiler-only normalization
                () -> assertEquals(1, countInstructions(allInstructions(function), GoIfInsn.class))
        );
    }

    @Test
    void runLowersIntShorthandForLoopThroughSameRangeIntrinsics() throws Exception {
        var prepared = prepareContext(
                "body_insn_for_int_shorthand.gd",
                """
                        class_name BodyInsnForIntShorthand
                        extends RefCounted
                        
                        func ping():
                            var limit := 3
                            for i in limit:
                                print(i)
                        """,
                Map.of("BodyInsnForIntShorthand", "RuntimeBodyInsnForIntShorthand"),
                true
        );
        var pingContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnForIntShorthand",
                "ping"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var function = pingContext.targetFunction();
        var init = forRangeIntrinsics(function, "init");
        var initArgs = intrinsicArgSlotIds(init.getFirst());

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                // INT_SHORTHAND reuses the range route; no second numeric-shorthand intrinsic set is emitted
                () -> assertEquals(1, init.size()),
                () -> assertEquals(1, forRangeIntrinsics(function, "should_continue").size()),
                () -> assertEquals(1, forRangeIntrinsics(function, "get").size()),
                () -> assertEquals(1, forRangeIntrinsics(function, "next").size()),
                // the single stop operand is normalized into (0, stop, 1): start and step are fresh int constants
                () -> assertEquals(3, initArgs.size()),
                () -> assertEquals(0L, requireIntConstant(function, initArgs.getFirst())),
                () -> assertEquals(1L, requireIntConstant(function, initArgs.get(2)))
        );
    }

    @Test
    void runLowersRangeCallWithExplicitBoundsWithoutConstantPadding() throws Exception {
        var prepared = prepareContext(
                "body_insn_for_range_full.gd",
                """
                        class_name BodyInsnForRangeFull
                        extends RefCounted
                        
                        func ping():
                            for i in range(1, 5, 2):
                                print(i)
                        """,
                Map.of("BodyInsnForRangeFull", "RuntimeBodyInsnForRangeFull"),
                true
        );
        var pingContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnForRangeFull",
                "ping"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var function = pingContext.targetFunction();
        var init = forRangeIntrinsics(function, "init");

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertEquals(3, init.getFirst().args().size()),
                // all three bounds come from source operands, so no lowering-owned constant temps are declared
                () -> assertTrue(function.getVariables().keySet().stream()
                        .noneMatch(id -> id.startsWith("cfg_for_range_const_")))
        );
    }

    @Test
    void runLowersRangeCallWithTwoBoundsDefaultingStepToOne() throws Exception {
        var prepared = prepareContext(
                "body_insn_for_range_two.gd",
                """
                        class_name BodyInsnForRangeTwo
                        extends RefCounted
                        
                        func ping():
                            for i in range(1, 5):
                                print(i)
                        """,
                Map.of("BodyInsnForRangeTwo", "RuntimeBodyInsnForRangeTwo"),
                true
        );
        var pingContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnForRangeTwo",
                "ping"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var function = pingContext.targetFunction();
        var init = forRangeIntrinsics(function, "init");
        var initArgs = intrinsicArgSlotIds(init.getFirst());

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertEquals(3, initArgs.size()),
                // only the missing step is materialized as a fresh constant 1; start/end come from operands
                () -> assertEquals(1L, requireIntConstant(function, initArgs.get(2))),
                () -> assertEquals(1, function.getVariables().keySet().stream()
                        .filter(id -> id.startsWith("cfg_for_range_const_"))
                        .count())
        );
    }

    @Test
    void runLowersExplicitFloatIteratorWithPerElementConversion() throws Exception {
        var prepared = prepareContext(
                "body_insn_for_range_float.gd",
                """
                        class_name BodyInsnForRangeFloat
                        extends RefCounted
                        
                        func ping():
                            for i: float in range(3):
                                print(i)
                        """,
                Map.of("BodyInsnForRangeFloat", "RuntimeBodyInsnForRangeFloat"),
                true
        );
        var pingContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnForRangeFloat",
                "ping"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var function = pingContext.targetFunction();
        var get = forRangeIntrinsics(function, "get");
        var assigns = assignSourcesByTarget(allInstructions(function));
        var committedSource = assigns.get("i");

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                // source iterator local is float while the get raw element stays int
                () -> assertEquals(GdFloatType.FLOAT, requireVariableType(function, "i")),
                () -> assertEquals(GdIntType.INT, requireIntrinsicResultType(function, get.getFirst())),
                // a float conversion temp sits between the int raw element and the float source local
                () -> assertNotEquals(LirInstructionOps.resultId(get.getFirst()), committedSource),
                () -> assertEquals(GdFloatType.FLOAT, requireVariableType(function, committedSource))
        );
    }

    @Test
    void runLowersExplicitVariantIteratorWithPack() throws Exception {
        var prepared = prepareContext(
                "body_insn_for_range_variant.gd",
                """
                        class_name BodyInsnForRangeVariant
                        extends RefCounted
                        
                        func ping():
                            for i: Variant in range(3):
                                print(i)
                        """,
                Map.of("BodyInsnForRangeVariant", "RuntimeBodyInsnForRangeVariant"),
                true
        );
        var pingContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnForRangeVariant",
                "ping"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var function = pingContext.targetFunction();
        var instructions = allInstructions(function);
        var get = forRangeIntrinsics(function, "get");
        var assigns = assignSourcesByTarget(instructions);
        var committedSource = assigns.get("i");

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                // source iterator local is Variant while the get raw element stays int
                () -> assertEquals(GdVariantType.VARIANT, requireVariableType(function, "i")),
                () -> assertEquals(GdIntType.INT, requireIntrinsicResultType(function, get.getFirst())),
                // the int raw element is packed into Variant before committing the source local
                () -> assertEquals(GdVariantType.VARIANT, requireVariableType(function, committedSource)),
                () -> assertTrue(packResultIds(instructions).contains(committedSource))
        );
    }

    @Test
    void runLowersNestedForLoopsWithDistinctHiddenStateSlots() throws Exception {
        var prepared = prepareContext(
                "body_insn_for_range_nested.gd",
                """
                        class_name BodyInsnForRangeNested
                        extends RefCounted
                        
                        func ping():
                            for i in range(3):
                                for j in range(2):
                                    print(i + j)
                        """,
                Map.of("BodyInsnForRangeNested", "RuntimeBodyInsnForRangeNested"),
                true
        );
        var pingContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnForRangeNested",
                "ping"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var function = pingContext.targetFunction();
        var stateSlots = function.getVariables().keySet().stream()
                .filter(id -> id.matches("cfg_for_iter_\\d+"))
                .toList();
        var nextTemps = function.getVariables().keySet().stream()
                .filter(id -> id.matches("cfg_for_iter_next_\\d+"))
                .toList();

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                // each loop owns a distinct compiler-only state local and a distinct next temp
                () -> assertEquals(2, stateSlots.size()),
                () -> assertEquals(2, nextTemps.size()),
                () -> assertTrue(stateSlots.stream()
                        .allMatch(id -> requireVariableType(function, id) == GdccForRangeIterType.FOR_RANGE_ITER)),
                // source-facing iterator locals keep their exposed int type under their own names
                () -> assertEquals(GdIntType.INT, requireVariableType(function, "i")),
                () -> assertEquals(GdIntType.INT, requireVariableType(function, "j")),
                // both loops emit their own init/next intrinsics
                () -> assertEquals(2, forRangeIntrinsics(function, "init").size()),
                () -> assertEquals(2, forRangeIntrinsics(function, "next").size())
        );
    }

    @Test
    void runKeepsHiddenIteratorStateOutOfOrdinaryValueSurfaces() throws Exception {
        var prepared = prepareContext(
                "body_insn_for_range_boundary.gd",
                """
                        class_name BodyInsnForRangeBoundary
                        extends RefCounted
                        
                        var sink: int
                        
                        func ping() -> int:
                            for i in range(3):
                                sink = i
                                print(i)
                            return 0
                        """,
                Map.of("BodyInsnForRangeBoundary", "RuntimeBodyInsnForRangeBoundary"),
                true
        );
        var pingContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnForRangeBoundary",
                "ping"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var function = pingContext.targetFunction();
        var instructions = allInstructions(function);
        var ordinarySlots = ordinaryValueSurfaceSlots(instructions);
        var assigns = assignSourcesByTarget(instructions);
        var storeValues = storeValueIdsForProperty(instructions, "sink");

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                // the compiler-only state slot and next temp never reach an ordinary value surface
                () -> assertFalse(ordinarySlots.contains("cfg_for_iter_0")),
                () -> assertFalse(ordinarySlots.contains("cfg_for_iter_next_0")),
                // positive control: the source iterator local does flow into the ordinary property store
                // (read into a temp the store consumes), proving the ordinary surface set is exercised
                () -> assertEquals(1, storeValues.size()),
                () -> assertEquals("i", assigns.get(storeValues.getFirst()))
        );
    }

    @Test
    void runLowersGenericVariantForLoopIntoVariantIterIntrinsicSequence() throws Exception {
        var prepared = prepareContext(
                "body_insn_for_variant.gd",
                """
                        class_name BodyInsnForVariant
                        extends RefCounted
                        
                        func ping(values):
                            for item in values:
                                print(item)
                        """,
                Map.of("BodyInsnForVariant", "RuntimeBodyInsnForVariant"),
                true
        );
        var pingContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnForVariant",
                "ping"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var function = pingContext.targetFunction();
        var init = forVariantIntrinsics(function, "init");
        var shouldContinue = forVariantIntrinsics(function, "should_continue");
        var get = forVariantIntrinsics(function, "get");
        var next = forVariantIntrinsics(function, "next");
        var assigns = assignSourcesByTarget(allInstructions(function));

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                // hidden state and next temp use the variant iter compiler-only type
                () -> assertEquals(GdccForVariantIterType.FOR_VARIANT_ITER, requireVariableType(function, "cfg_for_iter_0")),
                () -> assertEquals(GdccForVariantIterType.FOR_VARIANT_ITER, requireVariableType(function, "cfg_for_iter_next_0")),
                // source-facing iterator local is Variant (untyped iterable → Variant element)
                () -> assertEquals(GdVariantType.VARIANT, requireVariableType(function, "item")),
                // each route operation lowers to exactly one intrinsic
                () -> assertEquals(1, init.size()),
                () -> assertEquals(1, shouldContinue.size()),
                () -> assertEquals(1, get.size()),
                () -> assertEquals(1, next.size()),
                // init writes the hidden state slot and takes a single Variant source operand
                () -> assertEquals("cfg_for_iter_0", LirInstructionOps.resultId(init.getFirst())),
                () -> assertEquals(1, init.getFirst().args().size()),
                // should_continue reads the state slot and produces the bool condition temp
                () -> assertEquals("cfg_for_iter_0", onlyVariableOperandId(shouldContinue.getFirst().args())),
                () -> assertEquals(GdBoolType.BOOL, requireIntrinsicResultType(function, shouldContinue.getFirst())),
                // get reads the state slot, produces a Variant element, then commits the source local
                () -> assertEquals("cfg_for_iter_0", onlyVariableOperandId(get.getFirst().args())),
                () -> assertEquals(GdVariantType.VARIANT, requireIntrinsicResultType(function, get.getFirst())),
                () -> assertEquals(LirInstructionOps.resultId(get.getFirst()), assigns.get("item")),
                // next writes the distinct temp first, then commits it back into the state slot
                () -> assertEquals("cfg_for_iter_next_0", LirInstructionOps.resultId(next.getFirst())),
                () -> assertEquals("cfg_for_iter_0", onlyVariableOperandId(next.getFirst().args())),
                () -> assertEquals("cfg_for_iter_next_0", assigns.get("cfg_for_iter_0"))
        );
    }

    @Test
    void runLowersTypedArrayForLoopThroughArrayIntrinsicsAndUnpacksItems() throws Exception {
        var prepared = prepareContext(
                "body_insn_for_variant_typed.gd",
                """
                        class_name BodyInsnForVariantTyped
                        extends RefCounted
                        
                        func ping(values: Array[int]):
                            for item in values:
                                print(item)
                        """,
                Map.of("BodyInsnForVariantTyped", "RuntimeBodyInsnForVariantTyped"),
                true
        );
        var pingContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnForVariantTyped",
                "ping"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var function = pingContext.targetFunction();
        var instructions = allInstructions(function);
        var get = forArrayIntrinsics(function, "get");
        var assigns = assignSourcesByTarget(instructions);
        var committedSource = assigns.get("item");

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                // Array[int] uses the dedicated ARRAY route, never the generic Variant route.
                () -> assertEquals(GdccForArrayIterType.FOR_ARRAY_ITER, requireVariableType(function, "cfg_for_iter_0")),
                () -> assertEquals(GdccForArrayIterType.FOR_ARRAY_ITER, requireVariableType(function, "cfg_for_iter_next_0")),
                // source-facing iterator local is int (semanticElementType from Array[int])
                () -> assertEquals(GdIntType.INT, requireVariableType(function, "item")),
                () -> assertEquals(1, forArrayIntrinsics(function, "init").size()),
                () -> assertEquals(1, forArrayIntrinsics(function, "should_continue").size()),
                () -> assertEquals(1, get.size()),
                () -> assertEquals(1, forArrayIntrinsics(function, "next").size()),
                // get returns Variant, then unpacking converts it to the typed source iterator local.
                () -> assertEquals(GdVariantType.VARIANT,
                        requireIntrinsicResultType(function, get.getFirst())),
                () -> assertNotEquals(LirInstructionOps.resultId(get.getFirst()), committedSource),
                () -> assertTrue(unpackResultIds(instructions).contains(committedSource))
        );
    }

    @Test
    void runLowersTypedStringForLoopThroughStringIntrinsicsWithoutUnpack() throws Exception {
        var prepared = prepareContext(
                "body_insn_for_string.gd",
                """
                        class_name BodyInsnForString
                        extends RefCounted
                        
                        func ping(text: String):
                            for character in text:
                                print(character)
                        """,
                Map.of("BodyInsnForString", "RuntimeBodyInsnForString"),
                true
        );
        var pingContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnForString",
                "ping"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var function = pingContext.targetFunction();
        var instructions = allInstructions(function);
        var get = forStringIntrinsics(function, "get");
        var assigns = assignSourcesByTarget(instructions);

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertEquals(GdccForStringIterType.FOR_STRING_ITER, requireVariableType(function, "cfg_for_iter_0")),
                () -> assertEquals(GdccForStringIterType.FOR_STRING_ITER, requireVariableType(function, "cfg_for_iter_next_0")),
                () -> assertEquals(GdStringType.STRING, requireVariableType(function, "character")),
                () -> assertEquals(1, forStringIntrinsics(function, "init").size()),
                () -> assertEquals(1, forStringIntrinsics(function, "should_continue").size()),
                () -> assertEquals(1, get.size()),
                () -> assertEquals(1, forStringIntrinsics(function, "next").size()),
                // String get already returns the exposed String element, so no Variant unpack occurs.
                () -> assertEquals(GdStringType.STRING, requireIntrinsicResultType(function, get.getFirst())),
                () -> assertEquals(LirInstructionOps.resultId(get.getFirst()), assigns.get("character")),
                () -> assertEquals(0, countInstructions(instructions, UnpackVariantInsn.class))
        );
    }

    @Test
    void runLowersPackedArrayForLoopThroughPackedArrayIntrinsicsWithoutUnpack() throws Exception {
        var prepared = prepareContext(
                "body_insn_for_packed_array.gd",
                """
                        class_name BodyInsnForPackedArray
                        extends RefCounted
                        
                        func ping(values: PackedInt32Array):
                            for item in values:
                                print(item)
                        """,
                Map.of("BodyInsnForPackedArray", "RuntimeBodyInsnForPackedArray"),
                true
        );
        var pingContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnForPackedArray",
                "ping"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var function = pingContext.targetFunction();
        var instructions = allInstructions(function);
        var get = forPackedArrayIntrinsics(function, "get");
        var assigns = assignSourcesByTarget(instructions);

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertEquals(GdccForPackedArrayIterType.FOR_PACKED_INT32_ARRAY_ITER,
                        requireVariableType(function, "cfg_for_iter_0")),
                () -> assertEquals(GdccForPackedArrayIterType.FOR_PACKED_INT32_ARRAY_ITER,
                        requireVariableType(function, "cfg_for_iter_next_0")),
                () -> assertEquals(GdIntType.INT, requireVariableType(function, "item")),
                () -> assertEquals(1, forPackedArrayIntrinsics(function, "init").size()),
                () -> assertEquals(1, forPackedArrayIntrinsics(function, "should_continue").size()),
                () -> assertEquals(1, get.size()),
                () -> assertEquals(1, forPackedArrayIntrinsics(function, "next").size()),
                () -> assertEquals(GdIntType.INT, requireIntrinsicResultType(function, get.getFirst())),
                () -> assertEquals(LirInstructionOps.resultId(get.getFirst()), assigns.get("item")),
                () -> assertEquals(0, countInstructions(instructions, UnpackVariantInsn.class))
        );
    }

    @Test
    void runLowersFloatShorthandForLoopThroughFloatIntrinsicsWithoutUnpack() throws Exception {
        var prepared = prepareContext(
                "body_insn_for_float.gd",
                """
                        class_name BodyInsnForFloat
                        extends RefCounted
                        
                        func ping(limit: float):
                            for value in limit:
                                print(value)
                        """,
                Map.of("BodyInsnForFloat", "RuntimeBodyInsnForFloat"),
                true
        );
        var pingContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnForFloat",
                "ping"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var function = pingContext.targetFunction();
        var instructions = allInstructions(function);
        var get = forFloatIntrinsics(function, "get");
        var assigns = assignSourcesByTarget(instructions);

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertEquals(GdccForFloatIterType.FOR_FLOAT_ITER, requireVariableType(function, "cfg_for_iter_0")),
                () -> assertEquals(GdccForFloatIterType.FOR_FLOAT_ITER, requireVariableType(function, "cfg_for_iter_next_0")),
                () -> assertEquals(GdFloatType.FLOAT, requireVariableType(function, "value")),
                () -> assertEquals(1, forFloatIntrinsics(function, "init").size()),
                () -> assertEquals(1, forFloatIntrinsics(function, "should_continue").size()),
                () -> assertEquals(1, get.size()),
                () -> assertEquals(1, forFloatIntrinsics(function, "next").size()),
                () -> assertEquals(GdFloatType.FLOAT, requireIntrinsicResultType(function, get.getFirst())),
                () -> assertEquals(LirInstructionOps.resultId(get.getFirst()), assigns.get("value")),
                () -> assertEquals(0, countInstructions(instructions, UnpackVariantInsn.class))
        );
    }

    @Test
    void runLowersTypedDictionaryForLoopThroughDictionaryIntrinsicsAndUnpacksKeys() throws Exception {
        var prepared = prepareContext(
                "body_insn_for_dictionary.gd",
                """
                        class_name BodyInsnForDictionary
                        extends RefCounted
                        
                        func ping(table: Dictionary[String, int]):
                            for key in table:
                                print(key)
                        """,
                Map.of("BodyInsnForDictionary", "RuntimeBodyInsnForDictionary"),
                true
        );
        var pingContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnForDictionary",
                "ping"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var function = pingContext.targetFunction();
        var instructions = allInstructions(function);
        var get = forDictionaryIntrinsics(function, "get");
        var assigns = assignSourcesByTarget(instructions);
        var committedSource = assigns.get("key");

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertEquals(GdccForDictionaryIterType.FOR_DICTIONARY_ITER,
                        requireVariableType(function, "cfg_for_iter_0")),
                () -> assertEquals(GdccForDictionaryIterType.FOR_DICTIONARY_ITER,
                        requireVariableType(function, "cfg_for_iter_next_0")),
                // Dictionary iteration exposes its typed key, not its value.
                () -> assertEquals(GdStringType.STRING, requireVariableType(function, "key")),
                () -> assertEquals(1, forDictionaryIntrinsics(function, "init").size()),
                () -> assertEquals(1, forDictionaryIntrinsics(function, "should_continue").size()),
                () -> assertEquals(1, get.size()),
                () -> assertEquals(1, forDictionaryIntrinsics(function, "next").size()),
                () -> assertEquals(GdVariantType.VARIANT, requireIntrinsicResultType(function, get.getFirst())),
                () -> assertNotEquals(LirInstructionOps.resultId(get.getFirst()), committedSource),
                () -> assertTrue(unpackResultIds(instructions).contains(committedSource))
        );
    }

    @Test
    void runKeepsNestedForIteratorReadsAsIntWithoutBareVariantAssign() throws Exception {
        var prepared = prepareContext(
                "body_insn_nested_for_iterator_read.gd",
                """
                        class_name BodyInsnNestedForIteratorRead
                        extends RefCounted
                        
                        func ping() -> int:
                            var total := 0
                            for i in range(3):
                                for j in range(2):
                                    if j == 1:
                                        break
                                    total = total + j
                                total = total + i
                            return total
                        """,
                Map.of("BodyInsnNestedForIteratorRead", "RuntimeBodyInsnNestedForIteratorRead"),
                true
        );
        var pingContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnNestedForIteratorRead",
                "ping"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var function = pingContext.targetFunction();
        var instructions = allInstructions(function);
        var bareIntToVariantAssigns = instructions.stream()
                .filter(AssignInsn.class::isInstance)
                .map(AssignInsn.class::cast)
                .filter(assign -> requireVariableType(function, LirInstructionOps.resultId(assign)) == GdVariantType.VARIANT
                        && requireVariableType(function, LirSlot.useId(assign.source())) == GdIntType.INT)
                .toList();

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertEquals(GdIntType.INT, requireVariableType(function, "i")),
                () -> assertEquals(GdIntType.INT, requireVariableType(function, "j")),
                () -> assertTrue(
                        bareIntToVariantAssigns.isEmpty(),
                        () -> "nested for iterator reads must not emit bare AssignInsn(int -> Variant); found "
                                + bareIntToVariantAssigns
                )
        );
    }

    @Test
    void runLowersForLoopBreakAndContinueToRegionExitAndUpdateGotos() throws Exception {
        var prepared = prepareContext(
                "body_insn_for_break_continue.gd",
                """
                        class_name BodyInsnForBreakContinue
                        extends RefCounted
                        
                        func ping(stop_now: bool, skip_now: bool) -> int:
                            var total := 0
                            for i in range(5):
                                if stop_now:
                                    break
                                if skip_now:
                                    continue
                                total = total + i
                            return total
                        """,
                Map.of("BodyInsnForBreakContinue", "RuntimeBodyInsnForBreakContinue"),
                true
        );
        var pingContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnForBreakContinue",
                "ping"
        );
        var functionDecl = assertInstanceOf(FunctionDeclaration.class, pingContext.sourceOwner());
        var forStatement = assertInstanceOf(ForStatement.class, functionDecl.body().statements().get(1));
        var breakIf = assertInstanceOf(IfStatement.class, forStatement.body().statements().getFirst());
        var continueIf = assertInstanceOf(IfStatement.class, forStatement.body().statements().get(1));
        var forRegion = assertInstanceOf(FrontendForRegion.class, pingContext.requireFrontendCfgRegion(forStatement));
        var breakIfRegion = assertInstanceOf(FrontendIfRegion.class, pingContext.requireFrontendCfgRegion(breakIf));
        var continueIfRegion = assertInstanceOf(FrontendIfRegion.class, pingContext.requireFrontendCfgRegion(continueIf));

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var function = pingContext.targetFunction();
        var breakThen = requireBlock(function, breakIfRegion.thenEntryId());
        var continueThen = requireBlock(function, continueIfRegion.thenEntryId());
        var breakGoto = assertLirType(GotoInsn.class, breakThen.getTerminator(), typedInstruction -> (GotoInsn<Lir>) typedInstruction);
        var continueGoto = assertLirType(GotoInsn.class, continueThen.getTerminator(), typedInstruction -> (GotoInsn<Lir>) typedInstruction);
        var conditionBranch = requireReachableGoIf(
                function,
                forRegion.conditionEntryId(),
                forRegion.bodyEntryId(),
                forRegion.exitId()
        );
        var updateGoto = assertLirType(
                GotoInsn.class,
                requireBlock(function, forRegion.updateEntryId()).getTerminator(), typedInstruction -> (GotoInsn<Lir>) typedInstruction
        );

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertEquals(forRegion.exitId(), LirEdge.labelOf(breakGoto.target())),
                () -> assertEquals(forRegion.updateEntryId(), LirEdge.labelOf(continueGoto.target())),
                () -> assertNotEquals(forRegion.conditionEntryId(), LirEdge.labelOf(continueGoto.target())),
                () -> assertEquals(forRegion.bodyEntryId(), LirEdge.labelOf(conditionBranch.yes())),
                () -> assertEquals(forRegion.exitId(), LirEdge.labelOf(conditionBranch.no())),
                () -> assertEquals(forRegion.conditionEntryId(), LirEdge.labelOf(updateGoto.target())),
                () -> assertEquals(1, forRangeIntrinsics(function, "init").size()),
                () -> assertEquals(1, forRangeIntrinsics(function, "should_continue").size()),
                () -> assertEquals(1, forRangeIntrinsics(function, "get").size()),
                () -> assertEquals(1, forRangeIntrinsics(function, "next").size())
        );
    }

    @Test
    void runLowersWhileLoopBreakAndContinueToRegionExitAndConditionGotos() throws Exception {
        var prepared = prepareContext(
                "body_insn_while_break_continue.gd",
                """
                        class_name BodyInsnWhileBreakContinue
                        extends RefCounted
                        
                        func ping(flag: bool, stop_now: bool, skip_now: bool, payload: int) -> int:
                            while flag:
                                if stop_now:
                                    break
                                if skip_now:
                                    continue
                                payload = payload + 1
                            return payload
                        """,
                Map.of("BodyInsnWhileBreakContinue", "RuntimeBodyInsnWhileBreakContinue"),
                true
        );
        var pingContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnWhileBreakContinue",
                "ping"
        );
        var functionDecl = assertInstanceOf(FunctionDeclaration.class, pingContext.sourceOwner());
        var whileStatement = assertInstanceOf(WhileStatement.class, functionDecl.body().statements().getFirst());
        var breakIf = assertInstanceOf(IfStatement.class, whileStatement.body().statements().getFirst());
        var continueIf = assertInstanceOf(IfStatement.class, whileStatement.body().statements().get(1));
        var whileRegion = assertInstanceOf(
                FrontendWhileRegion.class,
                pingContext.requireFrontendCfgRegion(whileStatement)
        );
        var breakIfRegion = assertInstanceOf(FrontendIfRegion.class, pingContext.requireFrontendCfgRegion(breakIf));
        var continueIfRegion = assertInstanceOf(FrontendIfRegion.class, pingContext.requireFrontendCfgRegion(continueIf));

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var function = pingContext.targetFunction();
        var breakThen = requireBlock(function, breakIfRegion.thenEntryId());
        var continueThen = requireBlock(function, continueIfRegion.thenEntryId());
        var breakGoto = assertLirType(GotoInsn.class, breakThen.getTerminator(), typedInstruction -> (GotoInsn<Lir>) typedInstruction);
        var continueGoto = assertLirType(GotoInsn.class, continueThen.getTerminator(), typedInstruction -> (GotoInsn<Lir>) typedInstruction);
        var conditionBranch = requireReachableGoIf(
                function,
                whileRegion.conditionEntryId(),
                whileRegion.bodyEntryId(),
                whileRegion.exitId()
        );
        var bodyTailGoto = assertLirType(
                GotoInsn.class,
                requireBlock(function, continueIfRegion.mergeId()).getTerminator(), typedInstruction -> (GotoInsn<Lir>) typedInstruction
        );

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertEquals(whileRegion.exitId(), LirEdge.labelOf(breakGoto.target())),
                () -> assertEquals(whileRegion.conditionEntryId(), LirEdge.labelOf(continueGoto.target())),
                () -> assertEquals(whileRegion.bodyEntryId(), LirEdge.labelOf(conditionBranch.yes())),
                () -> assertEquals(whileRegion.exitId(), LirEdge.labelOf(conditionBranch.no())),
                () -> assertEquals(whileRegion.conditionEntryId(), LirEdge.labelOf(bodyTailGoto.target()))
        );
    }

    @Test
    void runLowersNestedForAndWhileLoopControlToInnermostRegionGotos() throws Exception {
        var prepared = prepareContext(
                "body_insn_nested_for_while_break_continue.gd",
                """
                        class_name BodyInsnNestedForWhileBreakContinue
                        extends RefCounted
                        
                        func ping(
                                outer_flag: bool,
                                stop_for: bool,
                                skip_for: bool,
                                stop_while: bool
                        ) -> int:
                            var total := 0
                            while outer_flag:
                                for i in range(3):
                                    if stop_for:
                                        break
                                    if skip_for:
                                        continue
                                    total = total + i
                                if stop_while:
                                    break
                            return total
                        """,
                Map.of("BodyInsnNestedForWhileBreakContinue", "RuntimeBodyInsnNestedForWhileBreakContinue"),
                true
        );
        var pingContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnNestedForWhileBreakContinue",
                "ping"
        );
        var functionDecl = assertInstanceOf(FunctionDeclaration.class, pingContext.sourceOwner());
        var outerWhile = assertInstanceOf(WhileStatement.class, functionDecl.body().statements().get(1));
        var innerFor = assertInstanceOf(ForStatement.class, outerWhile.body().statements().getFirst());
        var forBreakIf = assertInstanceOf(IfStatement.class, innerFor.body().statements().getFirst());
        var forContinueIf = assertInstanceOf(IfStatement.class, innerFor.body().statements().get(1));
        var whileBreakIf = assertInstanceOf(IfStatement.class, outerWhile.body().statements().get(1));
        var whileRegion = assertInstanceOf(
                FrontendWhileRegion.class,
                pingContext.requireFrontendCfgRegion(outerWhile)
        );
        var forRegion = assertInstanceOf(FrontendForRegion.class, pingContext.requireFrontendCfgRegion(innerFor));
        var forBreakIfRegion = assertInstanceOf(FrontendIfRegion.class, pingContext.requireFrontendCfgRegion(forBreakIf));
        var forContinueIfRegion = assertInstanceOf(
                FrontendIfRegion.class,
                pingContext.requireFrontendCfgRegion(forContinueIf)
        );
        var whileBreakIfRegion = assertInstanceOf(
                FrontendIfRegion.class,
                pingContext.requireFrontendCfgRegion(whileBreakIf)
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var function = pingContext.targetFunction();
        var forBreakGoto = assertLirType(
                GotoInsn.class,
                requireBlock(function, forBreakIfRegion.thenEntryId()).getTerminator(), typedInstruction -> (GotoInsn<Lir>) typedInstruction
        );
        var forContinueGoto = assertLirType(
                GotoInsn.class,
                requireBlock(function, forContinueIfRegion.thenEntryId()).getTerminator(), typedInstruction -> (GotoInsn<Lir>) typedInstruction
        );
        var whileBreakGoto = assertLirType(
                GotoInsn.class,
                requireBlock(function, whileBreakIfRegion.thenEntryId()).getTerminator(), typedInstruction -> (GotoInsn<Lir>) typedInstruction
        );

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertEquals(forRegion.exitId(), LirEdge.labelOf(forBreakGoto.target())),
                () -> assertEquals(forRegion.updateEntryId(), LirEdge.labelOf(forContinueGoto.target())),
                () -> assertNotEquals(whileRegion.exitId(), LirEdge.labelOf(forBreakGoto.target())),
                () -> assertNotEquals(whileRegion.conditionEntryId(), LirEdge.labelOf(forContinueGoto.target())),
                () -> assertEquals(whileRegion.exitId(), LirEdge.labelOf(whileBreakGoto.target())),
                () -> assertNotEquals(forRegion.exitId(), LirEdge.labelOf(whileBreakGoto.target()))
        );
    }

    @Test
    void typedFallthroughStopsBeforeBodyLoweringWithASingleDiagnostic() throws Exception {
        var module = parseModule(List.of(new SourceFixture("missing_return.gd", """
                class_name MissingReturn
                extends RefCounted

                func ping() -> int:
                    pass
                """)), Map.of());
        var diagnostics = new DiagnosticManager();
        assertNull(new FrontendLoweringPassManager().lower(module,
                new ClassRegistry(ExtensionApiLoader.loadDefault()), diagnostics));
        var errors = diagnostics.snapshot().asList();
        assertEquals(1, errors.size(), errors::toString);
        assertEquals("sema.type_check", errors.getFirst().category());
        assertEquals("Not all code paths return a value.", errors.getFirst().message());
    }

    @ParameterizedTest
    @ValueSource(strings = {"0, _", "_, 0", "_"})
    void lowersTypedMatchThroughTheFirstUnguardedCatchAll(String patterns) throws Exception {
        var ping = lowerSourcePingFunction("match_returns.gd", "MatchReturns", """
                class_name MatchReturns
                extends RefCounted

                func ping(n: int) -> int:
                    match n:
                        _ when n < 0:
                            return 1
                        %s:
                            return 2
                        7:
                            return 3
                """.formatted(patterns));
        var instructions = allInstructions(ping.targetFunction());
        assertEquals(2, countInstructions(instructions, ReturnInsn.class));
        for (var instruction : instructions) {
            if (instruction instanceof ReturnInsn<Lir>(var returnValue)) {
                assertNotNull(returnValue);
            }
        }
    }

    @Test
    void lowersLambdaBodyWithoutACreationSiteAfterMatchCatchAll() throws Exception {
        var ping = lowerSourcePingFunction("match_dead_lambda.gd", "DeadLambda", """
                class_name DeadLambda
                extends RefCounted

                func ping(n: int) -> int:
                    match n:
                        _:
                            return 1
                        7:
                            var cb := func() -> int:
                                return n
                            return 2
                """);
        assertEquals(1, ping.analysisData().lambdaPlans().size());
        assertEquals(0, countInstructions(allInstructions(ping.targetFunction()), ConstructLambdaInsn.class));
        assertNotNull(requireOnlyReturnInsn(ping.targetFunction()).returnValue());
    }

    @Test
    void keepsCoroutineFlagWhenOnlyAwaitIsAfterMatchCatchAll() throws Exception {
        var ping = lowerSourcePingFunction("match_dead_await.gd", "DeadAwait", """
                class_name DeadAwait
                extends RefCounted

                signal tick

                func ping(n: int) -> int:
                    match n:
                        var bound:
                            return bound
                        7:
                            await tick
                            return 2
                """);
        assertTrue(ping.targetFunction().isCoroutine());
        assertEquals(0, countInstructions(allInstructions(ping.targetFunction()), AwaitInsn.class));
        assertNotNull(requireOnlyReturnInsn(ping.targetFunction()).returnValue());
    }

    @Test
    void runLowersIntLiteralMatchIntoEqualWithoutGetVariantType() throws Exception {
        var prepared = prepareContext(
                "body_insn_match_int_literal.gd",
                """
                        class_name BodyInsnMatchIntLiteral
                        extends RefCounted
                        
                        func ping(value: int) -> int:
                            match value:
                                1:
                                    return 10
                                _:
                                    return 0
                        """,
                Map.of("BodyInsnMatchIntLiteral", "RuntimeBodyInsnMatchIntLiteral"),
                true
        );
        var pingContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnMatchIntLiteral",
                "ping"
        );
        new FrontendLoweringBodyInsnPass().run(prepared.context());
        var instructions = allInstructions(pingContext.targetFunction());
        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertEquals(0, countInstructions(instructions, GetVariantTypeInsn.class)),
                () -> assertTrue(countInstructions(instructions, BinaryOpInsn.class) >= 1)
        );
        assertTrue(allInstructions(pingContext.targetFunction()).stream()
                .filter(BinaryOpInsn.class::isInstance)
                .map(typedInstruction -> (BinaryOpInsn<Lir>) typedInstruction)
                .anyMatch(insn -> insn.op() == GodotOperator.EQUAL));
    }

    @Test
    void runLowersMatchBindIntoAssignOfSubject() throws Exception {
        var prepared = prepareContext(
                "body_insn_match_bind.gd",
                """
                        class_name BodyInsnMatchBind
                        extends RefCounted
                        
                        func ping(value: int) -> int:
                            match value:
                                var bound:
                                    return bound
                        """,
                Map.of("BodyInsnMatchBind", "RuntimeBodyInsnMatchBind"),
                true
        );
        var pingContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnMatchBind",
                "ping"
        );
        new FrontendLoweringBodyInsnPass().run(prepared.context());
        var function = pingContext.targetFunction();
        assertEquals(GdIntType.INT, requireVariableType(function, "bound"));
        assertTrue(assignSourcesByTarget(allInstructions(function)).containsKey("bound"));
    }

    @Test
    void runLowersNullLiteralMatchIntoVariantIsNilOnVariantSubject() throws Exception {
        var prepared = prepareContext(
                "body_insn_match_null.gd",
                """
                        class_name BodyInsnMatchNull
                        extends RefCounted
                        
                        func ping(value) -> int:
                            match value:
                                null:
                                    return 1
                                _:
                                    return 0
                        """,
                Map.of("BodyInsnMatchNull", "RuntimeBodyInsnMatchNull"),
                true
        );
        var pingContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnMatchNull",
                "ping"
        );
        new FrontendLoweringBodyInsnPass().run(prepared.context());
        assertTrue(countInstructions(allInstructions(pingContext.targetFunction()), VariantIsNilInsn.class) >= 1);
    }

    @Test
    void runLowersRuntimeExpressionPatternWithGetVariantTypeOnVariantSubject() throws Exception {
        var prepared = prepareContext(
                "body_insn_match_runtime.gd",
                """
                        class_name BodyInsnMatchRuntime
                        extends RefCounted
                        
                        func side() -> int:
                            return 7
                        
                        func ping(value) -> int:
                            match value:
                                side():
                                    return 1
                                _:
                                    return 0
                        """,
                Map.of("BodyInsnMatchRuntime", "RuntimeBodyInsnMatchRuntime"),
                true
        );
        var pingContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnMatchRuntime",
                "ping"
        );
        var rootBlock = assertInstanceOf(Block.class, pingContext.loweringRoot());
        var match = assertInstanceOf(MatchStatement.class, rootBlock.statements().getFirst());
        new FrontendLoweringBodyInsnPass().run(prepared.context());
        var instructions = allInstructions(pingContext.targetFunction());
        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertTrue(countInstructions(instructions, GetVariantTypeInsn.class) >= 2),
                () -> assertInstanceOf(FrontendMatchRegion.class, pingContext.requireFrontendCfgRegion(match))
        );
        assertFalse(allInstructions(pingContext.targetFunction()).stream()
                .filter(BinaryOpInsn.class::isInstance)
                .map(typedInstruction -> (BinaryOpInsn<Lir>) typedInstruction)
                .anyMatch(insn -> insn.op() == GodotOperator.OR || insn.op() == GodotOperator.AND));
    }

    @Test
    void runLowersStringLiteralAgainstStringNameSubjectWithoutTypeof() throws Exception {
        var prepared = prepareContext(
                "body_insn_match_string_name.gd",
                """
                        class_name BodyInsnMatchStringName
                        extends RefCounted
                        
                        func ping(value: StringName) -> int:
                            match value:
                                "hello":
                                    return 1
                                _:
                                    return 0
                        """,
                Map.of("BodyInsnMatchStringName", "RuntimeBodyInsnMatchStringName"),
                true
        );
        var pingContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnMatchStringName",
                "ping"
        );
        new FrontendLoweringBodyInsnPass().run(prepared.context());
        var instructions = allInstructions(pingContext.targetFunction());
        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertEquals(0, countInstructions(instructions, GetVariantTypeInsn.class)),
                () -> assertTrue(instructions.stream()
                        .filter(BinaryOpInsn.class::isInstance)
                        .map(typedInstruction -> (BinaryOpInsn<Lir>) typedInstruction)
                        .anyMatch(insn -> insn.op() == GodotOperator.EQUAL)),
                () -> assertFalse(instructions.stream()
                        .filter(BinaryOpInsn.class::isInstance)
                        .map(typedInstruction -> (BinaryOpInsn<Lir>) typedInstruction)
                        .anyMatch(insn -> insn.op() == GodotOperator.OR))
        );
    }

    @Test
    void runEvaluatesRuntimeOrPatternOnlyOnMissEdge() throws Exception {
        var prepared = prepareContext(
                "body_insn_match_or_lazy.gd",
                """
                        class_name BodyInsnMatchOrLazy
                        extends RefCounted
                        
                        func side() -> int:
                            return 7
                        
                        func ping(value: int) -> int:
                            match value:
                                1, side():
                                    return 1
                                _:
                                    return 0
                        """,
                Map.of("BodyInsnMatchOrLazy", "RuntimeBodyInsnMatchOrLazy"),
                true
        );
        var pingContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnMatchOrLazy",
                "ping"
        );
        var rootBlock = assertInstanceOf(Block.class, pingContext.loweringRoot());
        var match = assertInstanceOf(MatchStatement.class, rootBlock.statements().getFirst());
        var region = assertInstanceOf(FrontendMatchRegion.class, pingContext.requireFrontendCfgRegion(match));
        new FrontendLoweringBodyInsnPass().run(prepared.context());
        var headerBlock = requireBlock(pingContext.targetFunction(), region.headerEntryId());
        var firstTest = requireBlock(pingContext.targetFunction(), region.sections().getFirst().testEntryId());
        assertEquals(0, countInstructions(headerBlock.getInstructions(), CallMethodInsn.class)
                + countInstructions(headerBlock.getInstructions(), CallGlobalInsn.class));
        assertEquals(0, countInstructions(firstTest.getInstructions(), CallMethodInsn.class)
                + countInstructions(firstTest.getInstructions(), CallGlobalInsn.class));
        assertFalse(allInstructions(pingContext.targetFunction()).stream()
                .filter(BinaryOpInsn.class::isInstance)
                .map(typedInstruction -> (BinaryOpInsn<Lir>) typedInstruction)
                .anyMatch(insn -> insn.op() == GodotOperator.OR));
    }

    @Test
    void runLowersArrayDestructureIntoSizeGateAndIndexedFetch() throws Exception {
        var prepared = prepareContext(
                "body_insn_match_array.gd",
                """
                        class_name BodyInsnMatchArray
                        extends RefCounted
                        
                        func ping(value) -> int:
                            match value:
                                [1, var x]:
                                    return x
                                _:
                                    return 0
                        """,
                Map.of("BodyInsnMatchArray", "RuntimeBodyInsnMatchArray"),
                true
        );
        var pingContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnMatchArray",
                "ping"
        );
        new FrontendLoweringBodyInsnPass().run(prepared.context());
        var function = pingContext.targetFunction();
        var instructions = allInstructions(function);
        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                // typeof gate + one unpack into the static Array slot.
                () -> assertTrue(countInstructions(instructions, GetVariantTypeInsn.class) >= 1),
                () -> assertTrue(instructions.stream()
                        .filter(UnpackVariantInsn.class::isInstance)
                        .map(typedInstruction -> (UnpackVariantInsn<Lir>) typedInstruction)
                        .map(LirInstructionOps::resultId)
                        .filter(Objects::nonNull)
                        .map(function::getVariableById)
                        .anyMatch(variable -> variable != null && variable.type().getTypeName().equals("Array"))),
                // Length gate: size() == 2.
                () -> assertTrue(instructions.stream()
                        .filter(CallMethodInsn.class::isInstance)
                        .map(typedInstruction -> (CallMethodInsn<Lir>) typedInstruction)
                        .anyMatch(insn -> insn.methodName().equals("size"))),
                () -> assertTrue(instructions.stream()
                        .filter(BinaryOpInsn.class::isInstance)
                        .map(typedInstruction -> (BinaryOpInsn<Lir>) typedInstruction)
                        .anyMatch(insn -> insn.op() == GodotOperator.EQUAL)),
                // Two element fetches and the nested bind commit.
                () -> assertEquals(2, countInstructions(instructions, VariantGetIndexedInsn.class)),
                () -> assertEquals(GdVariantType.VARIANT, requireVariableType(function, "x")),
                () -> assertTrue(assignSourcesByTarget(instructions).containsKey("x"))
        );
    }

    @Test
    void runLowersOpenEndedArrayLengthGateWithGreaterEqual() throws Exception {
        var prepared = prepareContext(
                "body_insn_match_array_rest.gd",
                """
                        class_name BodyInsnMatchArrayRest
                        extends RefCounted
                        
                        func ping(value) -> int:
                            match value:
                                [1, ..]:
                                    return 1
                                _:
                                    return 0
                        """,
                Map.of("BodyInsnMatchArrayRest", "RuntimeBodyInsnMatchArrayRest"),
                true
        );
        var pingContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnMatchArrayRest",
                "ping"
        );
        new FrontendLoweringBodyInsnPass().run(prepared.context());
        var instructions = allInstructions(pingContext.targetFunction());
        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertTrue(instructions.stream()
                        .filter(BinaryOpInsn.class::isInstance)
                        .map(typedInstruction -> (BinaryOpInsn<Lir>) typedInstruction)
                        .anyMatch(insn -> insn.op() == GodotOperator.GREATER_EQUAL)),
                () -> assertEquals(1, countInstructions(instructions, VariantGetIndexedInsn.class))
        );
    }

    @Test
    void runLowersPublishedDictionaryKeyFactsIntoLiteralOperandsForHasAndFetch() throws Exception {
        var module = parseModule(
                List.of(new SourceFixture("body_insn_folded_match_keys.gd", """
                        class_name BodyInsnFoldedMatchKeys
                        extends RefCounted
                        
                        func ping(value: Dictionary) -> int:
                            match value:
                                {1 + 2, null: _, &'active': _, ^'Node/Child': var found, ..}:
                                    return 1
                                _:
                                    return 0
                        """)),
                Map.of("BodyInsnFoldedMatchKeys", "RuntimeBodyInsnFoldedMatchKeys")
        );
        var function = assertInstanceOf(FunctionDeclaration.class, module.units().getFirst().ast().statements().getLast());
        var match = assertInstanceOf(MatchStatement.class, function.body().statements().getFirst());
        var dictionary = assertInstanceOf(DictionaryExpression.class, match.sections().getFirst().patterns().getFirst());
        var foldedKeys = List.of(
                new GdConstantValue.IntValue(3),
                new GdConstantValue.NullValue(),
                new GdConstantValue.StringNameValue("active"),
                new GdConstantValue.NodePathValue("Node/Child")
        );
        assertEquals(foldedKeys.size(), dictionary.entries().size());
        var suiteResolver = new FrontendSuiteResolver() {
            @Override
            public void resolve(
                    @NotNull FrontendInterfaceSurface interfaceSurface,
                    @NotNull ClassRegistry classRegistry,
                    @NotNull FrontendAnalysisData analysisData,
                    @NotNull DiagnosticManager diagnosticManager
            ) {
                super.resolve(interfaceSurface, classRegistry, analysisData, diagnosticManager);
                for (var index = 0; index < foldedKeys.size(); index++) {
                    analysisData.constantFacts().put(
                            dictionary.entries().get(index).key(), new Evaluation.Resolved(foldedKeys.get(index))
                    );
                }
            }
        };
        var diagnostics = new DiagnosticManager();
        var context = new FrontendLoweringContext(module, new ClassRegistry(ExtensionApiLoader.loadDefault()), diagnostics);
        new FrontendLoweringAnalysisPass(new FrontendSemanticAnalyzer(new FrontendInterfacePhase(), suiteResolver)).run(context);
        assertFalse(diagnostics.hasErrors(), () -> diagnostics.snapshot().toString());
        new FrontendLoweringClassSkeletonPass().run(context);
        new FrontendLoweringFunctionPreparationPass().run(context);
        new FrontendLoweringBuildCfgPass().run(context);
        new FrontendLoweringBodyInsnPass().run(context);

        var ping = requireContext(
                context.requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnFoldedMatchKeys",
                "ping"
        ).targetFunction();
        var instructions = allInstructions(ping);
        var calls = instructions.stream()
                .filter(CallMethodInsn.class::isInstance)
                .map(typedInstruction -> (CallMethodInsn<Lir>) typedInstruction)
                .filter(call -> call.methodName().equals("has"))
                .toList();
        var packedSourceByTarget = instructions.stream()
                .filter(PackVariantInsn.class::isInstance)
                .map(typedInstruction -> (PackVariantInsn<Lir>) typedInstruction)
                .collect(Collectors.toMap(LirInstructionOps::resultId, typedInstruction -> LirSlot.useId(typedInstruction.value())));
        var emittedKeys = new LinkedHashSet<GdConstantValue>();
        for (var call : calls) {
            var argument = assertInstanceOf(LirSlot.class, call.args().getFirst());
            var source = packedSourceByTarget.get(argument.id());
            assertNotNull(source);
            var literal = instructions.stream().filter(insn -> source.equals(LirInstructionOps.resultId(insn))).findFirst().orElseThrow();
            emittedKeys.add(switch (literal) {
                case LiteralIntInsn<Lir> value -> new GdConstantValue.IntValue(value.value());
                case LiteralNilInsn<Lir> _ -> new GdConstantValue.NullValue();
                case LiteralStringNameInsn<Lir> value -> new GdConstantValue.StringNameValue(value.value());
                case LiteralNodePathInsn<Lir> value -> new GdConstantValue.NodePathValue(value.value());
                default -> fail("Expected a literal for dictionary key but found " + literal);
            });
        }
        var fetches = instructions.stream()
                .filter(VariantGetKeyedInsn.class::isInstance)
                .map(typedInstruction -> (VariantGetKeyedInsn<Lir>) typedInstruction)
                .toList();
        var nodePathLiteral = instructions.stream()
                .filter(LiteralNodePathInsn.class::isInstance)
                .map(typedInstruction -> (LiteralNodePathInsn<Lir>) typedInstruction)
                .findFirst()
                .orElseThrow();
        assertAll(
                () -> assertEquals(foldedKeys.size(), calls.size()),
                () -> assertEquals(Set.copyOf(foldedKeys), emittedKeys),
                () -> assertEquals(1, fetches.size()),
                () -> assertEquals(LirInstructionOps.resultId(nodePathLiteral), packedSourceByTarget.get(LirSlot.useId(fetches.getFirst().key()))),
                () -> assertEquals(1, countInstructions(instructions, BinaryOpInsn.class), "Only the length check needs a binary op")
        );
    }

    @ParameterizedTest
    @ValueSource(strings = {"&'hero\\tname'", "&\"\"\"hero\\tname\"\"\""})
    void runLowersSourceStringNameQuoteFormsToDecodedLiteral(String sourceLiteral) throws Exception {
        var ping = lowerSourcePingFunction("body_insn_source_string_name.gd", "BodyInsnSourceStringName", """
                class_name BodyInsnSourceStringName
                extends RefCounted

                func ping() -> StringName:
                    return %s
                """.formatted(sourceLiteral));
        var function = ping.targetFunction();
        var literal = requireOnlyInstruction(function, LiteralStringNameInsn.class, typedInstruction -> (LiteralStringNameInsn<Lir>) typedInstruction);
        var resultId = LirInstructionOps.resultId(literal);
        assertNotNull(resultId);
        assertAll(
                () -> assertEquals("hero\tname", literal.value()),
                () -> assertEquals(GdStringNameType.STRING_NAME, requireVariableType(function, resultId)),
                () -> assertEquals(resultId, LirSlot.useId(requireOnlyReturnInsn(function).returnValue()))
        );
    }

    @ParameterizedTest
    @ValueSource(strings = {"^'Node/Child'", "^\"\"\"Node/Child\"\"\""})
    void runLowersSourceNodePathQuoteFormsToDecodedLiteral(String sourceLiteral) throws Exception {
        var ping = lowerSourcePingFunction("body_insn_source_node_path.gd", "BodyInsnSourceNodePath", """
                class_name BodyInsnSourceNodePath
                extends RefCounted

                func ping() -> NodePath:
                    return %s
                """.formatted(sourceLiteral));
        var function = ping.targetFunction();
        var literal = requireOnlyInstruction(function, LiteralNodePathInsn.class, typedInstruction -> (LiteralNodePathInsn<Lir>) typedInstruction);
        var resultId = LirInstructionOps.resultId(literal);
        assertNotNull(resultId);
        assertAll(
                () -> assertEquals("Node/Child", literal.value()),
                () -> assertEquals(GdNodePathType.NODE_PATH, requireVariableType(function, resultId)),
                () -> assertEquals(resultId, LirSlot.useId(requireOnlyReturnInsn(function).returnValue()))
        );
    }

    @Test
    void runLowersSourceFoldedDictionaryKeysWithoutRuntimeRecomputation() throws Exception {
        var ping = lowerSourcePingFunction("body_insn_source_folded_keys.gd", "BodyInsnSourceFoldedKeys", """
                class_name BodyInsnSourceFoldedKeys
                extends RefCounted

                func ping(value):
                    match value:
                        {1 + 2, null: _, &"ok": _, ^'Node/Child': var captured, Side.SIDE_LEFT + 1: _, Vector2.AXIS_X + 2: _, (&"a" if true else &"b"): _, -9223372036854775808: _, ..}:
                            return captured
                        _:
                            return null
                """);
        var expectedKeys = List.of(
                new GdConstantValue.IntValue(3),
                new GdConstantValue.NullValue(),
                new GdConstantValue.StringNameValue("ok"),
                new GdConstantValue.NodePathValue("Node/Child"),
                new GdConstantValue.IntValue(1),
                new GdConstantValue.IntValue(2),
                new GdConstantValue.StringNameValue("a"),
                new GdConstantValue.IntValue(Long.MIN_VALUE)
        );
        var declaration = assertInstanceOf(FunctionDeclaration.class, ping.sourceOwner());
        var match = assertInstanceOf(MatchStatement.class, declaration.body().statements().getFirst());
        var dictionary = assertInstanceOf(DictionaryExpression.class, match.sections().getFirst().patterns().getFirst());
        var constants = ping.requireFrontendCfgGraph().nodes().values().stream()
                .filter(FrontendCfgGraph.SequenceNode.class::isInstance)
                .map(FrontendCfgGraph.SequenceNode.class::cast)
                .flatMap(sequence -> sequence.items().stream())
                .filter(ConstantValueItem.class::isInstance)
                .map(ConstantValueItem.class::cast)
                .toList();
        var function = ping.targetFunction();
        var instructions = allInstructions(function);
        var packedSourceByTarget = instructions.stream()
                .filter(PackVariantInsn.class::isInstance)
                .map(typedInstruction -> (PackVariantInsn<Lir>) typedInstruction)
                .collect(Collectors.toMap(LirInstructionOps::resultId, typedInstruction -> LirSlot.useId(typedInstruction.value())));
        var hasCalls = matchContainerCalls(instructions, "has");
        var hasByLiteralId = new LinkedHashMap<String, CallMethodInsn<Lir>>();
        for (var has : hasCalls) {
            assertEquals(1, has.args().size());
            var argument = assertInstanceOf(LirSlot.class, has.args().getFirst());
            var literalId = packedSourceByTarget.get(argument.id());
            assertNotNull(literalId, "The has key must be packed from a literal");
            assertNull(hasByLiteralId.put(literalId, has), "Each dictionary key literal is used by one has call");
        }
        var fetch = requireOnlyInstruction(function, VariantGetKeyedInsn.class, typedInstruction -> (VariantGetKeyedInsn<Lir>) typedInstruction);
        assertEquals(expectedKeys.size(), dictionary.entries().size());
        assertEquals(expectedKeys.size(), constants.size());
        assertEquals(expectedKeys.size(), hasCalls.size());
        for (var index = 0; index < expectedKeys.size(); index++) {
            var entry = dictionary.entries().get(index);
            var expected = expectedKeys.get(index);
            var constant = constants.stream().filter(item -> item.anchor() == entry.key()).findFirst().orElseThrow();
            var literalId = FrontendBodyLoweringSupport.cfgTempSlotId(constant.resultValueId());
            var literal = instructions.stream().filter(insn -> literalId.equals(LirInstructionOps.resultId(insn))).findFirst().orElseThrow();
            var emitted = switch (literal) {
                case LiteralIntInsn<Lir> value -> new GdConstantValue.IntValue(value.value());
                case LiteralNilInsn<Lir> _ -> new GdConstantValue.NullValue();
                case LiteralStringNameInsn<Lir> value -> new GdConstantValue.StringNameValue(value.value());
                case LiteralNodePathInsn<Lir> value -> new GdConstantValue.NodePathValue(value.value());
                default -> fail("Expected a literal for dictionary key but found " + literal);
            };
            assertEquals(expected, emitted, "Dictionary entry " + index);
            var has = hasByLiteralId.get(literalId);
            assertNotNull(has, "One has call must consume dictionary entry " + index);
            if (expected instanceof GdConstantValue.NodePathValue) {
                assertEquals(literalId, packedSourceByTarget.get(LirSlot.useId(fetch.key())));
                assertEquals(LirSlot.useId(has.object()), LirSlot.useId(fetch.keyedVariant()));
            }
        }
        var typeOf = requireOnlyInstruction(function, GetVariantTypeInsn.class, typedInstruction -> (GetVariantTypeInsn<Lir>) typedInstruction);
        var sizes = matchContainerCalls(instructions, "size");
        assertEquals(1, sizes.size());
        var size = sizes.getFirst();
        var binaries = instructions.stream().filter(BinaryOpInsn.class::isInstance).map(typedInstruction -> (BinaryOpInsn<Lir>) typedInstruction).toList();
        assertEquals(2, binaries.size(), "Only the dictionary family and length gates need binary ops");
        var familyGate = binaries.stream().filter(insn -> insn.op() == GodotOperator.EQUAL).findFirst().orElseThrow();
        var lengthGate = binaries.stream().filter(insn -> insn.op() == GodotOperator.GREATER_EQUAL).findFirst().orElseThrow();
        var familyLiteral = assertLirType(LiteralIntInsn.class, instructions.stream()
                .filter(insn -> LirSlot.useId(familyGate.right()).equals(LirInstructionOps.resultId(insn))).findFirst().orElseThrow(), typedInstruction -> (LiteralIntInsn<Lir>) typedInstruction);
        var lengthLiteral = assertLirType(LiteralIntInsn.class, instructions.stream()
                .filter(insn -> LirSlot.useId(lengthGate.right()).equals(LirInstructionOps.resultId(insn))).findFirst().orElseThrow(), typedInstruction -> (LiteralIntInsn<Lir>) typedInstruction);
        var assignSources = assignSourcesByTarget(instructions);
        assertAll(
                () -> assertEquals("value", assignSources.get(LirSlot.useId(typeOf.variant()))),
                () -> assertEquals(LirInstructionOps.resultId(typeOf), LirSlot.useId(familyGate.left())),
                () -> assertEquals(GdExtensionTypeEnum.DICTIONARY.ordinal(), familyLiteral.value()),
                () -> assertTrue(size.args().isEmpty()),
                () -> assertEquals(LirSlot.useId(fetch.keyedVariant()), LirSlot.useId(size.object())),
                () -> assertTrue(hasCalls.stream().allMatch(has -> LirSlot.useId(has.object()).equals(LirSlot.useId(size.object())))),
                () -> assertEquals(LirInstructionOps.resultId(size), LirSlot.useId(lengthGate.left())),
                () -> assertEquals(8, lengthLiteral.value()),
                () -> assertEquals(0, countInstructions(instructions, UnaryOpInsn.class)),
                () -> assertEquals(0, countInstructions(instructions, VariantGetIndexedInsn.class)),
                () -> assertEquals(LirInstructionOps.resultId(fetch), assignSources.get("captured"))
        );
    }

    @Test
    void runLowersSourceDictionaryPatternIntoHasGateAndKeyedFetch() throws Exception {
        var ping = lowerSourcePingFunction("body_insn_source_match_dict.gd", "BodyInsnSourceMatchDict", """
                class_name BodyInsnSourceMatchDict
                extends RefCounted
                func ping(value) -> int:
                    match value:
                        {"k": var v}:
                            return v
                        _:
                            return 0
                """);
        var declaration = assertInstanceOf(FunctionDeclaration.class, ping.sourceOwner());
        var match = assertInstanceOf(MatchStatement.class, declaration.body().statements().getFirst());
        var dictionary = assertInstanceOf(DictionaryExpression.class, match.sections().getFirst().patterns().getFirst());
        assertSourceDictionaryKey(ping, dictionary);

        var function = ping.targetFunction();
        var instructions = allInstructions(function);
        var hasCalls = matchContainerCalls(instructions, "has");
        assertEquals(1, hasCalls.size());
        var has = hasCalls.getFirst();
        assertEquals(1, has.args().size());
        var hasKey = assertInstanceOf(LirSlot.class, has.args().getFirst());
        var key = requireOnlyInstruction(function, LiteralStringInsn.class, typedInstruction -> (LiteralStringInsn<Lir>) typedInstruction);
        var fetch = requireOnlyInstruction(function, VariantGetKeyedInsn.class, typedInstruction -> (VariantGetKeyedInsn<Lir>) typedInstruction);
        var packedSourceByTarget = instructions.stream()
                .filter(PackVariantInsn.class::isInstance)
                .map(typedInstruction -> (PackVariantInsn<Lir>) typedInstruction)
                .collect(Collectors.toMap(LirInstructionOps::resultId, typedInstruction -> LirSlot.useId(typedInstruction.value())));

        var blocks = StreamSupport.stream(function.spliterator(), false).toList();
        var hasBlock = blocks.stream()
                .filter(block -> block.getNonTerminatorInstructions().contains(has))
                .findFirst().orElseThrow();
        var hasResultId = LirInstructionOps.resultId(has);
        assertNotNull(hasResultId);
        var branchBlock = blocks.stream()
                .filter(block -> block.getTerminator() instanceof GoIfInsn<Lir> test && hasResultId.equals(LirSlot.useId(test.condition())))
                .findFirst().orElseThrow();
        var branch = assertLirType(GoIfInsn.class, branchBlock.getTerminator(), typedInstruction -> (GoIfInsn<Lir>) typedInstruction);
        var fetchBlock = blocks.stream()
                .filter(block -> block.getNonTerminatorInstructions().contains(fetch))
                .findFirst().orElseThrow();
        var region = assertInstanceOf(FrontendMatchRegion.class, ping.requireFrontendCfgRegion(match));
        assertAll(
                () -> assertEquals(1, matchContainerCalls(instructions, "size").size()),
                () -> assertEquals(0, countInstructions(instructions, VariantGetIndexedInsn.class)),
                () -> assertEquals("k", key.value()),
                () -> assertEquals(LirInstructionOps.resultId(key), packedSourceByTarget.get(hasKey.id())),
                () -> assertEquals(LirInstructionOps.resultId(key), packedSourceByTarget.get(LirSlot.useId(fetch.key()))),
                () -> assertEquals(LirSlot.useId(has.object()), LirSlot.useId(fetch.keyedVariant())),
                () -> assertTrue(canReachBlock(function, hasBlock.id(), branchBlock.id()), "The has result reaches its branch"),
                () -> assertTrue(canReachBlock(function, LirEdge.labelOf(branch.yes()), fetchBlock.id()), "A hit reaches the keyed fetch"),
                () -> assertFalse(canReachBlock(function, LirEdge.labelOf(branch.no()), fetchBlock.id()), "A miss bypasses the keyed fetch"),
                () -> assertTrue(canReachBlock(function, LirEdge.labelOf(branch.no()), region.sections().getLast().testEntryId())),
                () -> assertEquals(GdVariantType.VARIANT, requireVariableType(function, "v")),
                () -> assertEquals(LirInstructionOps.resultId(fetch), assignSourcesByTarget(instructions).get("v"))
        );
    }

    @Test
    void runLowersSourceNestedDictionaryPatternWithBothFetchKinds() throws Exception {
        var ping = lowerSourcePingFunction("body_insn_source_match_nested.gd", "BodyInsnSourceMatchNested", """
                class_name BodyInsnSourceMatchNested
                extends RefCounted
                func ping(value) -> int:
                    match value:
                        [{"k": var x}]:
                            return x
                        _:
                            return 0
                """);
        var declaration = assertInstanceOf(FunctionDeclaration.class, ping.sourceOwner());
        var match = assertInstanceOf(MatchStatement.class, declaration.body().statements().getFirst());
        var array = assertInstanceOf(ArrayExpression.class, match.sections().getFirst().patterns().getFirst());
        var dictionary = assertInstanceOf(DictionaryExpression.class, array.elements().getFirst());
        assertSourceDictionaryKey(ping, dictionary);

        var function = ping.targetFunction();
        var instructions = allInstructions(function);
        var indexedFetch = requireOnlyInstruction(function, VariantGetIndexedInsn.class, typedInstruction -> (VariantGetIndexedInsn<Lir>) typedInstruction);
        var keyedFetch = requireOnlyInstruction(function, VariantGetKeyedInsn.class, typedInstruction -> (VariantGetKeyedInsn<Lir>) typedInstruction);
        var hasCalls = matchContainerCalls(instructions, "has");
        assertEquals(1, hasCalls.size());
        var has = hasCalls.getFirst();
        var assignSources = assignSourcesByTarget(instructions);
        var dictUnpackResult = assignSources.get(LirSlot.useId(has.object()));
        assertNotNull(dictUnpackResult, "The dictionary receiver must come from container materialization");
        var dictUnpack = instructions.stream()
                .filter(UnpackVariantInsn.class::isInstance)
                .map(typedInstruction -> (UnpackVariantInsn<Lir>) typedInstruction)
                .filter(insn -> dictUnpackResult.equals(LirInstructionOps.resultId(insn)))
                .findFirst().orElseThrow();
        var arrayIndex = instructions.stream()
                .filter(LiteralIntInsn.class::isInstance)
                .map(typedInstruction -> (LiteralIntInsn<Lir>) typedInstruction)
                .filter(insn -> LirSlot.useId(indexedFetch.index()).equals(LirInstructionOps.resultId(insn)))
                .findFirst().orElseThrow();
        var sizeCalls = matchContainerCalls(instructions, "size");
        assertAll(
                () -> assertEquals(2, sizeCalls.size()),
                () -> assertEquals(Set.of(LirSlot.useId(indexedFetch.variant()), LirSlot.useId(has.object())),
                        sizeCalls.stream().map(typedInstruction -> LirSlot.useId(typedInstruction.object())).collect(Collectors.toSet())),
                () -> assertEquals(0L, arrayIndex.value()),
                () -> assertEquals(LirInstructionOps.resultId(indexedFetch), LirSlot.useId(dictUnpack.variant())),
                () -> assertEquals(LirSlot.useId(has.object()), LirSlot.useId(keyedFetch.keyedVariant())),
                () -> assertEquals(LirInstructionOps.resultId(keyedFetch), assignSources.get("x"))
        );
    }

    @Test
    void runLowersStaticallyTypedArraySubjectWithoutTypeofGate() throws Exception {
        var prepared = prepareContext(
                "body_insn_match_typed_array.gd",
                """
                        class_name BodyInsnMatchTypedArray
                        extends RefCounted
                        
                        func ping(value: Array) -> int:
                            match value:
                                [1]:
                                    return 1
                                _:
                                    return 0
                        """,
                Map.of("BodyInsnMatchTypedArray", "RuntimeBodyInsnMatchTypedArray"),
                true
        );
        var pingContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnMatchTypedArray",
                "ping"
        );
        new FrontendLoweringBodyInsnPass().run(prepared.context());
        var instructions = allInstructions(pingContext.targetFunction());
        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                // The static Array subject skips its own typeof gate; the single remaining
                // get_variant_type belongs to the literal sub-test running on the fetched Variant
                // element temp.
                () -> assertEquals(1, countInstructions(instructions, GetVariantTypeInsn.class)),
                () -> assertTrue(instructions.stream()
                        .filter(CallMethodInsn.class::isInstance)
                        .map(typedInstruction -> (CallMethodInsn<Lir>) typedInstruction)
                        .anyMatch(insn -> insn.methodName().equals("size"))),
                () -> assertEquals(1, countInstructions(instructions, VariantGetIndexedInsn.class)),
                () -> assertEquals(0, countInstructions(instructions, UnpackVariantInsn.class))
        );
    }

    @Test
    void runFoldsArrayPatternWithIntSubjectWithoutDestructureInstructions() throws Exception {
        var prepared = prepareContext(
                "body_insn_match_array_fold.gd",
                """
                        class_name BodyInsnMatchArrayFold
                        extends RefCounted
                        
                        func ping(value: int) -> int:
                            match value:
                                [1, var x]:
                                    return x
                                _:
                                    return 0
                        """,
                Map.of("BodyInsnMatchArrayFold", "RuntimeBodyInsnMatchArrayFold"),
                true
        );
        var pingContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnMatchArrayFold",
                "ping"
        );
        new FrontendLoweringBodyInsnPass().run(prepared.context());
        var instructions = allInstructions(pingContext.targetFunction());
        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertEquals(0, countInstructions(instructions, VariantGetIndexedInsn.class)),
                () -> assertFalse(instructions.stream()
                        .filter(CallMethodInsn.class::isInstance)
                        .map(typedInstruction -> (CallMethodInsn<Lir>) typedInstruction)
                        .anyMatch(insn -> insn.methodName().equals("size"))),
                // The folded section keeps its pre-allocated bind slot so the still-built but
                // unreachable body (`return x`) reads a declared variable.
                () -> assertEquals(
                        GdVariantType.VARIANT,
                        requireVariableType(pingContext.targetFunction(), "x")
                )
        );
    }

    @Test
    void runWidensSharedBindSlotToVariantAcrossSectionsWithDivergentExposedTypes() throws Exception {
        var prepared = prepareContext(
                "body_insn_match_bind_name_collision.gd",
                """
                        class_name BodyInsnMatchBindNameCollision
                        extends RefCounted
                        
                        func ping(value: Array) -> Variant:
                            match value:
                                [var bound]:
                                    return bound
                                var bound:
                                    return bound
                        """,
                Map.of("BodyInsnMatchBindNameCollision", "RuntimeBodyInsnMatchBindNameCollision"),
                true
        );
        var pingContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnMatchBindNameCollision",
                "ping"
        );
        new FrontendLoweringBodyInsnPass().run(prepared.context());
        var instructions = allInstructions(pingContext.targetFunction());
        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                // The nested destructuring bind is Variant while the top-level bind refines to the
                // static Array subject type; both sections legally bind the same source name in
                // their own scopes, so the shared function variable widens to Variant and the
                // top-level commit packs the Array subject into it.
                () -> assertEquals(
                        GdVariantType.VARIANT,
                        requireVariableType(pingContext.targetFunction(), "bound")
                ),
                () -> assertEquals(1, countInstructions(instructions, PackVariantInsn.class), () ->
                        instructions.stream()
                                .filter(PackVariantInsn.class::isInstance)
                                .map(Object::toString)
                                .collect(Collectors.joining("\n")))
        );
    }

    @Test
    void runLowersCastAlongsideOtherExpressionsInUnifiedPass() throws Exception {
        // Shared analyze path via prepareContext helper would use analyzeForCompile and hit the gate;
        // run the same shared-semantic harness used by FrontendCastInsnLoweringTest-style coverage.
        var diagnostics = new DiagnosticManager();
        var unit = new GdScriptParserService().parseUnit(
                Path.of("tmp", "body_insn_cast_integration.gd"),
                """
                        class_name BodyInsnCastIntegration
                        extends Node
                        
                        func probe(value: int) -> float:
                            var converted := value as float
                            var count := 1
                            count += 1
                            return converted
                        """,
                diagnostics
        );
        assertTrue(diagnostics.isEmpty(), () -> "Unexpected parse diagnostics: " + diagnostics.snapshot());
        var classRegistry = new ClassRegistry(ExtensionApiLoader.loadDefault());
        var module = new FrontendModule(
                "test_module",
                List.of(unit),
                Map.of("BodyInsnCastIntegration", "RuntimeBodyInsnCastIntegration")
        );
        var analysisData = new FrontendSemanticAnalyzer().analyze(module, classRegistry, diagnostics);
        assertFalse(diagnostics.hasErrors(), () -> "Unexpected semantic errors: " + diagnostics.snapshot());

        var context = new FrontendLoweringContext(module, classRegistry, diagnostics);
        context.publishAnalysisData(analysisData);
        new FrontendLoweringClassSkeletonPass().run(context);
        new FrontendLoweringFunctionPreparationPass().run(context);
        new FrontendLoweringBuildCfgPass().run(context);
        var probeContext = requireContext(
                context.requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnCastIntegration",
                "probe"
        );

        new FrontendLoweringBodyInsnPass().run(context);

        var function = probeContext.targetFunction();
        var instructions = allInstructions(function);
        var cast = requireOnlyInstruction(function, BuiltinCastInsn.class, typedInstruction -> (BuiltinCastInsn<Lir>) typedInstruction);
        var binaryOp = requireOnlyInstruction(function, BinaryOpInsn.class, typedInstruction -> (BinaryOpInsn<Lir>) typedInstruction);

        assertAll(
                () -> assertFalse(diagnostics.hasErrors()),
                () -> assertEquals("float", cast.targetTypeName()),
                () -> assertEquals(GodotOperator.ADD, binaryOp.op()),
                () -> assertEquals(1, countInstructions(instructions, BuiltinCastInsn.class)),
                () -> assertEquals(1, countInstructions(instructions, BinaryOpInsn.class))
        );
    }

    @Test
    void runLowersTypeTestAlongsideOtherExpressionsInUnifiedPass() throws Exception {
        var prepared = prepareContext(
                "body_insn_type_test_integration.gd",
                """
                        class_name BodyInsnTypeTestIntegration
                        extends Node
                        
                        func probe(value) -> bool:
                            var flag := value is Node
                            var count := 1
                            count += 1
                            return flag
                        """,
                Map.of("BodyInsnTypeTestIntegration", "RuntimeBodyInsnTypeTestIntegration"),
                true
        );
        var probeContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnTypeTestIntegration",
                "probe"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var function = probeContext.targetFunction();
        var instructions = allInstructions(function);
        var isInstanceOf = requireOnlyInstruction(function, IsInstanceOfInsn.class, typedInstruction -> (IsInstanceOfInsn<Lir>) typedInstruction);
        var binaryOp = requireOnlyInstruction(function, BinaryOpInsn.class, typedInstruction -> (BinaryOpInsn<Lir>) typedInstruction);

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertEquals("Node", isInstanceOf.typeName()),
                () -> assertEquals(GodotOperator.ADD, binaryOp.op()),
                () -> assertEquals(1, countInstructions(instructions, IsInstanceOfInsn.class)),
                () -> assertEquals(1, countInstructions(instructions, BinaryOpInsn.class))
        );
    }

    @Test
    void runLowersIsNotWithUnaryNotInUnifiedPass() throws Exception {
        var prepared = prepareContext(
                "body_insn_type_test_negated.gd",
                """
                        class_name BodyInsnTypeTestNegated
                        extends Node
                        
                        func probe(value) -> bool:
                            return value is not int
                        """,
                Map.of("BodyInsnTypeTestNegated", "RuntimeBodyInsnTypeTestNegated"),
                true
        );
        var probeContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnTypeTestNegated",
                "probe"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var function = probeContext.targetFunction();
        var isInstanceOf = requireOnlyInstruction(function, IsInstanceOfInsn.class, typedInstruction -> (IsInstanceOfInsn<Lir>) typedInstruction);
        var notInsn = requireOnlyInstruction(function, UnaryOpInsn.class, typedInstruction -> (UnaryOpInsn<Lir>) typedInstruction);

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertEquals("int", isInstanceOf.typeName()),
                () -> assertEquals(GodotOperator.NOT, notInsn.op()),
                () -> assertEquals(LirInstructionOps.resultId(isInstanceOf), LirSlot.useId(notInsn.operand()))
        );
    }

    @Test
    void runLowersNotInAsInPlusUnaryNotForTypedOperands() throws Exception {
        var prepared = prepareContext(
                "body_insn_not_in_membership_typed.gd",
                """
                        class_name BodyInsnNotInMembershipTyped
                        extends Node
                        
                        func probe(ints_a: Array[int]) -> bool:
                            return 1 not in ints_a
                        """,
                Map.of("BodyInsnNotInMembershipTyped", "RuntimeBodyInsnNotInMembershipTyped"),
                true
        );
        var probeContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnNotInMembershipTyped",
                "probe"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var function = probeContext.targetFunction();
        var inInsn = requireOnlyInstruction(function, BinaryOpInsn.class, typedInstruction -> (BinaryOpInsn<Lir>) typedInstruction);
        var notInsn = requireOnlyInstruction(function, UnaryOpInsn.class, typedInstruction -> (UnaryOpInsn<Lir>) typedInstruction);

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertEquals(GodotOperator.IN, inInsn.op()),
                () -> assertTrue(LirInstructionOps.resultId(inInsn).startsWith("cfg_writable_not_in_positive_")),
                () -> assertEquals(GdBoolType.BOOL, requireVariableType(function, LirInstructionOps.resultId(inInsn))),
                () -> assertEquals(GodotOperator.NOT, notInsn.op()),
                () -> assertEquals(LirInstructionOps.resultId(inInsn), LirSlot.useId(notInsn.operand())),
                () -> assertEquals(GdBoolType.BOOL, requireVariableType(function, LirInstructionOps.resultId(notInsn))),
                // The negated value is the published expression result consumed by the return.
                () -> assertEquals(LirInstructionOps.resultId(notInsn), LirSlot.useId(requireOnlyReturnInsn(function).returnValue()))
        );
    }

    @Test
    void runLowersNotInAsInPlusUnaryNotForDynamicOperands() throws Exception {
        var prepared = prepareContext(
                "body_insn_not_in_membership_dynamic.gd",
                """
                        class_name BodyInsnNotInMembershipDynamic
                        extends Node
                        
                        func probe(dynamic_value, ints_a: Array[int]) -> bool:
                            return dynamic_value not in ints_a
                        """,
                Map.of("BodyInsnNotInMembershipDynamic", "RuntimeBodyInsnNotInMembershipDynamic"),
                true
        );
        var probeContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnNotInMembershipDynamic",
                "probe"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var function = probeContext.targetFunction();
        var inInsn = requireOnlyInstruction(function, BinaryOpInsn.class, typedInstruction -> (BinaryOpInsn<Lir>) typedInstruction);
        var notInsn = requireOnlyInstruction(function, UnaryOpInsn.class, typedInstruction -> (UnaryOpInsn<Lir>) typedInstruction);

        // Runtime-open operands keep the same composite shape; the intermediate slot stays `bool`
        // because the backend evaluates `IN` over Variant operands and unpacks the bool result.
        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertEquals(GodotOperator.IN, inInsn.op()),
                () -> assertTrue(LirInstructionOps.resultId(inInsn).startsWith("cfg_writable_not_in_positive_")),
                () -> assertEquals(GdBoolType.BOOL, requireVariableType(function, LirInstructionOps.resultId(inInsn))),
                () -> assertEquals(GodotOperator.NOT, notInsn.op()),
                () -> assertEquals(LirInstructionOps.resultId(inInsn), LirSlot.useId(notInsn.operand())),
                () -> assertEquals(GdBoolType.BOOL, requireVariableType(function, LirInstructionOps.resultId(notInsn))),
                () -> assertEquals(LirInstructionOps.resultId(notInsn), LirSlot.useId(requireOnlyReturnInsn(function).returnValue()))
        );
    }

    @Test
    void runLowersNotInConditionThroughValueThenBranch() throws Exception {
        var prepared = prepareContext(
                "body_insn_not_in_condition.gd",
                """
                        class_name BodyInsnNotInCondition
                        extends Node
                        
                        func probe(ints_a: Array[int]) -> int:
                            if 1 not in ints_a:
                                return 1
                            return 0
                        """,
                Map.of("BodyInsnNotInCondition", "RuntimeBodyInsnNotInCondition"),
                true
        );
        var probeContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnNotInCondition",
                "probe"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var function = probeContext.targetFunction();
        var instructions = allInstructions(function);
        var inInsn = requireOnlyInstruction(function, BinaryOpInsn.class, typedInstruction -> (BinaryOpInsn<Lir>) typedInstruction);
        var notInsn = requireOnlyInstruction(function, UnaryOpInsn.class, typedInstruction -> (UnaryOpInsn<Lir>) typedInstruction);
        var branch = requireOnlyInstruction(function, GoIfInsn.class, typedInstruction -> (GoIfInsn<Lir>) typedInstruction);

        // Condition context does not flip branches: the expression is evaluated as a value first
        // (`IN` strictly before `NOT`), and the branch tests the published (already negated) bool
        // result with the original true/false targets (then: `return 1`, else: `return 0`).
        var thenBlock = requireBlock(function, LirEdge.labelOf(branch.yes()));
        var elseBlock = requireBlock(function, LirEdge.labelOf(branch.no()));
        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertEquals(GodotOperator.IN, inInsn.op()),
                () -> assertEquals(GodotOperator.NOT, notInsn.op()),
                () -> assertEquals(LirInstructionOps.resultId(inInsn), LirSlot.useId(notInsn.operand())),
                () -> assertTrue(
                        instructions.contains(inInsn) && instructions.indexOf(inInsn) < instructions.indexOf(notInsn),
                        "BinaryOpInsn(IN) must precede UnaryOpInsn(NOT) in the lowered instruction stream"
                ),
                () -> assertEquals(LirInstructionOps.resultId(notInsn), LirSlot.useId(branch.condition())),
                () -> assertTrue(thenBlock.getInstructions().stream().anyMatch(
                        insn -> insn instanceof LiteralIntInsn<Lir> literalIntInsn && literalIntInsn.value() == 1L
                )),
                () -> assertTrue(elseBlock.getInstructions().stream().anyMatch(
                        insn -> insn instanceof LiteralIntInsn<Lir> literalIntInsn && literalIntInsn.value() == 0L
                ))
        );
    }

    @Test
    void runFoldsExactBuiltinTypeTestToConstantInUnifiedPass() throws Exception {
        var prepared = prepareContext(
                "body_insn_type_test_fold.gd",
                """
                        class_name BodyInsnTypeTestFold
                        extends Node
                        
                        func probe() -> bool:
                            var x := 42
                            return x is int
                        """,
                Map.of("BodyInsnTypeTestFold", "RuntimeBodyInsnTypeTestFold"),
                true
        );
        var probeContext = requireContext(
                prepared.context().requireFunctionLoweringContexts(),
                FunctionLoweringContext.Kind.EXECUTABLE_BODY,
                "RuntimeBodyInsnTypeTestFold",
                "probe"
        );

        new FrontendLoweringBodyInsnPass().run(prepared.context());

        var function = probeContext.targetFunction();
        var instructions = allInstructions(function);

        assertAll(
                () -> assertFalse(prepared.diagnostics().hasErrors()),
                () -> assertEquals(0, countInstructions(instructions, IsInstanceOfInsn.class)),
                () -> assertEquals(1, countInstructions(instructions, LiteralBoolInsn.class))
        );
    }

    private static void rewriteBindingKindToSelf(
            @NotNull Map<Node, FrontendBinding> bindings,
            @NotNull IdentifierExpression identifierExpression
    ) {
        bindings.compute(
                identifierExpression,
                (_, originalBinding) -> new FrontendBinding(
                        "self",
                        FrontendBindingKind.SELF,
                        originalBinding == null ? identifierExpression : originalBinding.declarationSite()
                )
        );
    }

    /// Runs the default pass loop so semantic errors stop before CFG and no test facts are injected.
    private static @NotNull FunctionLoweringContext lowerSourcePingFunction(
            @NotNull String fileName,
            @NotNull String className,
            @NotNull String source
    ) throws Exception {
        var canonicalName = "Runtime" + className;
        var module = parseModule(List.of(new SourceFixture(fileName, source)), Map.of(className, canonicalName));
        var diagnostics = new DiagnosticManager();
        var context = new FrontendLoweringPassManager().lowerToContext(
                module, new ClassRegistry(ExtensionApiLoader.loadDefault()), diagnostics
        );
        assertFalse(diagnostics.hasErrors(), () -> diagnostics.snapshot().toString());
        assertFalse(context.isStopRequested());
        assertNotNull(context.lirModuleOrNull());
        return requireContext(context.requireFunctionLoweringContexts(), FunctionLoweringContext.Kind.EXECUTABLE_BODY, canonicalName, "ping");
    }

    private static void assertSourceDictionaryKey(
            @NotNull FunctionLoweringContext function,
            @NotNull DictionaryExpression dictionary
    ) {
        assertEquals(1, dictionary.entries().size());
        var key = dictionary.entries().getFirst().key();
        assertEquals(new Evaluation.Resolved(new GdConstantValue.StringValue("k")), function.analysisData().constantFacts().get(key));
    }

    private static @NotNull List<CallMethodInsn<Lir>> matchContainerCalls(
            @NotNull List<LirInstruction<Lir>> instructions,
            @NotNull String method
    ) {
        return instructions.stream()
                .filter(CallMethodInsn.class::isInstance)
                .map(typedInstruction -> (CallMethodInsn<Lir>) typedInstruction)
                .filter(call -> call.methodName().equals(method))
                .toList();
    }

    /// Follows LIR edges, including the zero-edge path when both instructions share a block.
    private static boolean canReachBlock(@NotNull LirFunctionDef function, @Nullable String startId, @NotNull String targetId) {
        var pending = new ArrayList<String>();
        var visited = new LinkedHashSet<String>();
        pending.add(Objects.requireNonNull(startId, "Missing start block for reachability check"));
        while (!pending.isEmpty()) {
            var blockId = pending.removeLast();
            if (blockId.equals(targetId)) {
                return true;
            }
            if (visited.add(blockId)) {
                pending.addAll(requireBlock(function, blockId).getSuccessorIds());
            }
        }
        return false;
    }

    private static @NotNull PreparedContext prepareContext(
            @NotNull String fileName,
            @NotNull String source,
            @NotNull Map<String, String> topLevelCanonicalNameMap,
            boolean buildCfg
    ) throws Exception {
        return prepareContext(
                fileName,
                source,
                topLevelCanonicalNameMap,
                buildCfg,
                new ClassRegistry(ExtensionApiLoader.loadDefault())
        );
    }

    private static @NotNull PreparedContext prepareContext(
            @NotNull List<SourceFixture> fixtures,
            @NotNull Map<String, String> topLevelCanonicalNameMap,
            boolean buildCfg
    ) throws Exception {
        return prepareContext(
                fixtures,
                topLevelCanonicalNameMap,
                buildCfg,
                new ClassRegistry(ExtensionApiLoader.loadDefault())
        );
    }

    private static @NotNull PreparedContext prepareContext(
            @NotNull String fileName,
            @NotNull String source,
            @NotNull Map<String, String> topLevelCanonicalNameMap,
            boolean buildCfg,
            @NotNull ClassRegistry classRegistry
    ) {
        return prepareContext(
                List.of(new SourceFixture(fileName, source)),
                topLevelCanonicalNameMap,
                buildCfg,
                classRegistry
        );
    }

    private static @NotNull PreparedContext prepareContext(
            @NotNull List<SourceFixture> fixtures,
            @NotNull Map<String, String> topLevelCanonicalNameMap,
            boolean buildCfg,
            @NotNull ClassRegistry classRegistry
    ) {
        var diagnostics = new DiagnosticManager();
        var module = parseModule(fixtures, topLevelCanonicalNameMap);
        var context = new FrontendLoweringContext(
                module,
                classRegistry,
                diagnostics
        );
        new FrontendLoweringAnalysisPass().run(context);
        new FrontendLoweringClassSkeletonPass().run(context);
        new FrontendLoweringFunctionPreparationPass().run(context);
        if (buildCfg) {
            new FrontendLoweringBuildCfgPass().run(context);
        }
        return new PreparedContext(context, diagnostics, module);
    }

    private static @NotNull ExtensionAPI createGlobalConstantFixtureApi() throws IOException {
        var defaultApi = ExtensionApiLoader.loadDefault();
        return new ExtensionAPI(
                defaultApi.header(),
                defaultApi.builtinClassSizes(),
                defaultApi.builtinClassMemberOffsets(),
                List.of(new ExtensionGlobalConstant("GDCC_TEST_BIG_FLAG", 4_294_967_296L, true)),
                defaultApi.globalEnums(),
                defaultApi.utilityFunctions(),
                defaultApi.builtinClasses(),
                defaultApi.classes(),
                defaultApi.singletons(),
                defaultApi.nativeStructures()
        );
    }

    private static @NotNull FrontendModule parseModule(
            @NotNull List<SourceFixture> fixtures,
            @NotNull Map<String, String> topLevelCanonicalNameMap
    ) {
        var parserService = new GdScriptParserService();
        var parseDiagnostics = new DiagnosticManager();
        var units = fixtures.stream()
                .map(fixture -> parserService.parseUnit(Path.of("tmp", fixture.fileName()), fixture.source(), parseDiagnostics))
                .toList();
        assertTrue(parseDiagnostics.isEmpty(), () -> "Unexpected parse diagnostics: " + parseDiagnostics.snapshot());
        return new FrontendModule("test_module", units, topLevelCanonicalNameMap);
    }

    private static @NotNull FunctionLoweringContext requireContext(
            @NotNull List<FunctionLoweringContext> contexts,
            @NotNull FunctionLoweringContext.Kind kind,
            @NotNull String owningClassName,
            @NotNull String functionName
    ) {
        return contexts.stream()
                .filter(context -> context.kind() == kind)
                .filter(context -> context.owningClass().getName().equals(owningClassName))
                .filter(context -> context.targetFunction().getName().equals(functionName))
                .findFirst()
                .orElseThrow(() -> new AssertionError(
                        "Missing context " + kind + " " + owningClassName + "." + functionName
                ));
    }

    private static @NotNull LirBasicBlock requireBlock(
            @NotNull LirFunctionDef function,
            @Nullable String blockId
    ) {
        var block = function.getBasicBlock(Objects.requireNonNull(blockId, "Missing block ID"));
        assertNotNull(block, () -> "Missing basic block " + blockId);
        return block;
    }

    private static @NotNull GoIfInsn<Lir> requireReachableGoIf(
            @NotNull LirFunctionDef function,
            @NotNull String entryBlockId,
            @NotNull String trueTargetId,
            @NotNull String falseTargetId
    ) {
        var worklist = new ArrayList<String>();
        var visited = new LinkedHashSet<String>();
        worklist.add(entryBlockId);
        while (!worklist.isEmpty()) {
            var blockId = worklist.removeFirst();
            if (!visited.add(blockId)) {
                continue;
            }
            var block = requireBlock(function, blockId);
            var terminator = block.getTerminator();
            if (terminator instanceof GoIfInsn<Lir> goIf
                    && LirEdge.labelOf(goIf.yes()).equals(trueTargetId)
                    && LirEdge.labelOf(goIf.no()).equals(falseTargetId)) {
                return goIf;
            }
            if (terminator instanceof GotoInsn(var target)) {
                worklist.add(LirEdge.labelOf(target));
            } else if (terminator instanceof GoIfInsn<Lir> goIf) {
                worklist.add(LirEdge.labelOf(goIf.yes()));
                worklist.add(LirEdge.labelOf(goIf.no()));
            }
        }
        throw new AssertionError(
                "Missing GoIf from " + entryBlockId + " to true=" + trueTargetId + " false=" + falseTargetId
        );
    }

    private static @NotNull List<LirInstruction<Lir>> allInstructions(
            @NotNull LirFunctionDef function
    ) {
        var instructions = new ArrayList<LirInstruction<Lir>>();
        for (var block : function) {
            instructions.addAll(block.getInstructions());
        }
        return List.copyOf(instructions);
    }

    private static int countInstructions(
            @NotNull List<LirInstruction<Lir>> instructions,
            @NotNull Class<?> instructionType
    ) {
        return (int) instructions.stream().filter(instructionType::isInstance).count();
    }

    private static @NotNull PackVariantInsn<Lir> requirePackOf(
            @NotNull LirFunctionDef function,
            @NotNull String valueId
    ) {
        var packs = allInstructions(function).stream()
                .filter(PackVariantInsn.class::isInstance)
                .map(typedInstruction -> (PackVariantInsn<Lir>) typedInstruction)
                .filter(insn -> valueId.equals(LirSlot.useId(insn.value())))
                .toList();
        assertEquals(1, packs.size(), () -> "Expected one PackVariantInsn of " + valueId + ": " + allInstructions(function));
        return packs.getFirst();
    }

    private static @NotNull List<String> packResultIds(@NotNull List<LirInstruction<Lir>> instructions) {
        return instructions.stream()
                .filter(PackVariantInsn.class::isInstance)
                .map(typedInstruction -> (PackVariantInsn<Lir>) typedInstruction)
                .map(LirInstructionOps::resultId)
                .toList();
    }

    private static @NotNull List<String> unpackResultIds(@NotNull List<LirInstruction<Lir>> instructions) {
        return instructions.stream()
                .filter(UnpackVariantInsn.class::isInstance)
                .map(typedInstruction -> (UnpackVariantInsn<Lir>) typedInstruction)
                .map(LirInstructionOps::resultId)
                .toList();
    }

    private static @NotNull List<ConstructBuiltinInsn<Lir>> constructBuiltinInsns(
            @NotNull List<LirInstruction<Lir>> instructions
    ) {
        return instructions.stream()
                .filter(ConstructBuiltinInsn.class::isInstance)
                .map(typedInstruction -> (ConstructBuiltinInsn<Lir>) typedInstruction)
                .toList();
    }

    private static @NotNull List<String> literalNullResultIds(@NotNull List<LirInstruction<Lir>> instructions) {
        return instructions.stream()
                .filter(LiteralNullInsn.class::isInstance)
                .map(typedInstruction -> (LiteralNullInsn<Lir>) typedInstruction)
                .map(LirInstructionOps::resultId)
                .toList();
    }

    private static @NotNull List<String> literalNilResultIds(@NotNull List<LirInstruction<Lir>> instructions) {
        return instructions.stream()
                .filter(LiteralNilInsn.class::isInstance)
                .map(typedInstruction -> (LiteralNilInsn<Lir>) typedInstruction)
                .map(LirInstructionOps::resultId)
                .toList();
    }

    private static @NotNull Map<String, String> assignSourcesByTarget(@NotNull List<LirInstruction<Lir>> instructions) {
        var assignSources = new LinkedHashMap<String, String>();
        for (var instruction : instructions) {
            if (instruction instanceof AssignInsn(var result, var source)) {
                assignSources.put(LirSlot.defId(result), LirSlot.useId(source));
            }
        }
        return Map.copyOf(assignSources);
    }

    private static @NotNull List<String> boundaryUpcastTempIds(@NotNull LirFunctionDef function) {
        return function.getVariables().keySet().stream()
                .filter(id -> id.startsWith("cfg_boundary_") && id.contains("_upcast_"))
                .sorted()
                .toList();
    }

    private static void replaceParameterType(
            @NotNull FunctionLoweringContext context,
            @NotNull String parameterName,
            @NotNull GdType newType
    ) {
        var function = context.targetFunction();
        var parameters = List.copyOf(function.getParameters());
        function.clearParameters();
        var replaced = false;
        for (var parameterDef : parameters) {
            var parameter = assertInstanceOf(LirParameterDef.class, parameterDef);
            var type = parameter.name().equals(parameterName) ? newType : parameter.type();
            function.addParameter(new LirParameterDef(
                    parameter.name(),
                    type,
                    parameter.defaultValueFunc(),
                    function
            ));
            replaced = replaced || parameter.name().equals(parameterName);
        }
        assertTrue(replaced, () -> "Expected parameter to exist: " + parameterName);
    }

    private static @NotNull Map<String, String> stringNameValuesByResultId(@NotNull List<LirInstruction<Lir>> instructions) {
        var values = new LinkedHashMap<String, String>();
        for (var instruction : instructions) {
            if (instruction instanceof LiteralStringNameInsn(var result, var value)) {
                values.put(LirSlot.defId(result), value);
            }
        }
        return Map.copyOf(values);
    }

    private static @NotNull List<VariantGetNamedInsn<Lir>> variantGetNamedInsnsForName(
            @NotNull List<LirInstruction<Lir>> instructions,
            @NotNull String memberName
    ) {
        var stringNames = stringNameValuesByResultId(instructions);
        return instructions.stream()
                .filter(VariantGetNamedInsn.class::isInstance)
                .map(typedInstruction -> (VariantGetNamedInsn<Lir>) typedInstruction)
                .filter(instruction -> memberName.equals(stringNames.get(LirSlot.useId(instruction.name()))))
                .toList();
    }

    private static @NotNull List<VariantSetNamedInsn<Lir>> variantSetNamedInsnsForName(
            @NotNull List<LirInstruction<Lir>> instructions,
            @NotNull String memberName
    ) {
        var stringNames = stringNameValuesByResultId(instructions);
        return instructions.stream()
                .filter(VariantSetNamedInsn.class::isInstance)
                .map(typedInstruction -> (VariantSetNamedInsn<Lir>) typedInstruction)
                .filter(instruction -> memberName.equals(stringNames.get(LirSlot.useId(instruction.name()))))
                .toList();
    }

    private static @NotNull List<String> storeValueIdsForProperty(
            @NotNull List<LirInstruction<Lir>> instructions,
            @NotNull String propertyName
    ) {
        return instructions.stream()
                .filter(StorePropertyInsn.class::isInstance)
                .map(typedInstruction -> (StorePropertyInsn<Lir>) typedInstruction)
                .filter(instruction -> instruction.propertyName().equals(propertyName))
                .map(typedInstruction -> LirSlot.useId(typedInstruction.value()))
                .toList();
    }

    private static <T extends LirInstruction<Lir>> @NotNull T requireOnlyInstruction(
            @NotNull LirFunctionDef function,
            @NotNull Class<?> instructionType, Function<LirInstruction<Lir>, T> narrow
    ) {
        var matches = allInstructions(function).stream()
                .filter(instructionType::isInstance)
                .map(narrow)
                .toList();
        assertEquals(1, matches.size(), () -> "Expected exactly one " + instructionType.getSimpleName());
        return matches.getFirst();
    }

    private static @NotNull ReturnInsn<Lir> requireOnlyReturnInsn(
            @NotNull LirFunctionDef function
    ) {
        var matches = new ArrayList<ReturnInsn<Lir>>();
        for (var block : function) {
            if (block.getTerminator() instanceof ReturnInsn<Lir> returnInsn) {
                matches.add(returnInsn);
            }
        }
        assertEquals(1, matches.size(), "Expected exactly one ReturnInsn terminator");
        return matches.getFirst();
    }

    /// Asserts the exact script-enum-group Dictionary emission shared by the bare-group opaque
    /// route and the group chain-tail MemberLoad route: per member one `literal_string` key and
    /// one `literal_int` value in source order, then a single `construct_container_literal` whose
    /// operands alternate key/value `VariableOperand`s produced by those literals. The key/value
    /// temp slots must be registered with their String/int types so the backend can pack them,
    /// and the result slot must be the generic `Dictionary[Variant, Variant]` the skeleton
    /// registers for enum groups.
    private static void assertEnumGroupDictionaryEmission(
            @NotNull LirFunctionDef function,
            @NotNull List<Map.Entry<String, Long>> members
    ) {
        var stringLiterals = allInstructions(function).stream()
                .filter(LiteralStringInsn.class::isInstance)
                .map(typedInstruction -> (LiteralStringInsn<Lir>) typedInstruction)
                .toList();
        var intLiterals = allInstructions(function).stream()
                .filter(LiteralIntInsn.class::isInstance)
                .map(typedInstruction -> (LiteralIntInsn<Lir>) typedInstruction)
                .toList();
        var construct = requireOnlyInstruction(function, ConstructContainerLiteralInsn.class, typedInstruction -> (ConstructContainerLiteralInsn<Lir>) typedInstruction);

        assertAll(
                () -> assertEquals(
                        members.stream().map(Map.Entry::getKey).toList(),
                        stringLiterals.stream().map(LiteralStringInsn::value).toList(),
                        "one String key literal per member, in source order"
                ),
                () -> assertEquals(
                        members.stream().map(Map.Entry::getValue).toList(),
                        intLiterals.stream().map(LiteralIntInsn::value).toList(),
                        "one int value literal per member, in source order"
                ),
                () -> assertEquals(members.size() * 2, construct.elements().size()),
                () -> assertTrue(
                        ((GdDictionaryType) function.getVariableById(requireResultId(construct)).type())
                                .isGenericDictionary(),
                        "enum group result slot must be the generic Dictionary"
                )
        );
        for (var index = 0; index < members.size(); index++) {
            var keyOperand = construct.elements().get(index * 2);
            var valueOperand = construct.elements().get(index * 2 + 1);
            var keyLiteral = stringLiterals.get(index);
            var valueLiteral = intLiterals.get(index);
            assertAll(
                    () -> assertInstanceOf(LirSlot.class, keyOperand),
                    () -> assertInstanceOf(LirSlot.class, valueOperand),
                    () -> assertEquals(LirInstructionOps.resultId(keyLiteral), ((LirSlot) keyOperand).id()),
                    () -> assertEquals(LirInstructionOps.resultId(valueLiteral), ((LirSlot) valueOperand).id()),
                    () -> assertInstanceOf(
                            GdStringType.class,
                            function.getVariableById(requireResultId(keyLiteral)).type()
                    ),
                    () -> assertInstanceOf(
                            GdIntType.class,
                            function.getVariableById(requireResultId(valueLiteral)).type()
                    )
            );
        }
    }

    private static @NotNull LiteralExpression findLiteralExpression(
            @NotNull Node root,
            @NotNull String sourceText
    ) {
        var matches = new ArrayList<LiteralExpression>();
        collectMatchingLiteralExpressions(root, sourceText, matches);
        return matches.stream()
                .findFirst()
                .orElseThrow(() -> new AssertionError("LiteralExpression not found: " + sourceText));
    }

    private static void collectMatchingLiteralExpressions(
            @NotNull Node node,
            @NotNull String sourceText,
            @NotNull List<LiteralExpression> matches
    ) {
        if (node instanceof LiteralExpression literalExpression
                && literalExpression.sourceText().equals(sourceText)) {
            matches.add(literalExpression);
        }
        for (var child : node.getChildren()) {
            collectMatchingLiteralExpressions(child, sourceText, matches);
        }
    }

    private static @NotNull String onlyVariableOperandId(@NotNull List<Operand<Lir>> operands) {
        assertEquals(1, operands.size(), "Expected exactly one variable argument");
        return assertInstanceOf(LirSlot.class, operands.getFirst()).id();
    }

    private static @NotNull String requireResultId(@NotNull LirInstruction<Lir> instruction) {
        return Objects.requireNonNull(LirInstructionOps.resultId(instruction), () -> "Expected result ID for " + instruction);
    }

    private static @NotNull GdType requireVariableType(@NotNull LirFunctionDef function, @Nullable String variableId) {
        var variable = function.getVariableById(Objects.requireNonNull(variableId, "Missing variable ID"));
        assertNotNull(variable, () -> "Expected lowered variable to exist: " + variableId);
        return variable.type();
    }

    private static @NotNull GdType requireIntrinsicResultType(
            @NotNull LirFunctionDef function,
            @NotNull CallIntrinsicInsn<Lir> insn
    ) {
        var resultId = LirInstructionOps.resultId(insn);
        assertNotNull(resultId, "Expected intrinsic result slot");
        return requireVariableType(function, resultId);
    }

    private static @NotNull List<CallIntrinsicInsn<Lir>> forRangeIntrinsics(
            @NotNull LirFunctionDef function,
            @NotNull String operationSuffix
    ) {
        var intrinsicName = "gdcc.for_range_iter." + operationSuffix;
        return allInstructions(function).stream()
                .filter(CallIntrinsicInsn.class::isInstance)
                .map(typedInstruction -> (CallIntrinsicInsn<Lir>) typedInstruction)
                .filter(insn -> insn.intrinsicName().equals(intrinsicName))
                .toList();
    }

    private static @NotNull List<CallIntrinsicInsn<Lir>> forVariantIntrinsics(
            @NotNull LirFunctionDef function,
            @NotNull String operationSuffix
    ) {
        var intrinsicName = "gdcc.for_variant_iter." + operationSuffix;
        return allInstructions(function).stream()
                .filter(CallIntrinsicInsn.class::isInstance)
                .map(typedInstruction -> (CallIntrinsicInsn<Lir>) typedInstruction)
                .filter(insn -> insn.intrinsicName().equals(intrinsicName))
                .toList();
    }

    private static @NotNull List<CallIntrinsicInsn<Lir>> forArrayIntrinsics(
            @NotNull LirFunctionDef function,
            @NotNull String operationSuffix
    ) {
        var intrinsicName = "gdcc.for_array_iter." + operationSuffix;
        return allInstructions(function).stream()
                .filter(CallIntrinsicInsn.class::isInstance)
                .map(typedInstruction -> (CallIntrinsicInsn<Lir>) typedInstruction)
                .filter(insn -> insn.intrinsicName().equals(intrinsicName))
                .toList();
    }

    private static @NotNull List<CallIntrinsicInsn<Lir>> forStringIntrinsics(
            @NotNull LirFunctionDef function,
            @NotNull String operationSuffix
    ) {
        var intrinsicName = "gdcc.for_string_iter." + operationSuffix;
        return allInstructions(function).stream()
                .filter(CallIntrinsicInsn.class::isInstance)
                .map(typedInstruction -> (CallIntrinsicInsn<Lir>) typedInstruction)
                .filter(insn -> insn.intrinsicName().equals(intrinsicName))
                .toList();
    }

    private static @NotNull List<CallIntrinsicInsn<Lir>> forDictionaryIntrinsics(
            @NotNull LirFunctionDef function,
            @NotNull String operationSuffix
    ) {
        var intrinsicName = "gdcc.for_dictionary_iter." + operationSuffix;
        return allInstructions(function).stream()
                .filter(CallIntrinsicInsn.class::isInstance)
                .map(typedInstruction -> (CallIntrinsicInsn<Lir>) typedInstruction)
                .filter(insn -> insn.intrinsicName().equals(intrinsicName))
                .toList();
    }

    private static @NotNull List<CallIntrinsicInsn<Lir>> forPackedArrayIntrinsics(
            @NotNull LirFunctionDef function,
            @NotNull String operationSuffix
    ) {
        var intrinsicName = "gdcc.for_packed_int32_array_iter." + operationSuffix;
        return allInstructions(function).stream()
                .filter(CallIntrinsicInsn.class::isInstance)
                .map(typedInstruction -> (CallIntrinsicInsn<Lir>) typedInstruction)
                .filter(insn -> insn.intrinsicName().equals(intrinsicName))
                .toList();
    }

    private static @NotNull List<CallIntrinsicInsn<Lir>> forFloatIntrinsics(
            @NotNull LirFunctionDef function,
            @NotNull String operationSuffix
    ) {
        var intrinsicName = "gdcc.for_float_iter." + operationSuffix;
        return allInstructions(function).stream()
                .filter(CallIntrinsicInsn.class::isInstance)
                .map(typedInstruction -> (CallIntrinsicInsn<Lir>) typedInstruction)
                .filter(insn -> insn.intrinsicName().equals(intrinsicName))
                .toList();
    }

    private static @NotNull List<String> intrinsicArgSlotIds(@NotNull CallIntrinsicInsn<Lir> insn) {
        return insn.args().stream()
                .map(operand -> assertInstanceOf(LirSlot.class, operand).id())
                .toList();
    }

    private static long requireIntConstant(@NotNull LirFunctionDef function, @NotNull String slotId) {
        return allInstructions(function).stream()
                .filter(LiteralIntInsn.class::isInstance)
                .map(typedInstruction -> (LiteralIntInsn<Lir>) typedInstruction)
                .filter(insn -> slotId.equals(LirInstructionOps.resultId(insn)))
                .map(LiteralIntInsn::value)
                .findFirst()
                .orElseThrow(() -> new AssertionError("No int constant materialized into slot " + slotId));
    }

    /// Collects every variable slot referenced by ordinary value-consuming surfaces (call arguments,
    /// return values, property stores and Variant pack/unpack sources). The for-in hidden state slot and
    /// next temp must never appear here; they are only touched by the range intrinsics and the
    /// state-commit assign.
    private static @NotNull Set<String> ordinaryValueSurfaceSlots(@NotNull List<LirInstruction<Lir>> instructions) {
        var slots = new LinkedHashSet<String>();
        for (var instruction : instructions) {
            switch (instruction) {
                case StorePropertyInsn<Lir> store -> slots.add(LirSlot.useId(store.value()));
                case ReturnInsn<Lir> ret -> {
                    if (LirSlot.useId(ret.returnValue()) != null) {
                        slots.add(LirSlot.useId(ret.returnValue()));
                    }
                }
                case PackVariantInsn<Lir> pack -> slots.add(LirSlot.useId(pack.value()));
                case UnpackVariantInsn<Lir> unpack -> slots.add(LirSlot.useId(unpack.variant()));
                case CallGlobalInsn<Lir> call -> addVariableOperandIds(call.args(), slots);
                case CallMethodInsn<Lir> call -> addVariableOperandIds(call.args(), slots);
                case CallStaticMethodInsn<Lir> call -> addVariableOperandIds(call.args(), slots);
                default -> {
                }
            }
        }
        return slots;
    }

    private static void addVariableOperandIds(
            @NotNull List<Operand<Lir>> operands,
            @NotNull Set<String> slots
    ) {
        for (var operand : operands) {
            if (operand instanceof LirSlot(String id)) {
                slots.add(id);
            }
        }
    }

    private static int instructionIndex(
            @NotNull List<LirInstruction<Lir>> instructions,
            @NotNull LirInstruction<Lir> targetInstruction
    ) {
        for (var index = 0; index < instructions.size(); index++) {
            if (instructions.get(index) == targetInstruction) {
                return index;
            }
        }
        fail("Instruction not found in emitted instruction list: " + targetInstruction);
        return -1;
    }

    private static @NotNull String requireSingleMergeValueId(@NotNull FrontendCfgGraph graph) {
        var mergeValueIds = new LinkedHashSet<String>();
        for (var nodeId : graph.nodeIds()) {
            if (!(graph.requireNode(nodeId) instanceof FrontendCfgGraph.SequenceNode(_, var items, _))) {
                continue;
            }
            for (var item : items) {
                if (item instanceof MergeValueItem mergeValueItem) {
                    mergeValueIds.add(mergeValueItem.resultValueId());
                }
            }
        }
        assertEquals(1, mergeValueIds.size());
        return mergeValueIds.stream().toList().getFirst();
    }

    private static @NotNull Node requireSingleCallAnchor(@NotNull FrontendCfgGraph graph) {
        var anchors = new ArrayList<Node>();
        for (var nodeId : graph.nodeIds()) {
            if (!(graph.requireNode(nodeId) instanceof FrontendCfgGraph.SequenceNode(_, var items, _))) {
                continue;
            }
            for (var item : items) {
                if (item instanceof CallItem callItem) {
                    anchors.add(callItem.anchor());
                }
            }
        }
        assertEquals(1, anchors.size());
        return anchors.getFirst();
    }

    private static @NotNull AttributeSubscriptStep requireSingleAttributeSubscriptStep(@NotNull FrontendCfgGraph graph) {
        var subscriptSteps = new ArrayList<AttributeSubscriptStep>();
        for (var nodeId : graph.nodeIds()) {
            if (!(graph.requireNode(nodeId) instanceof FrontendCfgGraph.SequenceNode(_, var items, _))) {
                continue;
            }
            for (var item : items) {
                if (item instanceof SubscriptLoadItem subscriptLoadItem
                        && subscriptLoadItem.anchor() instanceof AttributeSubscriptStep attributeSubscriptStep) {
                    subscriptSteps.add(attributeSubscriptStep);
                }
            }
        }
        assertEquals(1, subscriptSteps.size());
        return subscriptSteps.getFirst();
    }

    private static <T extends SequenceItem> @NotNull T requireSingleSequenceItem(
            @NotNull FrontendCfgGraph graph,
            @NotNull Class<T> itemType
    ) {
        var matches = new ArrayList<T>();
        for (var nodeId : graph.nodeIds()) {
            if (!(graph.requireNode(nodeId) instanceof FrontendCfgGraph.SequenceNode(_, var items, _))) {
                continue;
            }
            for (var item : items) {
                if (itemType.isInstance(item)) {
                    matches.add(itemType.cast(item));
                }
            }
        }
        assertEquals(1, matches.size(), () -> "Expected exactly one " + itemType.getSimpleName());
        return matches.getFirst();
    }

    private static @NotNull AssignmentItem requireAssignmentItemForLeafMember(
            @NotNull FrontendCfgGraph graph,
            @NotNull String memberName
    ) {
        var matches = new ArrayList<AssignmentItem>();
        for (var nodeId : graph.nodeIds()) {
            if (!(graph.requireNode(nodeId) instanceof FrontendCfgGraph.SequenceNode(_, var items, _))) {
                continue;
            }
            for (var item : items) {
                if (item instanceof AssignmentItem assignmentItem
                        && memberName.equals(assignmentItem.writableRoutePayload().leaf().memberNameOrNull())) {
                    matches.add(assignmentItem);
                }
            }
        }
        assertEquals(1, matches.size(), () -> "Expected exactly one assignment leaf for " + memberName);
        return matches.getFirst();
    }

    private static <T extends ValueOpItem> @NotNull T requireSingleValueProducerItem(
            @NotNull FrontendCfgGraph graph,
            @NotNull Class<T> itemType
    ) {
        var matches = new ArrayList<T>();
        for (var nodeId : graph.nodeIds()) {
            if (!(graph.requireNode(nodeId) instanceof FrontendCfgGraph.SequenceNode(_, var items, _))) {
                continue;
            }
            for (var item : items) {
                if (itemType.isInstance(item)) {
                    matches.add(itemType.cast(item));
                }
            }
        }
        assertEquals(1, matches.size(), () -> "Expected exactly one " + itemType.getSimpleName());
        return matches.getFirst();
    }

    private static @NotNull MemberLoadItem requireSingleMemberLoadItem(
            @NotNull FrontendCfgGraph graph,
            @NotNull String memberName
    ) {
        var matches = new ArrayList<MemberLoadItem>();
        for (var nodeId : graph.nodeIds()) {
            if (!(graph.requireNode(nodeId) instanceof FrontendCfgGraph.SequenceNode(_, var items, _))) {
                continue;
            }
            for (var item : items) {
                if (item instanceof MemberLoadItem memberLoadItem
                        && memberLoadItem.memberName().equals(memberName)) {
                    matches.add(memberLoadItem);
                }
            }
        }
        assertEquals(1, matches.size(), () -> "Expected exactly one MemberLoadItem for " + memberName);
        return matches.getFirst();
    }

    private static @NotNull ValueOpItem requireValueProducerByResultId(
            @NotNull FrontendCfgGraph graph,
            @NotNull String valueId
    ) {
        var matches = new ArrayList<ValueOpItem>();
        for (var nodeId : graph.nodeIds()) {
            if (!(graph.requireNode(nodeId) instanceof FrontendCfgGraph.SequenceNode(_, var items, _))) {
                continue;
            }
            for (var item : items) {
                if (item instanceof ValueOpItem valueOpItem
                        && valueId.equals(valueOpItem.resultValueIdOrNull())) {
                    matches.add(valueOpItem);
                }
            }
        }
        assertEquals(1, matches.size(), () -> "Expected exactly one producer for value id " + valueId);
        return matches.getFirst();
    }

    private record PreparedContext(
            @NotNull FrontendLoweringContext context,
            @NotNull DiagnosticManager diagnostics,
            @NotNull FrontendModule module
    ) {
    }

    private record SourceFixture(
            @NotNull String fileName,
            @NotNull String source
    ) {
    }

    private static <T extends LirInstruction<Lir>> T assertLirType(
            Class<?> type, LirInstruction<Lir> instruction, Function<LirInstruction<Lir>, T> narrow
    ) {
        assertInstanceOf(type, instruction);
        return narrow.apply(instruction);
    }
}
