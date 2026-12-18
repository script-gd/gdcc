package gd.script.gdcc.hir;

import gd.script.gdcc.hir.HirInferredTypeMetadata.Collector;
import gd.script.gdcc.hir.HirInferredTypeMetadata.InferredSet;
import gd.script.gdcc.hir.HirInferredTypeMetadata.Site;
import gd.script.gdcc.hir.HirInferredTypeMetadata.Snapshot;
import gd.script.gdcc.insn.Def;
import gd.script.gdcc.insn.DynCallMethodInsn;
import gd.script.gdcc.insn.GotoInsn;
import gd.script.gdcc.insn.HirDef;
import gd.script.gdcc.insn.HirEdge;
import gd.script.gdcc.insn.HirUse;
import gd.script.gdcc.insn.LiteralIntInsn;
import gd.script.gdcc.insn.Phase.Hir;
import gd.script.gdcc.insn.ReturnInsn;
import gd.script.gdcc.type.GdArrayType;
import gd.script.gdcc.type.GdCallableType;
import gd.script.gdcc.type.GdObjectType;
import gd.script.gdcc.type.GdSignalType;
import gd.script.gdcc.type.GdType;
import gd.script.gdcc.type.GdccForRangeIterType;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static gd.script.gdcc.hir.HirInferredTypeMetadata.attach;
import static gd.script.gdcc.hir.HirInferredTypeMetadata.collect;
import static gd.script.gdcc.hir.HirModuleDeclarationFixtures.function;
import static gd.script.gdcc.hir.HirModuleDeclarationFixtures.hirClass;
import static gd.script.gdcc.hir.HirModuleDeclarationFixtures.parameter;
import static gd.script.gdcc.hir.HirModuleDeclarationFixtures.property;
import static gd.script.gdcc.hir.HirModuleDeclarationFixtures.receiver;
import static gd.script.gdcc.hir.HirModuleDeclarationFixtures.requireClass;
import static gd.script.gdcc.hir.HirModuleDeclarationFixtures.requireFunction;
import static gd.script.gdcc.hir.HirModuleDeclarationFixtures.withSimpleBodies;
import static gd.script.gdcc.insn.HirOwnership.OWNED;
import static gd.script.gdcc.insn.HirOwnership.TRIVIAL;
import static gd.script.gdcc.type.GdBoolType.BOOL;
import static gd.script.gdcc.type.GdFloatType.FLOAT;
import static gd.script.gdcc.type.GdIntType.INT;
import static gd.script.gdcc.type.GdNilType.NIL;
import static gd.script.gdcc.type.GdVariantType.VARIANT;
import static gd.script.gdcc.type.GdVoidType.VOID;
import static gd.script.gdcc.type.GdccForPackedArrayIterType.FOR_PACKED_BYTE_ARRAY_ITER;
import static gd.script.gdcc.type.GdccForPackedArrayIterType.FOR_PACKED_COLOR_ARRAY_ITER;
import static gd.script.gdcc.type.GdccForRangeIterType.FOR_RANGE_ITER;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HirInferredTypeMetadataTest {
    private static final String OWNER = "MetadataOwner";
    private static final Site.Property PAYLOAD = new Site.Property(OWNER, "payload");
    private static final Site.Property OBJECTS = new Site.Property(OWNER, "objects");
    private static final Site.Parameter PARAMETER = new Site.Parameter(OWNER, "probe", 0);
    private static final Site.Parameter ABSTRACT_RECEIVER = new Site.Parameter(OWNER, "inspect", 0);
    private static final Site.Parameter ABSTRACT_PARAMETER = new Site.Parameter(OWNER, "inspect", 1);

    @Test
    void declarationSitesExcludeCapturesAndRemainIndependentFromEntryValues() {
        var lambda = new HirLambda(List.of(new HirCapture("stored", VARIANT, OWNED)), null);
        var declaration = new HirFunctionDecl("probe", true, false, false, true, false, lambda,
                List.of(), List.of(parameter("x", VARIANT)), VOID, null, null);
        var module = withSimpleBodies("Lambda", hirClass(OWNER, "Node", false, declaration)).finish();
        var body = requireFunction(requireClass(module, OWNER), "probe").body();
        assertNotNull(body);
        var inputs = body.blocks().getFirst().parameters();
        var capture = new Site.Value(OWNER, "probe", inputs.getFirst().id());
        var argument = new Site.Value(OWNER, "probe", inputs.get(1).id());
        var snapshot = attach(collect(module, collector -> {
            collector.put(PARAMETER, List.of(INT));
            collector.put(capture, List.of(BOOL));
            collector.put(argument, List.of(FLOAT));
            rejects(collector, new Site.Parameter(OWNER, "probe", 1), "unknown inferred type site", INT);
        }));
        assertCandidates(snapshot, PARAMETER, INT);
        assertCandidates(snapshot, capture, BOOL);
        assertCandidates(snapshot, argument, FLOAT);
        body.thaw();
        body.freeze();
        assertThrows(IllegalStateException.class, () -> snapshot.find(capture));
        assertThrows(IllegalStateException.class, () -> snapshot.find(PARAMETER));
    }

    @Test
    void pinsTheReadModuleAndChangesGenerationOnlyOnSuccessfulThaw() {
        var owner = hirClass("MetadataOwner", "Node", false,
                function("probe", true, false, false, false, INT));
        var module = withSimpleBodies("Metadata generation", owner).finish();
        var body = requireFunction(requireClass(module, owner.name()), "probe").body();
        assertNotNull(body);
        var entry = body.blocks().getFirst();
        var result = assertInstanceOf(HirDef.class, entry.instructions().getFirst().results().getFirst());
        var original = body.generationToken();

        assertSame(module, module.readValidated(pinned -> {
            assertThrows(IllegalStateException.class, body::thaw);
            assertSame(original, body.generationToken());
            return pinned;
        }));

        body.thaw();
        var reopened = body.generationToken();
        assertNotSame(original, reopened);
        body.thaw();
        assertSame(reopened, body.generationToken());
        body.replaceInstruction(entry.id(), 0, new LiteralIntInsn<>(result, 8));
        body.freeze();
        assertTrue(body.isFrozen());
        assertSame(reopened, body.generationToken());
        assertSame(result, body.blocks().getFirst().instructions().getFirst().results().getFirst());
    }

    @Test
    void attachesDeclarationsBlockParametersAndBothCallResultsIndependently() {
        var module = metadataModule();
        var body = body(module, "probe");
        var entry = body.blocks().getFirst();
        var exit = body.blocks().getLast();
        var entryParameter = probeValue(entry.parameters().getFirst());
        var exitParameter = probeValue(exit.parameters().getFirst());
        var results = entry.instructions().getFirst().results();
        assertEquals(2, results.size());
        var returned = probeValue(results.getFirst());
        var post = probeValue(results.getLast());
        var ownerType = new GdObjectType(OWNER);
        var batch = collect(module, collector -> {
            assertSame(module, collector.module());
            assertThrows(IllegalStateException.class, body::thaw);
            collector.put(PAYLOAD, List.of(NIL));
            collector.put(ABSTRACT_RECEIVER, List.of(ownerType));
            collector.put(ABSTRACT_PARAMETER, List.of(ownerType));
            collector.put(PARAMETER, List.of(INT));
            collector.put(entryParameter, List.of(FLOAT));
            collector.put(exitParameter, List.of(NIL));
            collector.put(returned, List.of(INT));
            collector.put(post, List.of(BOOL));
        });

        var snapshot = attach(batch);
        assertSame(module, snapshot.module());
        assertCandidates(snapshot, PAYLOAD, NIL);
        assertCandidates(snapshot, ABSTRACT_RECEIVER, ownerType);
        assertCandidates(snapshot, ABSTRACT_PARAMETER, ownerType);
        assertCandidates(snapshot, PARAMETER, INT);
        assertCandidates(snapshot, entryParameter, FLOAT);
        assertCandidates(snapshot, exitParameter, NIL);
        assertCandidates(snapshot, returned, INT);
        assertCandidates(snapshot, post, BOOL);
        assertNull(snapshot.find(OBJECTS));
        assertSame(VARIANT, body.signature().parameterTypes().getFirst());
        assertSame(VARIANT, entry.parameters().getFirst().type());
    }

    @Test
    void rejectsUnknownSitesAndEmptySetsWithoutConfusingEitherWithAnUnannotatedSite() {
        assertThrows(IllegalArgumentException.class, () -> new InferredSet(List.of()));

        var module = metadataModule();
        var probe = body(module, "probe");
        var spare = body(module, "spare");
        var entry = probe.blocks().getFirst();
        var returned = probeValue(entry.instructions().getFirst().results().getFirst());
        var foreign = assertInstanceOf(HirDef.class, spare.blocks().getFirst().instructions()
                .getFirst().results().getFirst()).id();
        assertEquals("result", probe.valueName(returned.id()));
        assertEquals("result", spare.valueName(foreign));

        probe.thaw();
        var draft = probe.allocateValue("draft");
        var removed = new HirDef(probe.allocateValue("removed"), INT, TRIVIAL);
        var index = entry.instructions().size();
        probe.appendInstruction(entry.id(), new LiteralIntInsn<>(removed, 0));
        assertEquals("removed", probe.valueName(removed.id()));
        probe.removeInstruction(entry.id(), index);
        probe.freeze();

        List<Site> invalid = List.of(new Site.Property("metadataowner", "payload"),
                new Site.Property(OWNER, "missing"), new Site.Parameter(OWNER, "probe", -1),
                new Site.Parameter(OWNER, "probe", 1), new Site.Value(OWNER, "probe", draft),
                new Site.Value(OWNER, "probe", removed.id()), new Site.Value(OWNER, "probe", foreign),
                new Site.Value(OWNER, "spare", returned.id()), new Site.Value(OWNER, "inspect", returned.id()));
        var snapshot = attach(collect(module, collector -> {
            for (var site : invalid) {
                rejects(collector, site, "unknown inferred type site", INT);
            }
            collector.put(PAYLOAD, List.of(NIL));
            var empty = assertThrows(IllegalArgumentException.class, () -> collector.put(PAYLOAD, List.of()));
            assertEquals("Module 'Inferred metadata', class '" + OWNER
                    + "', property 'payload': inferred types must not be empty", empty.getMessage());
        }));
        for (var site : invalid) {
            assertThrows(IllegalArgumentException.class, () -> snapshot.find(site));
        }
        assertNull(snapshot.find(returned));
        assertCandidates(snapshot, PAYLOAD, NIL);
    }

    @Test
    void borrowsTypeInstancesButDoesNotRetainTheCallersList() {
        var module = metadataModule();
        var callable = callable(List.of(INT), FLOAT, false);
        var array = new GdArrayType(callable);
        var submitted = new ArrayList<>(List.of(callable, array));
        var batch = collect(module, collector -> {
            collector.put(PAYLOAD, submitted);
            submitted.clear();
            submitted.add(NIL);
        });

        var snapshot = attach(batch);
        assertCandidates(snapshot, PAYLOAD, callable, array);
        var retained = snapshot.find(PAYLOAD);
        assertNotNull(retained);
        assertThrows(UnsupportedOperationException.class, () -> retained.types().set(0, NIL));
        assertThrows(UnsupportedOperationException.class, () -> retained.types().clear());
        assertSame(callable, assertInstanceOf(GdArrayType.class, retained.types().getLast()).getValueType());
    }

    @Test
    void keepsArbitraryCandidatesAndChecksDuplicatesByStructure() {
        var module = metadataModule();
        var callable = callable(List.of(INT), INT, false);
        var floatArgument = callable(List.of(FLOAT), INT, false);
        var floatReturn = callable(List.of(INT), FLOAT, false);
        var nativeCallable = callable(List.of(INT), INT, true);
        var intSignal = new GdSignalType(List.of(INT));
        var floatSignal = new GdSignalType(List.of(FLOAT));
        var intArray = new GdArrayType(callable);
        var floatArray = new GdArrayType(floatArgument);
        var node = new GdObjectType("Node");
        var local = new GdObjectType(OWNER);
        var localArray = new GdArrayType(local);
        var unknown = new GdObjectType("MetadataUnknown");
        List<GdType> payloads = List.of(NIL, callable, floatArgument, floatReturn, nativeCallable,
                intSignal, floatSignal, intArray, floatArray, node, local, localArray, unknown,
                new GdArrayType(unknown), VARIANT, VOID, FOR_RANGE_ITER, FOR_PACKED_BYTE_ARRAY_ITER,
                FOR_PACKED_COLOR_ARRAY_ITER);
        var snapshot = attach(collect(module, collector -> {
            collector.put(PAYLOAD, payloads);
            rejects(collector, PAYLOAD, "duplicate inferred type", callable, callable(List.of(INT), INT, false));
            rejects(collector, PAYLOAD, "duplicate inferred type", intSignal, new GdSignalType(List.of(INT)));
            rejects(collector, PAYLOAD, "duplicate inferred type", localArray, new GdArrayType(new GdObjectType(OWNER)));
            rejects(collector, PAYLOAD, "duplicate inferred type", unknown, new GdObjectType(unknown.className()));
            rejects(collector, PAYLOAD, "duplicate inferred type", FOR_RANGE_ITER, new GdccForRangeIterType());
        }));

        assertCandidates(snapshot, PAYLOAD, payloads.toArray(GdType[]::new));
    }

    @Test
    void storesCandidatesWithoutCheckingAgainstTheDeclaration() {
        var module = metadataModule();
        var nodeArray = new GdArrayType(new GdObjectType("Node"));
        var owner = new GdObjectType(OWNER);
        var unknown = new GdObjectType("MetadataUnknown");
        var runtimeSite = new Site.Parameter(OWNER, "inspect", 2);
        var declaredRuntime = assertInstanceOf(GdObjectType.class,
                requireFunction(requireClass(module, OWNER), "inspect").parameters().getLast().type());
        var sameName = new GdObjectType(declaredRuntime.className());
        var result = probeValue(body(module, "probe").blocks().getFirst().instructions()
                .getFirst().results().getFirst());

        var snapshot = attach(collect(module, collector -> {
            collector.put(OBJECTS, List.of(nodeArray));
            collector.put(ABSTRACT_PARAMETER, List.of(owner, unknown));
            collector.put(runtimeSite, List.of(declaredRuntime));
            collector.put(runtimeSite, List.of(owner, sameName, unknown));
            rejects(collector, runtimeSite, "duplicate inferred type", declaredRuntime, sameName);
            collector.put(OBJECTS, List.of(new GdArrayType(owner)));
            collector.put(ABSTRACT_PARAMETER, List.of(new GdObjectType("RefCounted")));
            collector.put(ABSTRACT_RECEIVER, List.of(new GdObjectType("Node")));
            collector.put(result, List.of(FLOAT));
        }));

        assertEquals(List.of(new GdArrayType(owner)), snapshot.find(OBJECTS).types());
        assertEquals(List.of(new GdObjectType("RefCounted")), snapshot.find(ABSTRACT_PARAMETER).types());
        assertCandidates(snapshot, runtimeSite, owner, sameName, unknown);
        assertCandidates(snapshot, result, FLOAT);
    }

    @Test
    void closesCollectorOnReturnAndFailureAndConsumesBatchOnlyOnce() {
        var module = metadataModule();
        var escaped = new AtomicReference<Collector>();
        var failure = new IllegalArgumentException("stop collecting");
        assertSame(failure, assertThrows(IllegalArgumentException.class, () -> collect(module, collector -> {
            escaped.set(collector);
            collector.put(PAYLOAD, List.of(NIL));
            throw failure;
        })));
        assertClosed(escaped.get());

        var batch = collect(module, collector -> {
            escaped.set(collector);
            collector.put(PAYLOAD, List.of(BOOL));
        });
        assertClosed(escaped.get());
        var snapshot = attach(batch);
        assertCandidates(snapshot, PAYLOAD, BOOL);
        var previous = snapshot.find(PAYLOAD);
        assertNotNull(previous);
        snapshot.invalidate();
        assertThrows(IllegalStateException.class, () -> snapshot.find(PAYLOAD));
        assertThrows(IllegalStateException.class, () -> snapshot.find(OBJECTS));
        assertSame(BOOL, previous.types().getFirst());
        assertThrows(IllegalStateException.class, () -> attach(batch));
    }

    @Test
    void invalidatesTheWholeBatchAndSnapshotWhenAnUnannotatedBodyReusesItsDefinition() {
        var module = metadataModule();
        var snapshot = attach(collect(module, collector -> collector.put(PAYLOAD, List.of(NIL))));
        var pending = collect(module, collector -> collector.put(PARAMETER, List.of(BOOL)));
        assertCandidates(snapshot, PAYLOAD, NIL);

        var spare = body(module, "spare");
        var entry = spare.blocks().getFirst();
        var reused = assertInstanceOf(HirDef.class, entry.instructions().getFirst().results().getFirst());
        spare.thaw();
        assertThrows(IllegalStateException.class, () -> snapshot.find(PAYLOAD));
        spare.replaceInstruction(entry.id(), 0, new LiteralIntInsn<>(reused, 42));
        spare.freeze();
        assertSame(reused, spare.blocks().getFirst().instructions().getFirst().results().getFirst());
        assertThrows(IllegalStateException.class, () -> snapshot.find(PAYLOAD));
        assertThrows(IllegalStateException.class, () -> attach(pending));

        var recent = attach(collect(module, collector -> collector.put(PAYLOAD, List.of(BOOL))));
        assertCandidates(recent, PAYLOAD, BOOL);
        assertNull(recent.find(PARAMETER));
    }

    private static HirModule metadataModule() {
        var probe = function("probe", true, false, false, false, INT, parameter("input", VARIANT));
        var spare = function("spare", true, false, false, false, INT);
        var inspect = function("inspect", false, true, false, false, VOID, receiver(OWNER),
                parameter("node", new GdObjectType("Node")),
                parameter("runtime", new GdObjectType("MetadataRuntime")));
        var owner = new HirClass(OWNER, "Node", true, false, null, null, List.of(), List.of(),
                List.of(property("payload", VARIANT, true, null, null, null),
                        property("objects", new GdArrayType(new GdObjectType("Node")), false, null, null, null)),
                List.of(probe, spare, inspect));
        var builder = new HirModuleBuilder("Inferred metadata");
        builder.addClass(owner);
        builder.defineBody(OWNER, "probe", HirInferredTypeMetadataTest::writeProbe);
        builder.defineBody(OWNER, "spare", editor -> {
            var entry = editor.allocateBlock("entry");
            var result = new HirDef(editor.allocateValue("result"), INT, TRIVIAL);
            editor.addBlock(entry, List.of());
            editor.setEntryBlock(entry);
            editor.appendInstruction(entry, new LiteralIntInsn<>(result, 1));
            editor.setTerminator(entry, new ReturnInsn<>(new HirUse(result.id())));
        });
        return builder.finish();
    }

    private static void writeProbe(HirModuleBuilder.BodyEditor editor) {
        var entry = editor.allocateBlock("entry");
        var exit = editor.allocateBlock("exit");
        var receiver = new HirDef(editor.allocateValue("input"), VARIANT, OWNED);
        var returned = new HirDef(editor.allocateValue("result"), INT, TRIVIAL);
        var post = new HirDef(editor.allocateValue("post"), VARIANT, OWNED);
        var exitPost = new HirDef(editor.allocateValue("exitPost"), VARIANT, OWNED);
        var exitResult = new HirDef(editor.allocateValue("exitResult"), INT, TRIVIAL);
        editor.addBlock(entry, List.of(receiver));
        editor.addBlock(exit, List.of(exitPost, exitResult));
        editor.setEntryBlock(entry);
        editor.appendInstruction(entry, new DynCallMethodInsn(returned, post, "size",
                new HirUse(receiver.id()), List.of()));
        editor.setTerminator(entry, new GotoInsn<>(new HirEdge(exit,
                List.of(new HirUse(post.id()), new HirUse(returned.id())))));
        editor.setTerminator(exit, new ReturnInsn<>(new HirUse(exitResult.id())));
    }

    private static HirFunction body(HirModule module, String name) {
        var body = requireFunction(requireClass(module, OWNER), name).body();
        assertNotNull(body);
        return body;
    }

    private static Site.Value probeValue(Def<Hir> result) {
        return new Site.Value(OWNER, "probe", assertInstanceOf(HirDef.class, result).id());
    }

    private static GdCallableType callable(List<GdType> arguments, GdType returnType, boolean nativeCallable) {
        var type = new GdCallableType();
        type.arguments = arguments;
        type.returnType = returnType;
        type.nativeCallable = nativeCallable;
        return type;
    }

    private static void assertCandidates(Snapshot snapshot, Site site, GdType... types) {
        var set = snapshot.find(site);
        assertNotNull(set);
        assertEquals(types.length, set.types().size());
        for (var index = 0; index < types.length; index++) {
            assertSame(types[index], set.types().get(index));
        }
    }

    private static void rejects(Collector collector, Site site, String reason, GdType... candidates) {
        var error = assertThrows(IllegalArgumentException.class, () -> collector.put(site, List.of(candidates)));
        assertTrue(error.getMessage().contains(reason), error::getMessage);
    }

    private static void assertClosed(Collector collector) {
        assertNotNull(collector);
        assertThrows(IllegalStateException.class, collector::module);
        assertThrows(IllegalStateException.class, () -> collector.put(PAYLOAD, List.of(NIL)));
    }
}
