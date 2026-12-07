package gd.script.gdcc.hir;

import gd.script.gdcc.enums.GodotOperator;
import gd.script.gdcc.exception.InvalidHirFunctionException;
import gd.script.gdcc.gdextension.ExtensionAPI;
import gd.script.gdcc.gdextension.ExtensionApiLoader;
import gd.script.gdcc.gdextension.ExtensionBuiltinClass;
import gd.script.gdcc.gdextension.ExtensionFunctionArgument;
import gd.script.gdcc.gdextension.ExtensionGdClass;
import gd.script.gdcc.gdextension.ExtensionGdClass.ClassMethod;
import gd.script.gdcc.gdextension.ExtensionGdClass.PropertyInfo;
import gd.script.gdcc.gdextension.ExtensionGlobalConstant;
import gd.script.gdcc.gdextension.ExtensionSingleton;
import gd.script.gdcc.hir.HirInstructionFacts.StaticAccessKind;
import gd.script.gdcc.insn.AssertObjectLiveInsn;
import gd.script.gdcc.insn.CallMethodInsn;
import gd.script.gdcc.insn.GotoInsn;
import gd.script.gdcc.insn.HirDef;
import gd.script.gdcc.insn.HirEdge;
import gd.script.gdcc.insn.HirFunctionDomain.BlockId;
import gd.script.gdcc.insn.HirInstruction;
import gd.script.gdcc.insn.HirUse;
import gd.script.gdcc.insn.LoadPropertyInsn;
import gd.script.gdcc.insn.LoadStaticInsn;
import gd.script.gdcc.insn.Phase.Hir;
import gd.script.gdcc.insn.ReturnInsn;
import gd.script.gdcc.insn.StorePropertyInsn;
import gd.script.gdcc.insn.StoreStaticInsn;
import gd.script.gdcc.insn.UnpackVariantInsn;
import gd.script.gdcc.lir.LirBasicBlock;
import gd.script.gdcc.lir.LirClassDef;
import gd.script.gdcc.lir.LirFunctionDef;
import gd.script.gdcc.lir.LirParameterDef;
import gd.script.gdcc.lir.LirPropertyDef;
import gd.script.gdcc.scope.ClassDef;
import gd.script.gdcc.scope.ClassRegistry;
import gd.script.gdcc.scope.FunctionDef;
import gd.script.gdcc.scope.PropertyDef;
import gd.script.gdcc.scope.SignalDef;
import gd.script.gdcc.type.GdObjectType;
import gd.script.gdcc.type.GdType;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static gd.script.gdcc.hir.HirInstructionFacts.StaticAccessKind.BUILTIN_CONSTANT;
import static gd.script.gdcc.hir.HirInstructionFacts.StaticAccessKind.BUILTIN_ENUM;
import static gd.script.gdcc.hir.HirInstructionFacts.StaticAccessKind.ENGINE_CONSTANT;
import static gd.script.gdcc.hir.HirInstructionFacts.StaticAccessKind.ENGINE_ENUM;
import static gd.script.gdcc.hir.HirInstructionFacts.StaticAccessKind.GDCC_FIELD;
import static gd.script.gdcc.hir.HirInstructionFacts.StaticAccessKind.GLOBAL_ENUM;
import static gd.script.gdcc.hir.HirInstructionFacts.StaticAccessKind.GLOBAL_INT;
import static gd.script.gdcc.hir.HirInstructionFacts.StaticAccessKind.SINGLETON;
import static gd.script.gdcc.scope.ScopeOwnerKind.ENGINE;
import static gd.script.gdcc.scope.ScopeOwnerKind.GDCC;
import static gd.script.gdcc.type.GdFloatType.FLOAT;
import static gd.script.gdcc.type.GdFloatVectorType.VECTOR2;
import static gd.script.gdcc.type.GdFloatVectorType.VECTOR3;
import static gd.script.gdcc.type.GdIntType.INT;
import static gd.script.gdcc.type.GdNilType.NIL;
import static gd.script.gdcc.type.GdStringNameType.STRING_NAME;
import static gd.script.gdcc.type.GdStringType.STRING;
import static gd.script.gdcc.type.GdTransform2DType.TRANSFORM2D;
import static gd.script.gdcc.type.GdVariantType.VARIANT;
import static gd.script.gdcc.type.GdVoidType.VOID;
import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/// Exercises property and static access through public HIR publication.
interface HirPropertyStaticAdmissionCases {
    GdObjectType ACCESS_NODE = new GdObjectType("Node");
    GdObjectType ACCESS_NODE_2D = new GdObjectType("Node2D");
    GdObjectType ACCESS_OBJECT = new GdObjectType("Object");
    GdObjectType ACCESS_ENGINE = new GdObjectType("Engine");
    GdObjectType ACCESS_METADATA_NODE = new GdObjectType("AccessMetadataNode");

    @Test
    default void publishesEnginePropertiesAtTheirActualDeclaringOwner() throws IOException {
        var facts = extensionAccessFacts();
        acceptAccess(loadProperty(ACCESS_NODE, "name", STRING_NAME), facts);
        acceptAccess(storeProperty(ACCESS_NODE, "name", STRING_NAME), facts);
        acceptAccess(loadProperty(ACCESS_NODE_2D, "name", STRING_NAME), facts);
        acceptAccess(storeProperty(ACCESS_NODE_2D, "name", STRING_NAME), facts);
        acceptAccess(loadProperty(ACCESS_NODE_2D, "position", VECTOR2), facts);
        acceptAccess(storeProperty(ACCESS_NODE_2D, "position", VECTOR2), facts);
        rejectAccess(loadProperty(ACCESS_NODE, "position", VECTOR2), facts, "load_property", 2);

        var texture = new GdObjectType("Texture2D");
        acceptAccess(loadProperty(texture, "resource_path", STRING), facts);
        acceptAccess(storeProperty(texture, "resource_path", STRING), facts);
    }

    @Test
    default void publishesFixedIndexZeroWithoutAnExtraSsaOperand() throws IOException {
        var facts = extensionAccessFacts();
        var playlist = new GdObjectType("AudioStreamPlaylist");
        var stream = new GdObjectType("AudioStream");
        var load = loadProperty(playlist, "stream_0", stream);
        var store = storeProperty(playlist, "stream_0", stream);
        acceptAccess(load, facts);
        acceptAccess(store, facts);
        assertEquals(1, load.inputs().size());
        assertEquals(2, store.inputs().size());
    }

