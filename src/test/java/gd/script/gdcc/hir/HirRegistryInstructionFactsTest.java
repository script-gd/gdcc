package gd.script.gdcc.hir;

import gd.script.gdcc.exception.InvalidHirFunctionException;
import gd.script.gdcc.gdextension.ExtensionAPI;
import gd.script.gdcc.gdextension.ExtensionApiLoader;
import gd.script.gdcc.gdextension.ExtensionBuiltinClass;
import gd.script.gdcc.gdextension.ExtensionFunctionArgument;
import gd.script.gdcc.gdextension.ExtensionGdClass;
import gd.script.gdcc.gdextension.ExtensionGdClass.PropertyInfo;
import gd.script.gdcc.gdextension.ExtensionGdClass.SignalInfo;
import gd.script.gdcc.gdextension.ExtensionGdClass.SignalInfo.SignalArgument;
import gd.script.gdcc.gdextension.ExtensionGlobalEnum;
import gd.script.gdcc.insn.AssertObjectLiveInsn;
import gd.script.gdcc.insn.CallMethodInsn;
import gd.script.gdcc.insn.CallStaticMethodInsn;
import gd.script.gdcc.insn.ConstructArrayInsn;
import gd.script.gdcc.insn.ConstructObjectInsn;
import gd.script.gdcc.insn.HirDef;
import gd.script.gdcc.insn.HirInstruction;
import gd.script.gdcc.insn.HirUse;
import gd.script.gdcc.insn.LoadPropertyInsn;
import gd.script.gdcc.insn.Phase.Hir;
import gd.script.gdcc.insn.ReturnInsn;
import gd.script.gdcc.insn.StorePropertyInsn;
import gd.script.gdcc.insn.VariantGetNamedInsn;
import gd.script.gdcc.lir.LirCaptureDef;
import gd.script.gdcc.lir.LirClassDef;
import gd.script.gdcc.lir.LirFunctionDef;
import gd.script.gdcc.lir.LirParameterDef;
import gd.script.gdcc.lir.LirPropertyDef;
import gd.script.gdcc.scope.ClassRegistry;
import gd.script.gdcc.scope.ScopeOwnerKind;
import gd.script.gdcc.scope.resolver.ScopeTypeParsers;
import gd.script.gdcc.type.GdArrayType;
import gd.script.gdcc.type.GdFloatType;
import gd.script.gdcc.type.GdFloatVectorType;
import gd.script.gdcc.type.GdIntType;
import gd.script.gdcc.type.GdObjectType;
import gd.script.gdcc.type.GdStringNameType;
import gd.script.gdcc.type.GdStringType;
import gd.script.gdcc.type.GdType;
import gd.script.gdcc.type.GdVariantType;
import gd.script.gdcc.type.GdVoidType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BiFunction;