    @Test
    default void checksPropertyCompatibilityInTheCorrectDirectionWithoutImplicitConversion() throws IOException {
        var facts = extensionAccessFacts();
        acceptAccess(loadProperty(ACCESS_NODE, "process_mode", INT), facts);
        acceptAccess(storeProperty(ACCESS_NODE, "process_mode", INT), facts);
        acceptAccess(loadProperty(ACCESS_NODE, "owner", ACCESS_OBJECT), facts);
        acceptAccess(storeProperty(ACCESS_NODE, "owner", ACCESS_NODE_2D), facts);
        rejectAccess(loadProperty(ACCESS_NODE, "owner", ACCESS_NODE_2D), facts, "load_property", 2);
        rejectAccess(storeProperty(ACCESS_NODE, "owner", ACCESS_OBJECT), facts, "store_property", 2);
        rejectAccess(loadProperty(ACCESS_NODE, "name", STRING), facts, "load_property", 2);
        rejectAccess(storeProperty(ACCESS_NODE, "name", STRING), facts, "store_property", 2);
        rejectAccess(storeProperty(ACCESS_NODE, "name", VARIANT), facts, "store_property", 2);

        var explicit = accessBody(ACCESS_NODE, VARIANT);
        var converted = explicit.define("converted", STRING_NAME);
        explicit.append(new UnpackVariantInsn<>(converted, explicit.input(1)));
        explicit.append(new AssertObjectLiveInsn<>(explicit.input(0)));
        explicit.append(new StorePropertyInsn<>("name", explicit.input(0), new HirUse(converted.id())));
        acceptAccess(explicit, facts);

        var sprite = new GdObjectType("AnimatedSprite2D");
        rejectAccess(loadProperty(sprite, "autoplay", STRING_NAME), facts, "load_property", 2);
        rejectAccess(storeProperty(sprite, "autoplay", STRING_NAME), facts, "store_property", 2);

        var vorbis = new GdObjectType("AudioStreamOggVorbis");
        acceptAccess(loadProperty(vorbis, "packet_sequence", ACCESS_OBJECT), facts);
        rejectAccess(storeProperty(vorbis, "packet_sequence", new GdObjectType("OggPacketSequence")),
                facts, "store_property", 2);
        var camera = new GdObjectType("Camera2D");
        var viewport = new GdObjectType("Viewport");
        var viewportTarget = facts.findPropertyTarget(camera, "custom_viewport");
        assertNotNull(viewportTarget);
        assertNull(viewportTarget.getter());
        rejectAccess(storeProperty(camera, "custom_viewport", viewport), facts, "store_property", 2, "setter parameter");
        rejectAccess(loadProperty(camera, "custom_viewport", viewport), facts, "load_property", 2, "getter");
    }

    @Test
    default void builtinComponentsPermitReadOnlyWithoutAnObjectGuard() throws IOException {
        var facts = extensionAccessFacts();
        acceptAccess(loadProperty(VECTOR2, "x", FLOAT), facts);
        rejectAccess(loadProperty(VECTOR2, "x", INT), facts, "load_property", 1);
        rejectAccess(loadProperty(VECTOR2, "unknown_component", FLOAT), facts, "load_property", 1);
        rejectAccess(storeProperty(VECTOR2, "x", FLOAT), facts, "store_property", 1);
        rejectAccess(loadProperty(VARIANT, "x", FLOAT), facts, "load_property", 1);
        rejectAccess(storeProperty(VARIANT, "x", FLOAT), facts, "store_property", 1);
    }

    @Test
    default void enginePropertyReadAndWriteNeedIndependentAccessorProofs() throws IOException {
        var multiplayer = new GdObjectType("MultiplayerAPI");
        var shipped = extensionAccessFacts();
        acceptAccess(loadProperty(ACCESS_NODE, "multiplayer", multiplayer), shipped);
        rejectAccess(storeProperty(ACCESS_NODE, "multiplayer", multiplayer), shipped, "store_property", 2);

        var get = engineAccessor("read_payload", "int", 41, false, List.of());
        var set = engineAccessor("write_payload", null, 42, false, List.of(extensionArgument("int")));
        var good = enginePropertyFacts(payload(null, true, true), List.of(get, set));
        acceptAccess(loadProperty(ACCESS_METADATA_NODE, "payload", INT), good);
        acceptAccess(storeProperty(ACCESS_METADATA_NODE, "payload", INT), good);

        for (var methods : List.of(
                List.of(set),
                List.of(engineAccessor("read_payload", "int", 0, false, List.of()), set),
                List.of(engineAccessor("read_payload", "String", 41, false, List.of()), set),
                List.of(engineAccessor("read_payload", "int", 41, true, List.of()), set))) {
            var facts = enginePropertyFacts(payload(null, true, true), methods);
            rejectAccess(loadProperty(ACCESS_METADATA_NODE, "payload", INT), facts, "load_property", 2);
            acceptAccess(storeProperty(ACCESS_METADATA_NODE, "payload", INT), facts);
        }
        for (var methods : List.of(
                List.of(get),
                List.of(get, engineAccessor("write_payload", null, 0, false, List.of(extensionArgument("int")))),
                List.of(get, engineAccessor("write_payload", "int", 42, false, List.of(extensionArgument("int")))),
                List.of(get, engineAccessor("write_payload", null, 42, false, List.of(extensionArgument("float")))))) {
            var facts = enginePropertyFacts(payload(null, true, true), methods);
            acceptAccess(loadProperty(ACCESS_METADATA_NODE, "payload", INT), facts);
            rejectAccess(storeProperty(ACCESS_METADATA_NODE, "payload", INT), facts, "store_property", 2);
        }

        var disabledRead = enginePropertyFacts(payload(null, false, true), List.of(get, set));
        rejectAccess(loadProperty(ACCESS_METADATA_NODE, "payload", INT), disabledRead, "load_property", 2);
        acceptAccess(storeProperty(ACCESS_METADATA_NODE, "payload", INT), disabledRead);
        var disabledWrite = enginePropertyFacts(payload(null, true, false), List.of(get, set));
        acceptAccess(loadProperty(ACCESS_METADATA_NODE, "payload", INT), disabledWrite);
        rejectAccess(storeProperty(ACCESS_METADATA_NODE, "payload", INT), disabledWrite, "store_property", 2);

        var wrongIndexShape = enginePropertyFacts(payload(0, true, true), List.of(get, set));
        rejectAccess(loadProperty(ACCESS_METADATA_NODE, "payload", INT), wrongIndexShape, "load_property", 2);
        rejectAccess(storeProperty(ACCESS_METADATA_NODE, "payload", INT), wrongIndexShape, "store_property", 2);
    }

    @Test
    default void anAccessorOnTheReceiverSubclassCannotProveAnEngineParentProperty() throws IOException {
        var parent = engineClass("AccessMetadataNode", "Object", List.of(payload(null, true, true)), List.of());
        var child = engineClass("AccessAccessorChild", parent.name(), List.of(), List.of(
                engineAccessor("read_payload", "int", 41, false, List.of()),
                engineAccessor("write_payload", null, 42, false, List.of(extensionArgument("int")))));
        var facts = HirInstructionFacts.fromClassRegistry(extendedAccessRegistry(List.of(parent, child), List.of(), List.of()));
        var receiver = new GdObjectType(child.name());
        rejectAccess(loadProperty(receiver, "payload", INT), facts, "load_property", 2);
        rejectAccess(storeProperty(receiver, "payload", INT), facts, "store_property", 2);
    }

    @Test
    default void propertyAndAccessorOwnersMustAgreeForTheExistingEngineWrapper() throws IOException {
        var aimModifier = new GdObjectType("AimModifier3D");
        var shipped = extensionAccessFacts();
        rejectAccess(loadProperty(aimModifier, "setting_count", INT), shipped, "load_property", 2, "receiver ABI");
        rejectAccess(storeProperty(aimModifier, "setting_count", INT), shipped, "store_property", 2, "receiver ABI");

        var parent = engineClass("AccessAccessorOwner", "Object", List.of(), List.of(
                engineAccessor("read_payload", "int", 41, false, List.of()),
                engineAccessor("write_payload", null, 42, false, List.of(extensionArgument("int")))));
        var child = engineClass("AccessPropertyOwner", parent.name(), List.of(payload(null, true, true)), List.of());
        var mismatched = HirInstructionFacts.fromClassRegistry(
                extendedAccessRegistry(List.of(parent, child), List.of(), List.of()));
        var receiver = new GdObjectType(child.name());
        rejectAccess(loadProperty(receiver, "payload", INT), mismatched, "load_property", 2, "receiver ABI");
        rejectAccess(storeProperty(receiver, "payload", INT), mismatched, "store_property", 2, "receiver ABI");

        var sameOwner = engineClass(parent.name(), parent.inherits(), child.properties(), parent.methods());
        var inherited = engineClass(child.name(), parent.name(), List.of(), List.of());
        var matched = HirInstructionFacts.fromClassRegistry(
                extendedAccessRegistry(List.of(sameOwner, inherited), List.of(), List.of()));
        acceptAccess(loadProperty(receiver, "payload", INT), matched);
        acceptAccess(storeProperty(receiver, "payload", INT), matched);
    }

    @Test
    default void rejectsGdccAccessorContextAndDoesNotFallBackToTheEngineParent() throws IOException {
        var registry = new ClassRegistry(ExtensionApiLoader.loadDefault());
        var child = new LirClassDef("AccessScriptChild", "Node");
        var receiver = new GdObjectType(child.getName());
        var property = new LirPropertyDef("name", STRING_NAME);
        property.setGetterFunc("read_name");
        property.setSetterFunc("write_name");
        child.addProperty(property);

        var getter = scriptAccessor("read_name", receiver, STRING_NAME);
        assertNotNull(getter.createAndAddVariable("out", STRING_NAME));
        getter.addBasicBlock(new LirBasicBlock("entry", List.of(
                LoadPropertyInsn.lir("out", "name", "self"), ReturnInsn.lir("out"))));
        child.addFunction(getter);
        var setter = scriptAccessor("write_name", receiver, VOID);
        setter.addParameter(new LirParameterDef("value", STRING_NAME, null, setter));
        setter.addBasicBlock(new LirBasicBlock("entry", List.of(
                StorePropertyInsn.lir("name", "self", "value"), ReturnInsn.lir(null))));
        child.addFunction(setter);
        registry.addGdccClass(child);

        var facts = HirInstructionFacts.fromClassRegistry(registry);
        acceptAccess(loadProperty(ACCESS_NODE, "name", STRING_NAME), facts);
        acceptAccess(storeProperty(ACCESS_NODE, "name", STRING_NAME), facts);
        var read = namedAccessBody("read_name", STRING_NAME, receiver);
        var loaded = read.define("result", STRING_NAME);
        read.append(new AssertObjectLiveInsn<>(read.input(0)));
        read.append(new LoadPropertyInsn<>(loaded, "name", read.input(0)));
        read.function().setTerminator(read.entry(), new ReturnInsn<>(new HirUse(loaded.id())));
        rejectAccess(read, facts, "load_property", 2);
        var write = namedAccessBody("write_name", VOID, receiver, STRING_NAME);
        write.append(new AssertObjectLiveInsn<>(write.input(0)));
        write.append(new StorePropertyInsn<>("name", write.input(0), write.input(1)));
        rejectAccess(write, facts, "store_property", 2);
    }

    @Test
    default void propertyAccessDoesNotFallBackOnUnknownNamesOrOwners() throws IOException {
        var facts = extensionAccessFacts();
        for (var name : List.of(" name", "unknown_property")) {
            rejectAccess(loadProperty(ACCESS_NODE, name, STRING_NAME), facts, "load_property", 2);
            rejectAccess(storeProperty(ACCESS_NODE, name, STRING_NAME), facts, "store_property", 2);
        }
        var unknown = new GdObjectType("AccessMissingOwner");
        rejectAccess(loadProperty(unknown, "name", STRING_NAME), facts, "load_property", 2);
        rejectAccess(storeProperty(unknown, "name", STRING_NAME), facts, "store_property", 2);
        rejectAccess(loadProperty(ACCESS_NODE, "name", STRING_NAME), HirInstructionFacts.empty(), "load_property", 2);
        rejectAccess(storeProperty(ACCESS_NODE, "name", STRING_NAME), HirInstructionFacts.empty(), "store_property", 2);
    }