import static gd.script.gdcc.hir.HirInstructionFacts.BuiltinNamedLookupKind.COMPONENTS_ONLY;
import static gd.script.gdcc.hir.HirInstructionFacts.BuiltinNamedLookupKind.METHOD_ONLY;
import static gd.script.gdcc.hir.HirInstructionFacts.BuiltinNamedLookupKind.MIXED_OR_UNKNOWN;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HirRegistryInstructionFactsTest {
    @Test
    void emptyFactsAndCallSignatureDoNotInventOrAliasADeclaration() {
        var empty = HirInstructionFacts.empty();
        assertNull(empty.findObjectClass("Node"));
        assertNull(empty.findSignalType("Node", "child_entered_tree"));
        assertTrue(empty.findInstanceMethodCandidates(new GdObjectType("Node"), "get_parent").isEmpty());
        assertTrue(empty.findStaticMethodCandidates("FileAccess", "open").isEmpty());
        assertNull(empty.findExtensionUtilitySignature("absf"));
        assertNull(empty.findPropertyTarget(new GdObjectType("Node"), "name"));
        assertNull(empty.findStaticAccessTarget("@GlobalScope", "Engine"));
        assertNull(empty.findBuiltinIndexedElementType(GdFloatVectorType.VECTOR2));
        assertNull(empty.findBuiltinNamedLookup(GdFloatVectorType.VECTOR2));
        var parameterTypes = new ArrayList<GdType>(List.of(GdIntType.INT));
        var signature = new HirInstructionFacts.CallSignature(parameterTypes, GdVoidType.VOID, 1, false);
        parameterTypes.set(0, GdStringType.STRING);
        assertEquals(List.of(GdIntType.INT), signature.fixedTypes());
        assertThrows(UnsupportedOperationException.class, () -> signature.fixedTypes().clear());
    }

    @Test
    void readsShippedRegularIndexedAndBuiltinPropertyFactsThroughPublicFreeze() throws IOException {
        var facts = HirInstructionFacts.fromClassRegistry(new ClassRegistry(ExtensionApiLoader.loadDefault()));
        var node = new GdObjectType("Node2D");
        var name = requireProperty(facts, node, "name");
        assertEquals(ScopeOwnerKind.ENGINE, name.ownerKind());
        assertEquals("Node", name.declaringOwner());
        assertEquals(GdStringNameType.STRING_NAME, name.declaredType());
        assertEquals(new HirInstructionFacts.PropertyAccessor("get_name", "Node",
                new HirInstructionFacts.CallSignature(List.of(), GdStringNameType.STRING_NAME, 0, false),
                2002593661L, null), name.getter());
        assertEquals(new HirInstructionFacts.PropertyAccessor("set_name", "Node",
                new HirInstructionFacts.CallSignature(List.of(GdStringNameType.STRING_NAME), GdVoidType.VOID, 1, false),
                3304788590L, null), name.setter());
        expectFreeze(true, facts, GdStringNameType.STRING_NAME, List.of(node), true,
                (def, args) -> new LoadPropertyInsn<>(def, "name", args.getFirst()));
        expectFreeze(true, facts, GdVoidType.VOID, List.of(node, GdStringNameType.STRING_NAME), true,
                (_, args) -> new StorePropertyInsn<>("name", args.getFirst(), args.getLast()));

        var playlist = new GdObjectType("AudioStreamPlaylist");
        var streamType = new GdObjectType("AudioStream");
        var stream = requireProperty(facts, playlist, "stream_0");
        assertEquals(new HirInstructionFacts.PropertyAccessor("get_list_stream", playlist.className(),
                new HirInstructionFacts.CallSignature(List.of(GdIntType.INT), streamType, 1, false),
                2739380747L, 0), stream.getter());
        assertEquals(new HirInstructionFacts.PropertyAccessor("set_list_stream", playlist.className(),
                new HirInstructionFacts.CallSignature(List.of(GdIntType.INT, streamType), GdVoidType.VOID, 2, false),
                111075094L, 0), stream.setter());
        expectFreeze(true, facts, streamType, List.of(playlist), true,
                (def, args) -> new LoadPropertyInsn<>(def, "stream_0", args.getFirst()));
        expectFreeze(true, facts, GdVoidType.VOID, List.of(playlist, streamType), true,
                (_, args) -> new StorePropertyInsn<>("stream_0", args.getFirst(), args.getLast()));

        var vector = GdFloatVectorType.VECTOR2;
        assertEquals(new HirInstructionFacts.PropertyTarget(ScopeOwnerKind.BUILTIN, "Vector2",
                GdFloatType.FLOAT, true, false, null, null), facts.findPropertyTarget(vector, "x"));
        expectFreeze(true, facts, GdFloatType.FLOAT, List.of(vector), false,
                (def, args) -> new LoadPropertyInsn<>(def, "x", args.getFirst()));
        expectFreeze(false, facts, GdVoidType.VOID, List.of(vector, GdFloatType.FLOAT), false,
                (_, args) -> new StorePropertyInsn<>("x", args.getFirst(), args.getLast()));
    }

    @Test
    void retainsDirectionalAccessorDeclarationsWithoutAssumingAnObjectAbiAdaptation() throws IOException {
        var facts = HirInstructionFacts.fromClassRegistry(new ClassRegistry(ExtensionApiLoader.loadDefault()));
        var light = new GdObjectType("DirectionalLight3D");
        var split = requireProperty(facts, light, "directional_shadow_split_1");
        assertEquals(light.className(), split.declaringOwner());
        assertEquals(new HirInstructionFacts.PropertyAccessor("get_param", "Light3D",
                new HirInstructionFacts.CallSignature(List.of(GdIntType.INT), GdFloatType.FLOAT, 1, false),
                1844084987L, 10), split.getter());
        assertNotNull(split.setter());
        assertEquals("Light3D", split.setter().declaringOwner());
        expectFreeze(false, facts, GdFloatType.FLOAT, List.of(light), true,
                (def, args) -> new LoadPropertyInsn<>(def, "directional_shadow_split_1", args.getFirst()));

        var audio = new GdObjectType("AudioStreamOggVorbis");
        var packet = requireProperty(facts, audio, "packet_sequence");
        assertEquals(GdObjectType.OBJECT, packet.declaredType());
        assertNotNull(packet.getter());
        assertEquals(new GdObjectType("OggPacketSequence"), packet.getter().signature().returnType());
        assertNull(packet.setter());
        expectFreeze(true, facts, GdObjectType.OBJECT, List.of(audio), true,
                (def, args) -> new LoadPropertyInsn<>(def, "packet_sequence", args.getFirst()));

        var camera = new GdObjectType("Camera2D");
        var view = requireProperty(facts, camera, "custom_viewport");
        assertEquals(new GdObjectType("Viewport"), view.declaredType());
        assertNull(view.getter());
        assertNotNull(view.setter());
        assertEquals(List.of(new GdObjectType("Node")), view.setter().signature().fixedTypes());
        expectFreeze(false, facts, GdVoidType.VOID, List.of(camera, view.declaredType()), true,
                (_, args) -> new StorePropertyInsn<>("custom_viewport", args.getFirst(), args.getLast()));

        var autoplay = requireProperty(facts, new GdObjectType("AnimatedSprite2D"), "autoplay");
        assertTrue(autoplay.isReadable());
        assertTrue(autoplay.isWritable());
        assertNull(autoplay.getter());
        assertNull(autoplay.setter());
    }

    @Test
    void provesEnginePropertyOnlyUnionHintsFromCurrentRawOwners() throws IOException {
        var api = ExtensionApiLoader.loadDefault();
        var facts = HirInstructionFacts.fromClassRegistry(new ClassRegistry(api));
        var material = requireProperty(facts, new GdObjectType("CSGBox3D"), "material");
        assertEquals(new GdObjectType("Material"), material.declaredType());
        assertNotNull(material.getter());
        assertNotNull(material.setter());
        var mesh = requireProperty(facts, new GdObjectType("CSGMesh3D"), "mesh");
        assertEquals(new GdObjectType("Mesh"), mesh.declaredType());
        assertNotNull(mesh.getter());
        assertNotNull(mesh.setter());
        // Loading the shipped union mapping must not itself make an incomplete registry prove the union.
        var partial = registry(api.classes().stream().filter(owner -> !owner.name().equals("ShaderMaterial")).toList());
        assertNull(HirInstructionFacts.fromClassRegistry(partial)
                .findPropertyTarget(new GdObjectType("CSGBox3D"), "material"));
    }

    @ParameterizedTest
    @CsvSource({
            "missing, int, 1, false, false",
            "read, int, 0, false, false",
            "read, int, 1, true, false",
            "read, int, 1, false, true",
            "read, float, 1, false, false",
            "read, enum::NoSuch, 1, false, false",
            "read, '', 1, false, false"
    })
    void rejectsAnUnprovedGetterButRetainsTheIndependentSetter(String getter, String indexType, long hash,
                                                               boolean isStatic, boolean isVararg) {
        var args = indexType.isEmpty() ? List.<ExtensionFunctionArgument>of()
                : List.of(new ExtensionFunctionArgument("index", indexType, null, null));
        var read = new ExtensionGdClass.ClassMethod("read", false, isVararg, isStatic, false, hash, List.of(),
                new ExtensionGdClass.ClassMethod.ClassMethodReturn("int"), args);
        var write = new ExtensionGdClass.ClassMethod("write", false, false, false, false, 2L, List.of(), null,
                List.of(new ExtensionFunctionArgument("index", "int", null, null),
                        new ExtensionFunctionArgument("value", "int", null, null)));
        var property = new PropertyInfo("value", "int", true, true, null, getter, "write", 0);
        var root = engine("Object", "", List.of(), List.of());
        var owner = new ExtensionGdClass("EngineProperty", false, true, "Object", "core",
                List.of(), List.of(read, write), List.of(), List.of(property), List.of());
        var facts = HirInstructionFacts.fromClassRegistry(registry(List.of(root, owner)));
        var target = requireProperty(facts, new GdObjectType("EngineProperty"), "value");
        assertNull(target.getter());
        assertNotNull(target.setter());
        assertEquals(0, target.setter().fixedIndex());
    }

    @Test
    void rejectsShadowedAndDuplicatePropertyDeclarations() throws IOException {
        var registry = new ClassRegistry(ExtensionApiLoader.loadDefault());
        var script = new LirClassDef("ScriptNode", "Node");
        registry.addGdccClass(script);
        var facts = HirInstructionFacts.fromClassRegistry(registry);
        var type = new GdObjectType("ScriptNode");
        assertEquals("Node", requireProperty(facts, type, "name").declaringOwner());
        script.addProperty(new LirPropertyDef("name", GdStringNameType.STRING_NAME));
        assertNull(facts.findPropertyTarget(type, "name"));

        var item = new PropertyInfo("name", "StringName", true, false, null, "get_name", null, null);
        var dupe = new ExtensionGdClass("Dupe", false, true, "Object", "core", List.of(),
                List.of(), List.of(), List.of(item, item), List.of());
        var repeated = HirInstructionFacts.fromClassRegistry(registry(List.of(
                engine("Object", "", List.of(), List.of()), dupe)));
        assertNull(repeated.findPropertyTarget(new GdObjectType("Dupe"), "name"));
    }

    @Test
    void rejectsMalformedParametersInOnlyTheAffectedPropertyDirection() {
        var readIndex = new ExtensionFunctionArgument(null, "int", null, null);
        var writeValue = new ExtensionFunctionArgument(null, "int", null, null);
        var read = new ExtensionGdClass.ClassMethod("read", false, false, false, false, 1L, List.of(),
                new ExtensionGdClass.ClassMethod.ClassMethodReturn("int"), List.of());
        var badRead = new ExtensionGdClass.ClassMethod("read_indexed", false, false, false, false, 2L, List.of(),
                new ExtensionGdClass.ClassMethod.ClassMethodReturn("int"), List.of(readIndex));
        var badWrite = new ExtensionGdClass.ClassMethod("write", false, false, false, false, 3L, List.of(),
                null, List.of(writeValue));
        var write = new ExtensionGdClass.ClassMethod("write_indexed", false, false, false, false, 4L, List.of(),
                null, List.of(new ExtensionFunctionArgument("index", "int", null, null),
                        new ExtensionFunctionArgument("value", "int", null, null)));
        var root = engine("Object", "", List.of(), List.of());
        var owner = new ExtensionGdClass("EngineProperties", false, true, "Object", "core", List.of(),
                List.of(read, badRead, badWrite, write), List.of(),
                List.of(new PropertyInfo("value", "int", true, true, null, "read", "write", null),
                        new PropertyInfo("indexed", "int", true, true, null, "read_indexed", "write_indexed", 0)),
                List.of());
        var facts = HirInstructionFacts.fromClassRegistry(registry(List.of(root, owner)));
        var receiver = new GdObjectType("EngineProperties");
        var readable = requireProperty(facts, receiver, "value");
        assertNotNull(readable.getter());
        assertNull(readable.setter());
        var writable = requireProperty(facts, receiver, "indexed");
        assertNull(writable.getter());
        assertNotNull(writable.setter());
        assertEquals(0, writable.setter().fixedIndex());
    }

    @Test
    void readsBuiltinIndexAndNamedMetadataWithoutResolvingAnSsaName() throws IOException {
        var registry = new ClassRegistry(ExtensionApiLoader.loadDefault());
        var facts = HirInstructionFacts.fromClassRegistry(registry);
        assertEquals(GdStringType.STRING, facts.findBuiltinIndexedElementType(GdStringType.STRING));
        assertEquals(GdFloatType.FLOAT, facts.findBuiltinIndexedElementType(GdFloatVectorType.VECTOR2));
        var builtinString = registry.findBuiltinClass("String");
        assertNotNull(builtinString);
        assertTrue(builtinString.members().isEmpty());
        assertEquals(new HirInstructionFacts.BuiltinNamedLookup(METHOD_ONLY, null),
                facts.findBuiltinNamedLookup(GdStringType.STRING));
        assertEquals(new HirInstructionFacts.BuiltinNamedLookup(METHOD_ONLY, null),
                facts.findBuiltinNamedLookup(new GdArrayType(GdIntType.INT)));
        assertEquals(new HirInstructionFacts.BuiltinNamedLookup(MIXED_OR_UNKNOWN, null),
                facts.findBuiltinNamedLookup(GdFloatVectorType.VECTOR2));
        assertNull(facts.findBuiltinIndexedElementType(new GdObjectType("Node2D")));
        assertNull(facts.findBuiltinNamedLookup(new GdObjectType("Vector2")));
        expectFreeze(true, facts, GdVariantType.VARIANT, List.of(GdStringType.STRING, GdStringNameType.STRING_NAME),
                false, (def, args) -> new VariantGetNamedInsn<>(def, args.getFirst(), args.getLast()));
    }

    @Test
    void rejectsMalformedBuiltinIndexOrNamedDeclarationsWithoutConflatingTheRoutes() {
        var x = new ExtensionBuiltinClass.MemberInfo("x", "float");
        var y = new ExtensionBuiltinClass.MemberInfo("y", "int");
        var distinct = builtinFacts(builtinVector("float", List.of(y, x)));
        var vector = GdFloatVectorType.VECTOR2;
        assertEquals(new HirInstructionFacts.BuiltinNamedLookup(COMPONENTS_ONLY, null),
                distinct.findBuiltinNamedLookup(vector));
        var malformedIndex = builtinFacts(builtinVector(" float", List.of(x)));
        assertNull(malformedIndex.findBuiltinIndexedElementType(vector));
        assertEquals(new HirInstructionFacts.BuiltinNamedLookup(COMPONENTS_ONLY, GdFloatType.FLOAT),
                malformedIndex.findBuiltinNamedLookup(vector));
        var unknown = new ExtensionBuiltinClass.MemberInfo("y", "UnknownComponent");
        var malformedType = builtinFacts(builtinVector("float", List.of(unknown)));
        assertNull(malformedType.findBuiltinNamedLookup(vector));
        var partial = builtinFacts(builtinVector("float", List.of(x, unknown)));
        assertEquals(new HirInstructionFacts.BuiltinNamedLookup(MIXED_OR_UNKNOWN, null),
                partial.findBuiltinNamedLookup(vector));
        var duplicateName = builtinFacts(builtinVector("float", List.of(x, x)));
        assertEquals(GdFloatType.FLOAT, duplicateName.findBuiltinIndexedElementType(vector));
        assertNull(duplicateName.findBuiltinNamedLookup(vector));
        assertNull(duplicateName.findPropertyTarget(vector, "x"));
    }

    @Test
    void namedCallableCapabilityRequiresARealMethodTableEntry() throws IOException {
        var vector = GdFloatVectorType.VECTOR2;
        var shipped = ExtensionApiLoader.loadDefault().builtinClasses().stream()
                .filter(builtin -> builtin.name().equals("Vector2")).findFirst().orElseThrow();
        var fromAngle = shipped.methods().stream().filter(method -> method.name().equals("from_angle"))
                .findFirst().orElseThrow();
        assertTrue(fromAngle.isStatic());
        assertEquals(889263119L, fromAngle.hash());
        assertEquals(new HirInstructionFacts.BuiltinNamedLookup(METHOD_ONLY, null),
                builtinFacts(builtinVector(List.of(fromAngle), List.of())).findBuiltinNamedLookup(vector));
        assertEquals(new HirInstructionFacts.BuiltinNamedLookup(MIXED_OR_UNKNOWN, null),
                builtinFacts(builtinVector(List.of(fromAngle), shipped.members())).findBuiltinNamedLookup(vector));

        var instance = new ExtensionBuiltinClass.ClassMethod("length", "float", false, true, false, false, 1L,
                List.of(), List.of(), null);
        assertEquals(new HirInstructionFacts.BuiltinNamedLookup(METHOD_ONLY, null),
                builtinFacts(builtinVector(List.of(instance), List.of())).findBuiltinNamedLookup(vector));
        assertNull(builtinFacts(builtinVector(List.of(instance, instance), List.of())).findBuiltinNamedLookup(vector));

        var unregistered = new ExtensionBuiltinClass.ClassMethod("length", "float", false, true, false, false, 0L,
                List.of(), List.of(), null);
        var virtual = new ExtensionBuiltinClass.ClassMethod("length", "float", false, true, false, true, 1L,
                List.of(), List.of(), null);
        assertNull(builtinFacts(builtinVector(List.of(unregistered), List.of())).findBuiltinNamedLookup(vector));
        assertNull(builtinFacts(builtinVector(List.of(virtual), List.of())).findBuiltinNamedLookup(vector));
        assertEquals(new HirInstructionFacts.BuiltinNamedLookup(MIXED_OR_UNKNOWN, null),
                builtinFacts(builtinVector(List.of(unregistered), shipped.members())).findBuiltinNamedLookup(vector));
    }

    private static ExtensionBuiltinClass builtinVector(List<ExtensionBuiltinClass.ClassMethod> methods,
                                                       List<ExtensionBuiltinClass.MemberInfo> members) {
        return new ExtensionBuiltinClass("Vector2", false, List.of(), methods, List.of(), List.of(), members, List.of());
    }

    private static HirInstructionFacts.PropertyTarget requireProperty(HirInstructionFacts facts, GdType receiver,
                                                                      String name) {
        var declaration = facts.findPropertyTarget(receiver, name);
        assertNotNull(declaration, name);
        return declaration;
    }

    private static HirInstructionFacts builtinFacts(ExtensionBuiltinClass... builtins) {
        return HirInstructionFacts.fromClassRegistry(new ClassRegistry(new ExtensionAPI(null, List.of(), List.of(),
                List.of(), List.of(), List.of(builtins), List.of(), List.of(), List.of())));
    }

    private static ExtensionBuiltinClass builtinVector(String indexedType, List<ExtensionBuiltinClass.MemberInfo> members) {
        return new ExtensionBuiltinClass("Vector2", false, false, indexedType, List.of(), List.of(),
                List.of(), List.of(), members, List.of());
    }

    @Test
    void readsShippedConstructibilityAndInheritedAndZeroArgumentSignals() throws IOException {
        var facts = HirInstructionFacts.fromClassRegistry(new ClassRegistry(ExtensionApiLoader.loadDefault()));
        var node = facts.findObjectClass("Node");
        assertNotNull(node);
        assertEquals(ScopeOwnerKind.ENGINE, node.ownerKind());
        assertEquals("Object", node.superName());
        assertTrue(node.isConstructible());
        var fileAccess = facts.findObjectClass("FileAccess");
        assertNotNull(fileAccess);
        assertFalse(fileAccess.isConstructible());

        var signal = facts.findSignalType("Node2D", "child_entered_tree");
        assertNotNull(signal);
        assertEquals("Node", signal.declaringOwner());
        assertEquals(List.of(new GdObjectType("Node")), signal.type().parameterTypes());
        var confirmed = facts.findSignalType("AcceptDialog", "confirmed");
        assertNotNull(confirmed);
        assertTrue(confirmed.type().parameterTypes().isEmpty());
        var deleteNodes = facts.findSignalType("GraphEdit", "delete_nodes_request");
        assertNotNull(deleteNodes);
        assertEquals(List.of(new GdArrayType(GdStringNameType.STRING_NAME)), deleteNodes.type().parameterTypes());
        assertNull(facts.findSignalType("Node2D", " child_entered_tree"));
        assertNull(facts.findSignalType("Node2D", "child_entered_tree\u0000"));
    }

    @Test
    void readsShippedMethodRoleHashOwnerAndDefaultedFixedTail() throws IOException {
        var facts = HirInstructionFacts.fromClassRegistry(new ClassRegistry(ExtensionApiLoader.loadDefault()));
        var rotated = facts.findInstanceMethodCandidates(GdFloatVectorType.VECTOR3, "rotated").getFirst();
        assertEquals("Vector3", rotated.declaringOwner());
        assertEquals(ScopeOwnerKind.BUILTIN, rotated.ownerKind());
        assertTrue(rotated.isBuiltinConst());
        assertTrue(rotated.methodHash() > 0);
        assertEquals(List.of(GdFloatVectorType.VECTOR3, GdFloatType.FLOAT), rotated.signature().fixedTypes());
        var pushBack = facts.findInstanceMethodCandidates(new GdArrayType(GdIntType.INT), "push_back").getFirst();
        assertFalse(pushBack.isBuiltinConst());

        var getParent = facts.findInstanceMethodCandidates(new GdObjectType("Node2D"), "get_parent").getFirst();
        assertEquals("Node", getParent.declaringOwner());
        assertEquals(2, getParent.ownerDistance());
        assertEquals(new GdObjectType("Node"), getParent.signature().returnType());
        var open = facts.findStaticMethodCandidates("FileAccess", "open").getFirst();
        assertEquals(List.of(GdStringType.STRING, GdIntType.INT), open.signature().fixedTypes());
        assertTrue(open.methodHash() > 0);
        assertTrue(facts.findInstanceMethodCandidates(new GdObjectType("FileAccess"), "open").isEmpty());
        assertTrue(facts.findStaticMethodCandidates(" FileAccess", "open").isEmpty());

        var substr = facts.findInstanceMethodCandidates(GdStringType.STRING, "substr").getFirst();
        assertEquals(1, substr.signature().requiredFixedCount());
        assertEquals(List.of(GdIntType.INT, GdIntType.INT), substr.signature().fixedTypes());
    }

    @Test
    void rejectsAnAmbiguousOrMalformedSignalEvenOnAnOtherwiseValidOwner() {
        var zero = new SignalInfo("changed", List.of());
        var conflicting = engine("Conflicting", "Object", List.of(), List.of(zero, zero));
        var typedArguments = new ArrayList<SignalArgument>();
        var typed = new SignalInfo("changed", typedArguments);
        typedArguments.add(new SignalArgument("value", "typedarray::UnknownType", typed));
        var malformed = engine("Malformed", "Object", List.of(), List.of(typed));
        var brokenChain = engine("Broken", "MissingParent", List.of(), List.of(zero));
        var root = engine("Object", "", List.of(), List.of());
        var facts = HirInstructionFacts.fromClassRegistry(registry(List.of(root, conflicting, malformed, brokenChain)));
        assertNull(facts.findSignalType("Conflicting", "changed"));
        assertNull(facts.findSignalType("Malformed", "changed"));
        assertNull(facts.findSignalType("Broken", "changed"));
    }

    @Test
    void retainsDuplicateMethodCandidatesButCannotDropAMalformedMatchingDeclaration() {
        var good = pingMethod(false, "int", List.of());
        var malformedStatic = pingMethod(true, "enum::", List.of());
        var malformedInstance = pingMethod(false, "int",
                List.of(new ExtensionFunctionArgument("x", null, null, null)));
        var blankDefault = pingMethod(false, "int",
                List.of(new ExtensionFunctionArgument("x", "int", " ", null)));
        var root = engine("Object", "", List.of(), List.of());
        var duplicates = engine("Duplicates", "Object", List.of(good, good, malformedStatic), List.of());
        var corrupt = engine("Corrupt", "Object", List.of(good, malformedInstance), List.of());
        var defaults = engine("Defaults", "Object", List.of(blankDefault), List.of());
        var facts = HirInstructionFacts.fromClassRegistry(registry(List.of(root, duplicates, corrupt, defaults)));
        assertEquals(2, facts.findInstanceMethodCandidates(new GdObjectType("Duplicates"), "ping").size());
        assertTrue(facts.findStaticMethodCandidates("Duplicates", "ping").isEmpty());
        assertTrue(facts.findInstanceMethodCandidates(new GdObjectType("Corrupt"), "ping").isEmpty());
        assertTrue(facts.findInstanceMethodCandidates(new GdObjectType("Defaults"), "ping").isEmpty());
    }

    @Test
    void projectsExactlyOneGdccReceiverAndRecordsCoroutineFact() {
        var registry = registry(List.of(engine("Object", "", List.of(), List.of())));
        var base = new LirClassDef("Base", "Object");
        var slow = new LirFunctionDef("slow");
        slow.addParameter(new LirParameterDef("self", new GdObjectType("Base"), null, slow));
        slow.addParameter(new LirParameterDef("input", GdVariantType.VARIANT, null, slow));
        slow.setCoroutine(true);
        base.addFunction(slow);
        var child = new LirClassDef("Child", "Base");
        child.setAbstract(true);
        registry.addGdccClass(base);
        registry.addGdccClass(child);
        var facts = HirInstructionFacts.fromClassRegistry(registry);

        var baseFacts = facts.findObjectClass("Base");
        assertNotNull(baseFacts);
        assertTrue(baseFacts.isConstructible());
        var childFacts = facts.findObjectClass("Child");
        assertNotNull(childFacts);
        assertFalse(childFacts.isConstructible());
        var candidate = facts.findInstanceMethodCandidates(new GdObjectType("Child"), "slow").getFirst();
        assertEquals("Base", candidate.declaringOwner());
        assertEquals(1, candidate.ownerDistance());
        assertEquals(List.of(GdVariantType.VARIANT), candidate.signature().fixedTypes());
        assertTrue(candidate.isCoroutine());
        assertFalse(candidate.isBindable());
    }

    @ParameterizedTest
    @CsvSource({"Object, true", "MissingAncestor, false"})
    void checksEngineHierarchyOnlyForRoutesThatNeedIt(String ancestor, boolean admits) {
        var child = new GdObjectType("Child");
        var array = new GdArrayType(child);
        var registry = registry(List.of(
                engine("Object", "", List.of(), List.of()),
                engine("Parent", ancestor, List.of(), List.of()),
                engine("Child", "Parent", List.of(), List.of()),
                engine("Unrelated", "Object", List.of(), List.of()),
                engine("Host", "Object", List.of(
                        staticMethod("consume", "Object"), staticMethod("consume_raw", "Array")), List.of())));
        var gdcc = new LirClassDef("GdccHost", "Object");
        var consume = new LirFunctionDef("consume");
        consume.setStatic(true);
        consume.addParameter(new LirParameterDef("input", array, null, consume));
        gdcc.addFunction(consume);
        registry.addGdccClass(gdcc);
        var facts = HirInstructionFacts.fromClassRegistry(registry);

        expectFreeze(admits, facts, child, List.of(), false, (def, _) -> new ConstructObjectInsn<>(def, "Child"));
        expectFreeze(admits, facts, array, List.of(), false, (def, _) -> new ConstructArrayInsn<>(def, "Child"));
        expectFreeze(admits, facts, GdVoidType.VOID, List.of(child), false,
                (def, args) -> new CallStaticMethodInsn<>(def, "Host", "consume", List.copyOf(args)));
        expectFreeze(admits, facts, GdVoidType.VOID, List.of(array), false,
                (def, args) -> new CallStaticMethodInsn<>(def, "GdccHost", "consume", List.copyOf(args)));
        expectFreeze(true, facts, GdVoidType.VOID, List.of(array), false,
                (def, args) -> new CallStaticMethodInsn<>(def, "Host", "consume_raw", List.copyOf(args)));
    }

    @ParameterizedTest
    @CsvSource({
            "enum::Missing.Flags, false",
            "enum::Host.Missing, false",
            "bitfield::Host.Flags, true",
            "enum::Host.Flags, false",
            "enum::Variant.Type, true",
            "bitfield::Variant.Type, false",
            "enum::Vector2.Axis, true",
            "enum::Host.Shared, false",
            "enum::Host.Duplicate, false",
            "enum::GlobalMode, true",
            "enum::Ambiguous.Type, false",
            "enum::Ambiguous.Local, false",
            "enum::EngineOwner.Type, true",
            "enum::Vector3.Axis, true"
    })
    void checksNamedExtensionEnumAbiBeforeErasingToInt(String encoded, boolean admits) {
        var registry = enumRegistry(encoded);
        var facts = HirInstructionFacts.fromClassRegistry(registry);
        expectFreeze(admits, facts, GdVoidType.VOID, List.of(GdIntType.INT), false,
                (def, args) -> new CallStaticMethodInsn<>(def, "Host", "consume", List.copyOf(args)));
        assertSame(GdIntType.INT, ScopeTypeParsers.parseExtensionTypeMetadata(encoded, "legacy parameter", registry));
    }

    @Test
    void resolvesShippedDottedGlobalEnumWithoutInterpretingItsPrefixAsAType() throws IOException {
        var registry = new ClassRegistry(ExtensionApiLoader.loadDefault());
        registry.addGdccClass(new LirClassDef("Variant", "Object"));
        var facts = HirInstructionFacts.fromClassRegistry(registry);
        assertTrue(facts.isAmbiguousTypeName("Variant"));
        expectFreeze(true, facts, GdIntType.INT, List.of(new GdObjectType("TileSet"), GdIntType.INT), true,
                (def, args) -> new CallMethodInsn<>(def, "get_custom_data_layer_type", args.getFirst(),
                        List.of(args.getLast())));
    }

    private static ClassRegistry enumRegistry(String encoded) {
        var root = engine("Object", "", List.of(), List.of());
        var duplicate = new ExtensionGdClass.ClassEnum("Duplicate", false, List.of());
        var host = new ExtensionGdClass("Host", false, true, "Object", "core",
                List.of(new ExtensionGdClass.ClassEnum("Flags", true, List.of()),
                        new ExtensionGdClass.ClassEnum("Shared", false, List.of()), duplicate, duplicate),
                List.of(staticMethod("consume", encoded)), List.of(), List.of(), List.of());
        var type = new ExtensionGdClass.ClassEnum("Type", false, List.of());
        var ambiguous = new ExtensionGdClass("Ambiguous", false, true, "Object", "core",
                List.of(type, new ExtensionGdClass.ClassEnum("Local", false, List.of())),
                List.of(), List.of(), List.of(), List.of());
        var engineOwner = new ExtensionGdClass("EngineOwner", false, true, "Object", "core",
                List.of(type), List.of(), List.of(), List.of(), List.of());
        var axis = new ExtensionBuiltinClass.ClassEnum("Axis", false, List.of());
        var vector2 = new ExtensionBuiltinClass("Vector2", false, List.of(), List.of(),
                List.of(axis), List.of(), List.of(), List.of());
        var vector3 = new ExtensionBuiltinClass("Vector3", false, List.of(), List.of(),
                List.of(axis), List.of(), List.of(), List.of());
        var registry = new ClassRegistry(new ExtensionAPI(null, List.of(), List.of(),
                List.of(new ExtensionGlobalEnum("Variant.Type", false, List.of()),
                        new ExtensionGlobalEnum("Ambiguous.Type", false, List.of()),
                        new ExtensionGlobalEnum("Host.Shared", false, List.of()),
                        new ExtensionGlobalEnum("GlobalMode", false, List.of())),
                List.of(), List.of(vector2, vector3),
                List.of(root, host, ambiguous, engineOwner), List.of(), List.of()));
        registry.addGdccClass(new LirClassDef("Variant", "Object"));
        registry.addGdccClass(new LirClassDef("Ambiguous", "Object"));
        return registry;
    }

    @Test
    void excludesLambdaCandidatesBeforeRankingAndRejectsARealCaptureTail() {
        var registry = registry(List.of(engine("Object", "", List.of(), List.of())));
        var base = new LirClassDef("Base", "Object");
        var hidden = new LirFunctionDef("ordinary");
        hidden.setHidden(true);
        hidden.setStatic(true);
        base.addFunction(hidden);
        var captured = new LirFunctionDef("captured");
        captured.setStatic(true);
        captured.setLambda(true);
        captured.addCapture(new LirCaptureDef("value", GdIntType.INT, hidden));
        base.addFunction(captured);
        var competingLambda = new LirFunctionDef("ordinary");
        competingLambda.setStatic(true);
        competingLambda.setLambda(true);
        base.addFunction(competingLambda);
        registry.addGdccClass(base);
        var facts = HirInstructionFacts.fromClassRegistry(registry);

        assertEquals(1, captured.getCaptureCount());
        var ordinary = facts.findStaticMethodCandidates("Base", "ordinary");
        assertEquals(2, ordinary.size());
        expectFreeze(true, facts, GdVoidType.VOID, List.of(), false,
                (def, args) -> new CallStaticMethodInsn<>(def, "Base", "ordinary", List.copyOf(args)));
        expectFreeze(false, facts, GdVoidType.VOID, List.of(), false,
                (def, args) -> new CallStaticMethodInsn<>(def, "Base", "captured", List.copyOf(args)));
        assertEquals(1L, ordinary.stream().filter(HirInstructionFacts.MethodCandidate::hasDirectCallAbi).count());
        assertTrue(ordinary.stream().noneMatch(HirInstructionFacts.MethodCandidate::isBindable));
    }

    @Test
    void checksImplicitSelfRoleBeforeRenderingAndStillAcceptsBothDeclaredParameterLayouts() {
        var registry = registry(List.of(engine("Object", "", List.of(), List.of())));
        var base = new LirClassDef("Base", "Object");
        var receiver = new GdObjectType("Base");
        GdType deep = GdIntType.INT;
        for (var level = 0; level < 20_000; level++) {
            deep = new GdArrayType(deep);
        }
        addInstanceMethod(base, "materialized", receiver, null);
        addInstanceMethod(base, "skeleton", null, null);
        addInstanceMethod(base, "wrong_owner", new GdObjectType("Object"), null);
        addInstanceMethod(base, "defaulted", receiver, "default_self");
        addInstanceMethod(base, "deep_container", deep, null);
        registry.addGdccClass(base);
        var facts = HirInstructionFacts.fromClassRegistry(registry);
        for (var name : List.of("materialized", "skeleton", "wrong_owner", "defaulted", "deep_container")) {
            expectFreeze(name.equals("materialized") || name.equals("skeleton"), facts,
                    GdVoidType.VOID, List.of(receiver, GdIntType.INT), true,
                    (def, args) -> new CallMethodInsn<>(def, name, args.getFirst(), List.of(args.getLast())));
        }
    }

    private static void addInstanceMethod(LirClassDef owner, String name, @Nullable GdType self,
                                          @Nullable String selfDefault) {
        var method = new LirFunctionDef(name);
        if (self != null) {
            method.addParameter(new LirParameterDef("self", self, selfDefault, method));
        }
        method.addParameter(new LirParameterDef("input", GdIntType.INT, null, method));
        owner.addFunction(method);
    }

    private static void expectFreeze(boolean admits, HirInstructionFacts facts, GdType result, List<GdType> args,
                                     boolean guardReceiver, BiFunction<HirDef, List<HirUse>, HirInstruction<Hir>> op) {
        var builder = new HirFunctionBuilder("probe", new HirFunctionSignature(args, result));
        var block = builder.allocateBlock("entry");
        var defs = args.stream().map(type -> new HirDef(builder.allocateValue("arg"), type)).toList();
        var uses = defs.stream().map(def -> new HirUse(def.id())).toList();
        builder.addBlock(block, defs);
        builder.setEntryBlock(block);
        if (guardReceiver) {
            builder.appendInstruction(block, new AssertObjectLiveInsn<>(uses.getFirst()));
        }
        var dest = result instanceof GdVoidType ? null : new HirDef(builder.allocateValue("result"), result);
        var instruction = op.apply(dest, uses);
        builder.appendInstruction(block, instruction);
        builder.setTerminator(block, new ReturnInsn<>(dest == null ? null : new HirUse(dest.id())));
        var opcode = instruction.opcode();
        if (admits) {
            assertTrue(builder.finish(facts).isFrozen(), opcode::opcodeName);
        } else {
            assertThrows(InvalidHirFunctionException.class, () -> builder.finish(facts), opcode::opcodeName);
        }
    }

    private static ExtensionGdClass.ClassMethod staticMethod(String name, String parameterType) {
        return new ExtensionGdClass.ClassMethod(name, false, false, true, false, 1, List.of(), null,
                List.of(new ExtensionFunctionArgument("input", parameterType, null, null)));
    }

    private static ClassRegistry registry(List<ExtensionGdClass> classes) {
        return new ClassRegistry(new ExtensionAPI(null, List.of(), List.of(), List.of(), List.of(),
                List.of(), classes, List.of(), List.of()));
    }

    private static ExtensionGdClass engine(String name, String parent,
                                           List<ExtensionGdClass.ClassMethod> methods, List<SignalInfo> signals) {
        return new ExtensionGdClass(name, false, true, parent, "core",
                List.of(), methods, signals, List.of(), List.of());
    }

    private static ExtensionGdClass.ClassMethod pingMethod(boolean isStatic, String returnType,
                                                           List<ExtensionFunctionArgument> parameters) {
        return new ExtensionGdClass.ClassMethod("ping", false, false, isStatic, false, 1, List.of(),
                new ExtensionGdClass.ClassMethod.ClassMethodReturn(returnType), parameters);
    }
}