    @Test
    default void enginePropertyReadsAndWritesNeedAnAdjacentSameValueGuard() throws IOException {
        var facts = extensionAccessFacts();
        for (var write : List.of(false, true)) {
            var opcode = write ? "store_property" : "load_property";
            var missing = accessBody(ACCESS_NODE, STRING_NAME, ACCESS_NODE);
            missing.append(nodeNameAccess(missing, write));
            rejectAccess(missing, facts, opcode, 1, "assert_object_live");

            var wrong = accessBody(ACCESS_NODE, STRING_NAME, ACCESS_NODE);
            wrong.append(new AssertObjectLiveInsn<>(wrong.input(2)));
            wrong.append(nodeNameAccess(wrong, write));
            rejectAccess(wrong, facts, opcode, 2, "assert_object_live");

            var predecessor = accessBody(ACCESS_NODE, STRING_NAME);
            var next = predecessor.function().allocateBlock("next");
            predecessor.function().addBlock(next, List.of());
            predecessor.append(new AssertObjectLiveInsn<>(predecessor.input(0)));
            predecessor.function().setTerminator(predecessor.entry(), new GotoInsn<>(new HirEdge(next, List.of())));
            predecessor.function().appendInstruction(next, nodeNameAccess(predecessor, write));
            predecessor.function().setTerminator(next, new ReturnInsn<>(null));
            assertAccessDiagnostic(predecessor, facts, "next", opcode, 1, "assert_object_live");

            var interrupted = accessBody(ACCESS_NODE, STRING_NAME);
            var guard = new AssertObjectLiveInsn<>(interrupted.input(0));
            var call = new CallMethodInsn<>(null, "queue_free", interrupted.input(0), List.of());
            var property = nodeNameAccess(interrupted, write);
            interrupted.append(guard);
            interrupted.append(call);
            interrupted.append(property);
            rejectAccess(interrupted, facts, opcode, 3, "assert_object_live");
            interrupted.function().insertInstruction(interrupted.entry(), 2, guard);
            acceptAccess(interrupted, facts);
            assertEquals(List.of(guard, call, guard, property), interrupted.instructions());
        }
    }

    @Test
    default void propertyAndStaticLoadsRequireAResult() throws IOException {
        var facts = extensionAccessFacts();
        rejectAccess(loadProperty(ACCESS_NODE, "name", null), facts, "load_property", 2, "result");
        rejectAccess(loadStatic("@GlobalScope", "Engine", null), facts, "load_static", 1, "result");
    }

    @Test
    default void publishesEachReadOnlyStaticRouteWithoutGrantingWriteAccess() throws IOException {
        var registry = extendedAccessRegistry(List.of(),
                List.of(new ExtensionGlobalConstant("ACCESS_WIDE_CONSTANT", 1L << 42, false)), List.of());
        var facts = HirInstructionFacts.fromClassRegistry(registry);
        for (var target : List.of(
                new StaticRead("@GlobalScope", "Engine", ACCESS_ENGINE, SINGLETON),
                new StaticRead("@GlobalScope", "ACCESS_WIDE_CONSTANT", INT, GLOBAL_INT),
                new StaticRead("Error", "OK", INT, GLOBAL_ENUM),
                new StaticRead("Variant.Type", "TYPE_NIL", INT, GLOBAL_ENUM),
                new StaticRead("Vector3", "BACK", VECTOR3, BUILTIN_CONSTANT),
                new StaticRead("Transform2D", "IDENTITY", TRANSFORM2D, BUILTIN_CONSTANT),
                new StaticRead("Vector2", "AXIS_X", INT, BUILTIN_ENUM),
                new StaticRead("Node2D", "NOTIFICATION_ENTER_TREE", INT, ENGINE_CONSTANT),
                new StaticRead("Node2D", "PROCESS_MODE_INHERIT", INT, ENGINE_ENUM))) {
            acceptAccess(loadStatic(target.owner(), target.member(), target.type()), facts);
            var resolved = facts.findStaticAccessTarget(target.owner(), target.member());
            assertNotNull(resolved);
            assertEquals(target.kind(), resolved.kind());
            assertFalse(resolved.isWritable());
            rejectAccess(loadStatic(target.owner(), target.member(), STRING), facts, "load_static", 1);
            rejectAccess(storeStatic(target.owner(), target.member(), target.type()), facts, "store_static", 1);
        }
    }

    @Test
    default void singletonLookupUsesTheMetadataNameAndDeclaredTypeSeparately() throws IOException {
        var facts = HirInstructionFacts.fromClassRegistry(extendedAccessRegistry(List.of(), List.of(), List.of(
                new ExtensionSingleton("AccessSingleton", "Node"),
                new ExtensionSingleton("AccessInvalidSingleton", "AccessMissingOwner"),
                new ExtensionSingleton("AccessInvalidScalarSingleton", "int"))));
        acceptAccess(loadStatic("@GlobalScope", "AccessSingleton", ACCESS_NODE), facts);
        acceptAccess(loadStatic("@GlobalScope", "AccessSingleton", ACCESS_OBJECT), facts);
        rejectAccess(loadStatic("@GlobalScope", "AccessSingleton", ACCESS_NODE_2D), facts, "load_static", 1);
        rejectAccess(loadStatic("@GlobalScope", "Node", ACCESS_NODE), facts, "load_static", 1);
        rejectAccess(loadStatic("Node", "AccessSingleton", ACCESS_NODE), facts, "load_static", 1);
        rejectAccess(loadStatic("@GlobalScope", "AccessInvalidSingleton", ACCESS_NODE), facts, "load_static", 1);
        rejectAccess(loadStatic("@GlobalScope", "AccessInvalidScalarSingleton", INT), facts, "load_static", 1);
        rejectAccess(storeStatic("@GlobalScope", "AccessSingleton", ACCESS_NODE), facts, "store_static", 1);
    }

    @Test
    default void nearestStaticDeclarationWinsButAnInstanceNameDoesNotHideStaticStorage() throws IOException {
        var registry = new ClassRegistry(ExtensionApiLoader.loadDefault());
        var base = new LirClassDef("AccessStaticBase", "Node");
        var instanceShadow = new LirClassDef("AccessInstanceShadow", base.getName());
        var staticShadow = new LirClassDef("AccessStaticShadow", base.getName());
        addAccessField(base, "count", INT, true);
        addAccessField(base, "node", ACCESS_NODE, true);
        addAccessField(instanceShadow, "count", STRING, false);
        addAccessField(instanceShadow, "instance_only", INT, false);
        addAccessField(staticShadow, "count", STRING, true);
        registry.addGdccClass(base);
        registry.addGdccClass(instanceShadow, "AccessSourceAlias");
        registry.addGdccClass(staticShadow);
        var facts = HirInstructionFacts.fromClassRegistry(registry);

        acceptAccess(loadStatic(base.getName(), "count", INT), facts);
        acceptAccess(storeStatic(base.getName(), "count", INT), facts);
        var inherited = facts.findStaticAccessTarget(instanceShadow.getName(), "count");
        assertNotNull(inherited);
        assertEquals(instanceShadow.getName(), inherited.startOwner());
        assertEquals(base.getName(), inherited.declaringOwner());
        assertEquals(GDCC_FIELD, inherited.kind());
        assertTrue(inherited.isWritable());
        acceptAccess(loadStatic(instanceShadow.getName(), "count", INT), facts);
        var write = storeStatic(instanceShadow.getName(), "count", INT);
        acceptAccess(write, facts);
        assertEquals(List.of(new StoreStaticInsn<>(instanceShadow.getName(), "count", write.input(0))), write.instructions());
        acceptAccess(loadStatic(instanceShadow.getName(), "node", ACCESS_OBJECT), facts);
        acceptAccess(storeStatic(instanceShadow.getName(), "node", ACCESS_NODE_2D), facts);

        acceptAccess(loadStatic(staticShadow.getName(), "count", STRING), facts);
        acceptAccess(storeStatic(staticShadow.getName(), "count", STRING), facts);
        rejectAccess(loadStatic(staticShadow.getName(), "count", INT), facts, "load_static", 1);
        rejectAccess(storeStatic(staticShadow.getName(), "count", INT), facts, "store_static", 1);
        rejectAccess(loadStatic(instanceShadow.getName(), "instance_only", INT), facts, "load_static", 1);
        rejectAccess(storeStatic(instanceShadow.getName(), "instance_only", INT), facts, "store_static", 1);
        rejectAccess(storeStatic(instanceShadow.getName(), "node", ACCESS_OBJECT), facts, "store_static", 1);
        rejectAccess(storeStatic(base.getName(), "count", VARIANT), facts, "store_static", 1);
        for (var owner : List.of("AccessSourceAlias", " AccessStaticBase", "AccessMissingOwner")) {
            rejectAccess(loadStatic(owner, "count", INT), facts, "load_static", 1);
            rejectAccess(storeStatic(owner, "count", INT), facts, "store_static", 1);
        }
        rejectAccess(loadStatic(base.getName(), " count", INT), facts, "load_static", 1);
        rejectAccess(storeStatic(base.getName(), "unknown", INT), facts, "store_static", 1);
        rejectAccess(loadStatic(base.getName(), "count", INT), HirInstructionFacts.empty(), "load_static", 1);
        rejectAccess(storeStatic(base.getName(), "count", INT), HirInstructionFacts.empty(), "store_static", 1);
    }

    @Test
    default void unnamedSetterDoesNotPoisonAValidGetterOrEscapeAsAnNpe() throws IOException {
        var getter = engineAccessor("read_payload", "int", 41, false, List.of());
        var setter = engineAccessor("write_payload", null, 42, false, List.of(extensionArgument("int")));
        var good = enginePropertyFacts(payload(null, true, true), List.of(getter, setter));
        assertTrue(finishProperty(false).finish(good).isFrozen());
        assertTrue(finishProperty(true).finish(good).isFrozen());

        var broken = engineAccessor("write_payload", null, 42, false,
                List.of(new ExtensionFunctionArgument(null, "int", null, null)));
        var facts = enginePropertyFacts(payload(null, true, true), List.of(getter, broken));
        assertAll(
                () -> assertTrue(finishProperty(false).finish(facts).isFrozen()),
                () -> rejectFinish(finishProperty(true), facts, "store_property", 2, "setter"));
    }

    @Test
    default void staticStorageDoesNotPassAnOpaqueStartOrSkipAnOpaqueStaticDeclaration() throws IOException {
        var registry = new ClassRegistry(ExtensionApiLoader.loadDefault());
        var base = new LirClassDef("AccessStorageBase", "Object");
        addAccessField(base, "count", INT, true);
        var lirMiddle = new LirClassDef("AccessLirMiddle", base.getName());
        addAccessField(lirMiddle, "count", STRING, false);
        var lirStart = new LirClassDef("AccessLirStart", lirMiddle.getName());
        var opaqueStart = new OpaqueAccessClass("AccessOpaqueStart", base.getName(), List.of());
        var misplacedField = new LirPropertyDef("count", STRING);
        misplacedField.setStatic(true);
        var opaqueMiddle = new OpaqueAccessClass("AccessOpaqueMiddle", base.getName(), List.of(misplacedField));
        var throughOpaque = new LirClassDef("AccessThroughOpaque", opaqueMiddle.className());
        for (var owner : List.of(base, lirMiddle, lirStart, opaqueStart, opaqueMiddle, throughOpaque)) {
            registry.addGdccClass(owner);
        }
        var facts = HirInstructionFacts.fromClassRegistry(registry);
        assertTrue(finishStatic(lirStart.getName(), "count", INT, false).finish(facts).isFrozen());
        assertTrue(finishStatic(lirStart.getName(), "count", INT, true).finish(facts).isFrozen());
        assertAll(
                () -> rejectFinish(finishStatic(opaqueStart.className(), "count", INT, false), facts, "load_static", 1),
                () -> rejectFinish(finishStatic(opaqueStart.className(), "count", INT, true), facts, "store_static", 1),
                () -> rejectFinish(finishStatic(throughOpaque.getName(), "count", INT, false), facts, "load_static", 1),
                () -> rejectFinish(finishStatic(throughOpaque.getName(), "count", INT, true), facts, "store_static", 1),
                () -> rejectFinish(finishStatic(throughOpaque.getName(), "count", STRING, false), facts, "load_static", 1),
                () -> rejectFinish(finishStatic(throughOpaque.getName(), "count", STRING, true), facts, "store_static", 1));
    }

    @Test
    default void opaqueStaticStorageBlocksTheLookupBeforeItsTypeIsRead() throws IOException {
        var registry = new ClassRegistry(ExtensionApiLoader.loadDefault());
        var base = new LirClassDef("AccessReadableBase", "Object");
        addAccessField(base, "count", INT, true);
        var reads = new AtomicInteger();
        var opaque = new OpaqueAccessClass("AccessUnreadableMiddle", base.getName(),
                List.of(new UnreadableStaticField("count", reads)));
        var start = new LirClassDef("AccessUnreadableStart", opaque.className());
        for (var owner : List.of(base, opaque, start)) {
            registry.addGdccClass(owner);
        }
        var facts = HirInstructionFacts.fromClassRegistry(registry);
        assertTrue(finishStatic(base.getName(), "count", INT, false).finish(facts).isFrozen());
        assertTrue(finishStatic(base.getName(), "count", INT, true).finish(facts).isFrozen());
        assertEquals(0, reads.get());

        assertAll(
                () -> rejectFinish(finishStatic(start.getName(), "count", INT, false),
                        facts, "load_static", 1, "no verified static target"),
                () -> rejectFinish(finishStatic(start.getName(), "count", INT, true),
                        facts, "store_static", 1, "no verified static target"),
                () -> assertEquals(0, reads.get(), "Opaque field type must not be read"));
    }

    @Test
    default void builtinConstantsRequireTheRawTypeAcceptedByTheMaterializer() throws IOException {
        var shipped = ExtensionApiLoader.loadDefault();
        var builtins = shipped.builtinClasses().stream().map(builtin -> {
            if (!"int".equals(builtin.name())) {
                return builtin;
            }
            return new ExtensionBuiltinClass(builtin.name(), builtin.isKeyed(), builtin.hasDestructor(),
                    builtin.indexingReturnType(), builtin.operators(), builtin.methods(), builtin.enums(),
                    builtin.constructors(), builtin.members(), List.of(
                    new ExtensionBuiltinClass.ConstantInfo("ACCESS_INT_ZERO", "int", "0"),
                    new ExtensionBuiltinClass.ConstantInfo("ACCESS_ENUM_ZERO", "enum::Error", "0")));
        }).toList();
        var facts = HirInstructionFacts.fromClassRegistry(new ClassRegistry(new ExtensionAPI(shipped.header(),
                shipped.builtinClassSizes(), shipped.builtinClassMemberOffsets(), shipped.globalConstants(),
                shipped.globalEnums(), shipped.utilityFunctions(), builtins, shipped.classes(), shipped.singletons(),
                shipped.nativeStructures())));
        assertTrue(finishStatic("int", "ACCESS_INT_ZERO", INT, false).finish(facts).isFrozen());
        assertTrue(finishStatic("Error", "OK", INT, false).finish(facts).isFrozen());
        rejectFinish(finishStatic("int", "ACCESS_ENUM_ZERO", INT, false), facts, "load_static", 1);
    }

    @Test
    default void nilIsNotAStaticStorageTypeEvenWithCustomFacts() throws IOException {
        var registry = new ClassRegistry(ExtensionApiLoader.loadDefault());
        var owner = new LirClassDef("AccessNilOwner", "Object");
        addAccessField(owner, "count", INT, true);
        addAccessField(owner, "nil_value", NIL, true);
        registry.addGdccClass(owner);
        var registryFacts = HirInstructionFacts.fromClassRegistry(registry);
        var customFacts = new StaticFieldFacts(owner.getName());
        for (var facts : List.of(registryFacts, customFacts)) {
            assertTrue(finishStatic(owner.getName(), "count", INT, false).finish(facts).isFrozen());
            assertTrue(finishStatic(owner.getName(), "count", INT, true).finish(facts).isFrozen());
        }
        assertAll(
                () -> rejectFinish(finishStatic(owner.getName(), "nil_value", NIL, false),
                        registryFacts, "load_static", 1),
                () -> rejectFinish(finishStatic(owner.getName(), "nil_value", NIL, true),
                        registryFacts, "store_static", 1),
                () -> rejectFinish(finishStatic(owner.getName(), "nil_value", NIL, false),
                        customFacts, "load_static", 1, "declaration type"),
                () -> rejectFinish(finishStatic(owner.getName(), "nil_value", NIL, true),
                        customFacts, "store_static", 1, "declaration type"));
    }

    private static HirFunctionBuilder finishProperty(boolean write) {
        var body = finishBody(write ? List.of(ACCESS_METADATA_NODE, INT) : List.of(ACCESS_METADATA_NODE));
        var receiver = body.inputs().getFirst();
        body.append(new AssertObjectLiveInsn<>(receiver));
        body.append(write ? new StorePropertyInsn<>("payload", receiver, body.inputs().getLast())
                : new LoadPropertyInsn<>(body.result(INT), "payload", receiver));
        return body.builder();
    }

    private static HirFunctionBuilder finishStatic(String owner, String name, GdType type, boolean write) {
        var body = finishBody(write ? List.of(type) : List.of());
        body.append(write ? new StoreStaticInsn<>(owner, name, body.inputs().getFirst())
                : new LoadStaticInsn<>(body.result(type), owner, name));
        return body.builder();
    }

    private static FinishBody finishBody(List<GdType> types) {
        var builder = new HirFunctionBuilder("finishAccess", new HirFunctionSignature(types, VOID));
        var entry = builder.allocateBlock("entry");
        var params = new ArrayList<HirDef>();
        for (var type : types) {
            params.add(new HirDef(builder.allocateValue("arg" + params.size()), type));
        }
        builder.addBlock(entry, params);
        builder.setEntryBlock(entry);
        builder.setTerminator(entry, new ReturnInsn<>(null));
        return new FinishBody(builder, entry, params.stream().map(def -> new HirUse(def.id())).toList());
    }

    private static void rejectFinish(HirFunctionBuilder builder, HirInstructionFacts facts, String opcode,
                                     int instruction, String... details) {
        var failure = assertThrows(InvalidHirFunctionException.class, () -> builder.finish(facts));
        assertFalse(builder.takeEditableFunction().isFrozen());
        assertDiagnosticText(failure, "finishAccess", "entry", opcode, instruction, details);
    }

    private static HirInstructionFacts extensionAccessFacts() throws IOException {
        return HirInstructionFacts.fromClassRegistry(new ClassRegistry(ExtensionApiLoader.loadDefault()));
    }

    private static HirInstructionFacts enginePropertyFacts(PropertyInfo property, List<ClassMethod> methods)
            throws IOException {
        var declaration = engineClass(ACCESS_METADATA_NODE.className(), "Object", List.of(property), methods);
        return HirInstructionFacts.fromClassRegistry(extendedAccessRegistry(List.of(declaration), List.of(), List.of()));
    }

    private static ClassRegistry extendedAccessRegistry(List<ExtensionGdClass> classes,
                                                        List<ExtensionGlobalConstant> constants,
                                                        List<ExtensionSingleton> singletons) throws IOException {
        var shipped = ExtensionApiLoader.loadDefault();
        return new ClassRegistry(new ExtensionAPI(shipped.header(), shipped.builtinClassSizes(),
                shipped.builtinClassMemberOffsets(), joined(shipped.globalConstants(), constants), shipped.globalEnums(),
                shipped.utilityFunctions(), shipped.builtinClasses(), joined(shipped.classes(), classes),
                joined(shipped.singletons(), singletons), shipped.nativeStructures()));
    }

    private static <T> List<T> joined(List<T> existing, List<T> extra) {
        var joined = new ArrayList<>(existing);
        joined.addAll(extra);
        return List.copyOf(joined);
    }

    private static ExtensionGdClass engineClass(String name, String parent, List<PropertyInfo> properties,
                                                List<ClassMethod> methods) {
        return new ExtensionGdClass(name, false, true, parent, "core", List.of(), methods, List.of(), properties, List.of());
    }

    private static PropertyInfo payload(@Nullable Integer index, boolean readable, boolean writable) {
        return new PropertyInfo("payload", "int", readable, writable, "", "read_payload", "write_payload", index);
    }

    private static ClassMethod engineAccessor(String name, @Nullable String result, long hash, boolean isStatic,
                                              List<ExtensionFunctionArgument> arguments) {
        return new ClassMethod(name, false, false, isStatic, false, hash, List.of(),
                result == null ? null : new ClassMethod.ClassMethodReturn(result), arguments);
    }

    private static ExtensionFunctionArgument extensionArgument(String type) {
        return new ExtensionFunctionArgument("value", type, null, null);
    }

    private static LirFunctionDef scriptAccessor(String name, GdObjectType receiver, GdType output) {
        var accessor = new LirFunctionDef(name, "entry");
        accessor.setReturnType(output);
        accessor.addParameter(new LirParameterDef("self", receiver, null, accessor));
        return accessor;
    }

    private static void addAccessField(LirClassDef owner, String name, GdType type, boolean isStatic) {
        var field = new LirPropertyDef(name, type);
        field.setStatic(isStatic);
        owner.addProperty(field);
    }

    private static AccessBody loadProperty(GdType receiver, String name, @Nullable GdType output) {
        var body = accessBody(receiver);
        guardObject(body, receiver);
        var result = output == null ? null : body.define("result", output);
        body.append(new LoadPropertyInsn<>(result, name, body.input(0)));
        return body;
    }

    private static AccessBody storeProperty(GdType receiver, String name, GdType value) {
        var body = accessBody(receiver, value);
        guardObject(body, receiver);
        body.append(new StorePropertyInsn<>(name, body.input(0), body.input(1)));
        return body;
    }

    private static void guardObject(AccessBody body, GdType receiver) {
        if (receiver instanceof GdObjectType) {
            body.append(new AssertObjectLiveInsn<>(body.input(0)));
        }
    }

    private static HirInstruction<Hir> nodeNameAccess(AccessBody body, boolean write) {
        return write
                ? new StorePropertyInsn<>("name", body.input(0), body.input(1))
                : new LoadPropertyInsn<>(body.define("result", STRING_NAME), "name", body.input(0));
    }

    private static AccessBody loadStatic(String owner, String name, @Nullable GdType output) {
        var body = accessBody();
        var result = output == null ? null : body.define("result", output);
        body.append(new LoadStaticInsn<>(result, owner, name));
        return body;
    }

    private static AccessBody storeStatic(String owner, String name, GdType value) {
        var body = accessBody(value);
        body.append(new StoreStaticInsn<>(owner, name, body.input(0)));
        return body;
    }

    private static AccessBody accessBody(GdType... types) {
        return namedAccessBody("accessFixture", VOID, types);
    }

    private static AccessBody namedAccessBody(String name, GdType returnType, GdType... types) {
        var function = HirFunction.create(name, new HirFunctionSignature(List.of(types), returnType));
        var entry = function.allocateBlock("entry");
        var parameters = new ArrayList<HirDef>(types.length);
        for (var type : types) {
            var param = parameters.isEmpty() && type instanceof GdObjectType ? "self" : "arg" + parameters.size();
            parameters.add(new HirDef(function.allocateValue(param), type));
        }
        function.addBlock(entry, parameters);
        function.setEntryBlock(entry);
        if (returnType == VOID) {
            function.setTerminator(entry, new ReturnInsn<>(null));
        }
        return new AccessBody(function, entry, parameters.stream().map(def -> new HirUse(def.id())).toList());
    }

    private static void acceptAccess(AccessBody body, HirInstructionFacts facts) {
        assertSame(body.function(), body.function().freeze(facts));
        assertTrue(body.function().isFrozen());
        switch (body.instructions().getLast()) {
            case LoadPropertyInsn<Hir> load -> assertNotNull(load.result());
            case LoadStaticInsn<Hir> load -> assertNotNull(load.result());
            case StorePropertyInsn<Hir> store -> assertNull(store.result());
            case StoreStaticInsn<Hir> store -> assertNull(store.result());
            default -> throw new AssertionError("Expected a property or static access");
        }
    }

    private static void rejectAccess(AccessBody body, HirInstructionFacts facts, String opcode, int instruction,
                                     String... details) {
        assertAccessDiagnostic(body, facts, "entry", opcode, instruction, details);
    }

    private static void assertAccessDiagnostic(AccessBody body, HirInstructionFacts facts, String block, String opcode,
                                               int instruction, String... details) {
        var failure = assertThrows(InvalidHirFunctionException.class, () -> body.function().freeze(facts));
        assertFalse(body.function().isFrozen());
        assertDiagnosticText(failure, body.function().name(), block, opcode, instruction, details);
    }

    private static void assertDiagnosticText(InvalidHirFunctionException failure, String function, String block,
                                              String opcode, int instruction, String... details) {
        var message = failure.getMessage();
        assertNotNull(message);
        for (var fragment : List.of("Function '" + function + "'", "block '" + block + "'",
                "instruction " + instruction + " (" + opcode + ")")) {
            assertTrue(message.contains(fragment), () -> "Missing '" + fragment + "' in: " + message);
        }
        for (var fragment : details) {
            assertTrue(message.contains(fragment), () -> "Missing '" + fragment + "' in: " + message);
        }
    }

    /// @param function the editable HIR function
    /// @param entry    the placement of the instruction under test
    /// @param inputs   uses of the entry parameters, in order
    record AccessBody(HirFunction function, BlockId entry, List<HirUse> inputs) {
        HirUse input(int index) {
            return inputs.get(index);
        }

        HirDef define(String name, GdType type) {
            return new HirDef(function.allocateValue(name), type);
        }

        void append(HirInstruction<Hir> instruction) {
            function.appendInstruction(entry, instruction);
        }

        List<HirInstruction<Hir>> instructions() {
            return function.blocks().getFirst().instructions();
        }
    }

    /// @param owner  the exact queried owner
    /// @param member the actual readonly member name
    /// @param type   the member's declared value type
    /// @param kind   the source route that proves the readonly declaration
    record StaticRead(String owner, String member, GdType type, StaticAccessKind kind) {
    }

    /// @param builder the public function builder to finish
    /// @param entry the block containing the access under test
    /// @param inputs the entry parameters as SSA uses
    record FinishBody(HirFunctionBuilder builder, BlockId entry, List<HirUse> inputs) {
        void append(HirInstruction<Hir> instruction) {
            builder.appendInstruction(entry, instruction);
        }

        HirDef result(GdType type) {
            return new HirDef(builder.allocateValue("result"), type);
        }
    }

    /// A registry declaration with a GDCC identity but no LIR storage representation.
    ///
    /// @param className the canonical registry name
    /// @param parent the exact superclass
    /// @param fields properties visible through the existing class interface
    record OpaqueAccessClass(String className, String parent, List<? extends PropertyDef> fields) implements ClassDef {
        @Override
        public @NotNull String getName() { return className; }

        @Override
        public @NotNull String getSuperName() { return parent; }

        @Override
        public boolean isAbstract() { return false; }

        @Override
        public boolean isTool() { return false; }

        @Override
        public @NotNull Map<String, String> getAnnotations() { return Map.of(); }

        @Override
        public boolean hasAnnotation(@NotNull String key) { return false; }

        @Override
        public @Nullable String getAnnotation(@NotNull String key) { return null; }

        @Override
        public @NotNull List<SignalDef> getSignals() { return List.of(); }

        @Override
        public @NotNull List<? extends PropertyDef> getProperties() { return fields; }

        @Override
        public @NotNull List<FunctionDef> getFunctions() { return List.of(); }

        @Override
        public boolean hasFunction(@NotNull String functionName) { return false; }

        @Override
        public boolean isGdccClass() { return true; }
    }

    /// @param name the field name exposed even though its storage type cannot be read
    /// @param reads the observed number of attempts to read the storage type
    record UnreadableStaticField(String name, AtomicInteger reads) implements PropertyDef {
        @Override
        public @NotNull String getName() { return name; }

        @Override
        public @NotNull GdType getType() {
            reads.incrementAndGet();
            throw new UnsupportedOperationException("Opaque static field has no readable type");
        }

        @Override
        public boolean isStatic() { return true; }

        @Override
        public @Nullable String getInitFunc() { return null; }

        @Override
        public @Nullable String getGetterFunc() { return null; }

        @Override
        public @Nullable String getSetterFunc() { return null; }

        @Override
        public @NotNull Map<String, String> getAnnotations() { return Map.of(); }
    }

    /// @param owner the GDCC owner of these synthetic static storage facts
    record StaticFieldFacts(String owner) implements HirInstructionFacts {
        @Override
        public boolean isAmbiguousTypeName(@NotNull String canonicalName) {
            return false;
        }

        @Override
        public @Nullable ObjectClass findObjectClass(@NotNull String canonicalName) {
            if (owner.equals(canonicalName)) {
                return new ObjectClass(GDCC, "Object", false, true);
            }
            return "Object".equals(canonicalName) ? new ObjectClass(ENGINE, "", false, false) : null;
        }

        @Override
        public @Nullable String findObjectSuperclass(@NotNull String canonicalName) {
            var declaration = findObjectClass(canonicalName);
            return declaration == null ? null : declaration.superName();
        }

        @Override
        public @Nullable StaticAccessTarget findStaticAccessTarget(@NotNull String startOwner, @NotNull String name) {
            if (!owner.equals(startOwner)) {
                return null;
            }
            return switch (name) {
                case "count" -> new StaticAccessTarget(owner, owner, GDCC_FIELD, INT, true);
                case "nil_value" -> new StaticAccessTarget(owner, owner, GDCC_FIELD, NIL, true);
                default -> null;
            };
        }

        @Override
        public @Nullable GdType resolveUnaryOperatorReturnType(@NotNull GodotOperator op, @NotNull GdType operand) {
            return null;
        }

        @Override
        public @Nullable GdType resolveBinaryOperatorReturnType(
                @NotNull GodotOperator op, @NotNull GdType left, @NotNull GdType right) {
            return null;
        }
    }
}
