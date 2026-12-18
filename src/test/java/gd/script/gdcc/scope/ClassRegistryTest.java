package gd.script.gdcc.scope;

import gd.script.gdcc.exception.TypeParsingException;
import gd.script.gdcc.gdextension.ExtensionAPI;
import gd.script.gdcc.gdextension.ExtensionApiLoader;
import gd.script.gdcc.gdextension.ExtensionBuiltinClass;
import gd.script.gdcc.gdextension.ExtensionFunctionArgument;
import gd.script.gdcc.gdextension.ExtensionGdClass;
import gd.script.gdcc.gdextension.ExtensionGlobalConstant;
import gd.script.gdcc.gdextension.ExtensionGlobalEnum;
import gd.script.gdcc.gdextension.ExtensionSingleton;
import gd.script.gdcc.gdextension.ExtensionUtilityFunction;
import gd.script.gdcc.lir.LirClassDef;
import gd.script.gdcc.lir.LirFunctionDef;
import gd.script.gdcc.lir.LirParameterDef;
import gd.script.gdcc.lir.LirPropertyDef;
import gd.script.gdcc.type.GdArrayType;
import gd.script.gdcc.type.GdBoolType;
import gd.script.gdcc.type.GdDictionaryType;
import gd.script.gdcc.type.GdFloatType;
import gd.script.gdcc.type.GdFloatVectorType;
import gd.script.gdcc.type.GdIntType;
import gd.script.gdcc.type.GdIntVectorType;
import gd.script.gdcc.type.GdNilType;
import gd.script.gdcc.type.GdObjectType;
import gd.script.gdcc.type.GdSignalType;
import gd.script.gdcc.type.GdStringNameType;
import gd.script.gdcc.type.GdStringType;
import gd.script.gdcc.type.GdType;
import gd.script.gdcc.type.GdVariantType;
import gd.script.gdcc.type.GdVoidType;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.IOException;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

public class ClassRegistryTest {
    @Test
    void registryIndexesApiAndResolvesEntries() throws IOException {
        var api = ExtensionApiLoader.loadDefault();
        assertNotNull(api);

        var registry = new ClassRegistry(api);
        var engineType = new GdObjectType("Engine");
        assertInstanceOf(ExtensionGdClass.class, registry.getClassDef(engineType));
        assertEquals(engineType, registry.findSingletonType("Engine"));
        assertNotNull(registry.findGlobalEnum("Variant.Type"));

        // Check a known builtin class exists (String)
        var t = registry.findType("String");
        assertNotNull(t, "String type should be resolvable");
        assertEquals("String", t.getTypeName());
        // builtin types should resolve to concrete GdType singletons, but some names may resolve to GdObjectType as engine classes
        if (t instanceof GdObjectType) {
            assertInstanceOf(GdObjectType.class, t);
            assertTrue(((GdObjectType) t).checkEngineType(registry));
        }

        // Check a known gd class exists (take first class from API)
        assertFalse(api.classes().isEmpty(), "API should contain at least one gd class");
        var someGd = api.classes().getFirst();
        assertNotNull(someGd.name());
        var tg = registry.findType(someGd.name());
        assertNotNull(tg, () -> "GdClass type for " + someGd.name() + " should be resolvable");
        assertEquals(someGd.name(), tg.getTypeName());
        assertInstanceOf(GdObjectType.class, tg);
        assertTrue(((GdObjectType) tg).checkEngineType(registry));

        // Utility function signature (if present)
        if (!api.utilityFunctions().isEmpty()) {
            var uf = api.utilityFunctions().getFirst();
            assertNotNull(uf.name());
            var sig = registry.findUtilityFunctionSignature(uf.name());
            assertNotNull(sig, "Utility function signature should be found");
            assertEquals(uf.name(), sig.name());
            var expectedArgCount = uf.arguments() == null ? 0 : uf.arguments().size();
            assertEquals(expectedArgCount, sig.parameterCount());

            // if API has argument type strings, ensure parameter types were resolved to GdType when possible
            if (uf.arguments() != null && !uf.arguments().isEmpty()) {
                var firstArg = sig.parameters().getFirst();
                // type may be null if argument had no declared type in API; otherwise ensure it has a name
                if (firstArg.type() != null) {
                    assertNotNull(firstArg.type().getTypeName());
                }
            }

            // return type resolved (may be null)
            if (sig.returnType() != null) {
                assertNotNull(sig.returnType().getTypeName());
            }
        }

        // Singleton (if present) - ensure singleton name maps to its declared type
        if (!api.singletons().isEmpty()) {
            var s = api.singletons().getFirst();
            assertNotNull(s.name());
            var st = registry.findSingletonType(s.name());
            if (s.type() != null) {
                assertNotNull(st);
                assertEquals(s.type(), st.getTypeName());
                assertTrue(st.checkEngineType(registry));
            } else {
                assertNull(st);
            }
        }
    }

    @Test
    void builtinTypesShouldNotBeGdObjectType() throws IOException {
        var api = ExtensionApiLoader.loadDefault();
        var registry = new ClassRegistry(api);

        var builtinNames = List.of(
                "int", "float", "bool", "String", "Vector2", "Vector3", "Vector4",
                "Array", "Dictionary", "Variant", "void", "Nil", "StringName", "NodePath",
                "RID", "PackedInt32Array", "PackedFloat32Array", "Plane", "Quaternion", "Color"
        );

        for (var name : builtinNames) {
            var ty = registry.findType(name);
            assertNotNull(ty, () -> "Expected type for builtin name: " + name);
            assertFalse(ty instanceof GdObjectType, () -> "Builtin type '" + name + "' must not be a GdObjectType");
        }
    }

    @Test
    void builtinMembersShouldAppearOnRegistryPropertySurface() throws IOException {
        var registry = new ClassRegistry(ExtensionApiLoader.loadDefault());

        var vector3Class = registry.findBuiltinClass("Vector3");
        assertNotNull(vector3Class);
        assertEquals(List.of("x", "y", "z"), vector3Class.members().stream().map(ExtensionBuiltinClass.MemberInfo::name).toList());
        assertTrue(vector3Class.getProperties().stream().map(PropertyDef::getName).toList().containsAll(List.of("x", "y", "z")));

        var colorClass = registry.findBuiltinClass("Color");
        assertNotNull(colorClass);
        assertTrue(colorClass.members().stream().map(ExtensionBuiltinClass.MemberInfo::name).toList().containsAll(List.of("r", "g", "b", "a")));
        assertTrue(colorClass.getProperties().stream().map(PropertyDef::getName).toList().containsAll(List.of("r", "g", "b", "a")));
    }

    @Test
    void findTypeDoesNotReturnForSingletonEnumOrFunction() throws IOException {
        var api = ExtensionApiLoader.loadDefault();
        var registry = new ClassRegistry(api);

        if (!api.singletons().isEmpty()) {
            var singleton = api.singletons().getFirst();
            assertNotNull(singleton.name());
            if (!registry.isGdClass(singleton.name()) && !registry.isGdccClass(singleton.name())) {
                assertNull(registry.findType(singleton.name()),
                        () -> "findType should not return type for singleton name: " + singleton.name());
            }
        }

        // If global enums exist, findType should not return a type for the enum name
        if (!api.globalEnums().isEmpty()) {
            var ge = api.globalEnums().getFirst();
            assertNotNull(ge.name());
            assertNull(registry.findType(ge.name()), () -> "findType should not return type for global enum name: " + ge.name());
        }

        // If utility functions exist, findType should not return a type for the function name
        if (!api.utilityFunctions().isEmpty()) {
            var uf = api.utilityFunctions().getFirst();
            assertNotNull(uf.name());
            assertNull(registry.findType(uf.name()), () -> "findType should not return type for utility function name: " + uf.name());
        }
    }

    @Test
    void singletonMetadataShouldResolveLookupNameToDeclaredObjectType() {
        var registry = new ClassRegistry(singletonValidationFixtureApi(List.of(
                new ExtensionSingleton("GameSingleton", "Node")
        )));

        var singletonType = registry.findSingletonType("GameSingleton");
        var singletonValue = registry.resolveValue("GameSingleton");

        assertAll(
                () -> assertNotNull(singletonType),
                () -> assertEquals("Node", singletonType.getTypeName()),
                () -> assertNotNull(singletonValue),
                () -> assertEquals(ScopeValueKind.SINGLETON, singletonValue.kind()),
                () -> assertEquals("Node", singletonValue.type().getTypeName()),
                () -> assertNull(registry.findType("GameSingleton")),
                () -> assertNull(registry.resolveTypeMeta("GameSingleton")),
                () -> assertTrue(registry.invalidSingletonMetadata().isEmpty())
        );
    }

    @Test
    void invalidSingletonMetadataShouldNotPublishSingletonValue() {
        var registry = new ClassRegistry(singletonValidationFixtureApi(List.of(
                new ExtensionSingleton("MissingTypeSingleton", null),
                new ExtensionSingleton("BlankTypeSingleton", " "),
                new ExtensionSingleton("UnknownTypeSingleton", "FutureNode"),
                new ExtensionSingleton("BuiltinTypeSingleton", "int")
        )));

        assertAll(
                () -> assertInvalidSingleton(
                        registry,
                        "MissingTypeSingleton",
                        ClassRegistry.InvalidSingletonMetadata.Reason.MISSING_TYPE
                ),
                () -> assertInvalidSingleton(
                        registry,
                        "BlankTypeSingleton",
                        ClassRegistry.InvalidSingletonMetadata.Reason.MISSING_TYPE
                ),
                () -> assertInvalidSingleton(
                        registry,
                        "UnknownTypeSingleton",
                        ClassRegistry.InvalidSingletonMetadata.Reason.UNRESOLVED_TYPE
                ),
                () -> assertInvalidSingleton(
                        registry,
                        "BuiltinTypeSingleton",
                        ClassRegistry.InvalidSingletonMetadata.Reason.NON_OBJECT_TYPE
                )
        );
    }

    @Test
    void findTypeShouldReuseStrictResolverBeforeCompatibilityFallback() throws IOException {
        var registry = new ClassRegistry(ExtensionApiLoader.loadDefault());
        registry.addGdccClass(new LirClassDef("InventoryItem", "Object"));

        assertEquals(registry.tryResolveDeclaredType("InventoryItem"), registry.findType("InventoryItem"));
        assertEquals(registry.tryResolveDeclaredType("Array[InventoryItem]"), registry.findType("Array[InventoryItem]"));

        assertNull(registry.tryResolveDeclaredType("FutureEnemy"));
        assertEquals(new GdObjectType("FutureEnemy"), registry.findType("FutureEnemy"));
        assertEquals(new GdArrayType(new GdObjectType("FutureEnemy")), registry.findType("Array[FutureEnemy]"));
    }

    private static void assertInvalidSingleton(
            @NotNull ClassRegistry registry,
            @NotNull String lookupName,
            @NotNull ClassRegistry.InvalidSingletonMetadata.Reason reason
    ) {
        var invalidMetadata = registry.findInvalidSingletonMetadata(lookupName);
        assertAll(
                () -> assertNull(registry.findSingletonType(lookupName)),
                () -> assertNull(registry.resolveValue(lookupName)),
                () -> assertNotNull(invalidMetadata),
                () -> assertEquals(reason, invalidMetadata.reason())
        );
    }

    @Test
    void indexesUniqueNamesInEachExtensionTableWithoutConflatingTables() {
        var builtin = new ExtensionBuiltinClass("Vector2", false, List.of(), List.of(),
                List.of(), List.of(), List.of(), List.of());
        var engine = engineIndexEntry("MetadataNode", "Object");
        var utility = new ExtensionUtilityFunction("MetadataNode", "int", "math", false, 1, List.of());
        var globalEnum = new ExtensionGlobalEnum("MetadataMode", false, List.of());
        var constant = new ExtensionGlobalConstant("GDCC_TEST_METADATA_CONSTANT", 1L << 42, false);
        var singleton = new ExtensionSingleton("MetadataNode", "MetadataNode");
        var registry = new ClassRegistry(extensionIndexApi(List.of(builtin),
                List.of(engineIndexEntry("Object", ""), engine), List.of(utility),
                List.of(globalEnum), List.of(constant), List.of(singleton)));

        var objectType = new GdObjectType("MetadataNode");
        assertSame(builtin, registry.findBuiltinClass("Vector2"));
        assertSame(engine, registry.getClassDef(objectType));
        assertSame(utility, registry.findUtilityFunction("MetadataNode"));
        assertSame(globalEnum, registry.findGlobalEnum("MetadataMode"));
        assertSame(constant, registry.findGlobalConstant("GDCC_TEST_METADATA_CONSTANT"));
        assertEquals(objectType, registry.findSingletonType("MetadataNode"));
    }

    @ParameterizedTest(name = "{0}: {1}")
    @MethodSource("duplicateExtensionTables")
    void rejectsDuplicateExtensionNamesDuringConstruction(String table, String key, ExtensionAPI api) {
        var failure = assertThrows(IllegalStateException.class, () -> new ClassRegistry(api));
        var message = failure.getMessage();
        assertNotNull(message);
        assertTrue(message.contains(" " + table), message);
        assertTrue(message.contains(key), message);
    }

    private static Stream<Arguments> duplicateExtensionTables() {
        var builtin = new ExtensionBuiltinClass("Vector2", false, List.of(), List.of(),
                List.of(), List.of(), List.of(), List.of());
        var root = engineIndexEntry("Object", "");
        var parent = engineIndexEntry("Parent", "Object");
        var child = engineIndexEntry("Child", "Parent");
        var noise = engineIndexEntry("Noise", "Object");
        var utilityOne = new ExtensionUtilityFunction("demo", "int", "math", false, 1, List.of());
        var utilityTwo = new ExtensionUtilityFunction("demo", "int", "math", false, 2, List.of());
        var enumOne = new ExtensionGlobalEnum("DemoEnum", false, List.of());
        var enumTwo = new ExtensionGlobalEnum("DemoEnum", true, List.of());
        var constantOne = new ExtensionGlobalConstant("GDCC_TEST_DUPLICATE_CONSTANT", 7L, false);
        var constantTwo = new ExtensionGlobalConstant("GDCC_TEST_DUPLICATE_CONSTANT", 9L, false);
        var singletonOne = new ExtensionSingleton("DemoSingleton", "Parent");
        var singletonTwo = new ExtensionSingleton("DemoSingleton", "Child");
        return Stream.of(
                Arguments.of("builtin_classes", "Vector2", extensionIndexApi(
                        List.of(builtin, builtin), List.of(), List.of(), List.of(), List.of(), List.of())),
                Arguments.of("classes", "Parent", extensionIndexApi(
                        List.of(), List.of(root, parent, child, noise, parent), List.of(), List.of(), List.of(), List.of())),
                Arguments.of("classes", "Noise", extensionIndexApi(
                        List.of(), List.of(root, parent, child, noise, noise), List.of(), List.of(), List.of(), List.of())),
                Arguments.of("utility_functions", "demo", extensionIndexApi(
                        List.of(), List.of(), List.of(utilityOne, utilityTwo), List.of(), List.of(), List.of())),
                Arguments.of("global_enums", "DemoEnum", extensionIndexApi(
                        List.of(), List.of(), List.of(), List.of(enumOne, enumTwo), List.of(), List.of())),
                Arguments.of("global_constants", "GDCC_TEST_DUPLICATE_CONSTANT", extensionIndexApi(
                        List.of(), List.of(), List.of(), List.of(), List.of(constantOne, constantTwo), List.of())),
                Arguments.of("singletons", "DemoSingleton", extensionIndexApi(
                        List.of(), List.of(root, parent, child), List.of(), List.of(), List.of(), List.of(singletonOne, singletonTwo)))
        );
    }

    private static ExtensionAPI extensionIndexApi(
            List<ExtensionBuiltinClass> builtins, List<ExtensionGdClass> classes,
            List<ExtensionUtilityFunction> utilities, List<ExtensionGlobalEnum> enums,
            List<ExtensionGlobalConstant> constants, List<ExtensionSingleton> singletons) {
        return new ExtensionAPI(null, List.of(), List.of(), constants, enums, utilities, builtins, classes,
                singletons, List.of());
    }

    private static ExtensionGdClass engineIndexEntry(String name, String parent) {
        return new ExtensionGdClass(name, false, true, parent, "core",
                List.of(), List.of(), List.of(), List.of(), List.of());
    }

    private static @NotNull ExtensionAPI singletonValidationFixtureApi(@NotNull List<ExtensionSingleton> singletons) {
        return new ExtensionAPI(
                null,
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of(new ExtensionGdClass(
                        "Node",
                        false,
                        true,
                        "Object",
                        "core",
                        List.of(),
                        List.of(),
                        List.of(),
                        List.of(),
                        List.of()
                )),
                singletons,
                List.of()
        );
    }

    @Test
    void findTypeShouldExplainBuiltinMappingGapWithoutImplyingBuiltinTypesAreUnsupported() {
        var registry = new ClassRegistry(new ExtensionAPI(
                null,
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of(new ExtensionBuiltinClass(
                        "CustomBuiltin",
                        false,
                        List.of(),
                        List.of(),
                        List.of(),
                        List.of(),
                        List.of(),
                        List.of()
                )),
                List.of(),
                List.of(),
                List.of()
        ));

        var exception = assertThrows(TypeParsingException.class, () -> registry.findType("CustomBuiltin"));
        assertEquals(
                "Name 'CustomBuiltin' is recognized as a Godot builtin class, but GDCC has no builtin-type mapping for it yet",
                exception.getMessage()
        );
    }

    @Test
    void findVirtualMethods() throws IOException {
        var api = ExtensionApiLoader.loadDefault();
        var registry = new ClassRegistry(api);
        var vMethodMap = registry.getVirtualMethods("Node3D");
        var expectSet = Set.of(
                "_get_focused_accessibility_element", "_enter_tree", "_unhandled_key_input",
                "_ready", "_shortcut_input", "_physics_process", "_process", "_input",
                "_get_accessibility_configuration_warnings", "_unhandled_input", "_exit_tree",
                "_get_configuration_warnings"
        );
        for (var expectName : expectSet) {
            assertTrue(vMethodMap.containsKey(expectName), () -> "Expected virtual method not found: " + expectName);
        }
        var processVirtual = vMethodMap.get("_process");
        assertNotNull(processVirtual);
        assertTrue(processVirtual.engineMethod());
        assertEquals(1, processVirtual.function().getParameterCount());
        assertEquals(GdFloatType.FLOAT, processVirtual.function().getParameter(0).getType());
        assertEquals(GdVoidType.VOID, processVirtual.function().getReturnType());
    }

    @Test
    void engineVirtualLookupShouldPreserveVisibleGdccShadowWhileStillExposingUnderlyingEngineContract() throws IOException {
        var registry = new ClassRegistry(ExtensionApiLoader.loadDefault());
        var shadowBase = new LirClassDef("ShadowBase", "Node");
        shadowBase.addFunction(abstractFunction("_process", GdVoidType.VOID, new ParameterSpec(
                "delta",
                GdVariantType.VARIANT,
                null
        )));
        registry.addGdccClass(shadowBase);
        registry.addGdccClass(new LirClassDef("ShadowChild", "ShadowBase"));

        var visibleVirtual = registry.getVirtualMethods("ShadowChild").get("_process");
        assertNotNull(visibleVirtual);
        assertEquals("ShadowBase", visibleVirtual.ownerClassName());
        assertFalse(visibleVirtual.engineMethod());
        assertEquals(GdVariantType.VARIANT, visibleVirtual.function().getParameter(0).getType());

        var engineVirtual = registry.findEngineVirtualMethod("ShadowChild", "_process");
        assertNotNull(engineVirtual);
        assertTrue(engineVirtual.engineMethod());
        assertEquals("Node", engineVirtual.ownerClassName());
        assertEquals(GdFloatType.FLOAT, engineVirtual.function().getParameter(0).getType());
    }

    @Test
    void engineVirtualLookupShouldIgnoreGdccOnlyAbstractMethods() throws IOException {
        var registry = new ClassRegistry(ExtensionApiLoader.loadDefault());
        var helperBase = new LirClassDef("HelperBase", "Node");
        helperBase.addFunction(abstractFunction("tick", GdVoidType.VOID));
        registry.addGdccClass(helperBase);
        registry.addGdccClass(new LirClassDef("HelperChild", "HelperBase"));

        var visibleVirtual = registry.getVirtualMethods("HelperChild").get("tick");
        assertNotNull(visibleVirtual);
        assertEquals("HelperBase", visibleVirtual.ownerClassName());
        assertFalse(visibleVirtual.engineMethod());
        assertNull(registry.findEngineVirtualMethod("HelperChild", "tick"));
    }

    @Test
    void findStaticFunctionInHierarchyShouldPreferNearestDeclaringOwner() throws IOException {
        var registry = new ClassRegistry(ExtensionApiLoader.loadDefault());
        var parent = new LirClassDef("StaticParent", "Node");
        var build = new LirFunctionDef("build");
        build.setStatic(true);
        build.setReturnType(GdIntType.INT);
        parent.addFunction(build);
        var child = new LirClassDef("StaticChild", "StaticParent");
        registry.addGdccClass(parent);
        registry.addGdccClass(child);

        var lookup = registry.findStaticFunctionInHierarchy("StaticChild", "build");
        assertNotNull(lookup);
        assertEquals("StaticParent", lookup.ownerClass().getName());
        assertEquals("build", lookup.function().getName());
        assertTrue(lookup.function().isStatic());
        assertNull(registry.findStaticFunctionInHierarchy("StaticChild", "missing"));
    }

    @Test
    void findPropertyInHierarchyShouldPreferNearestDeclaringOwnerAndMatchAnyStaticness() throws IOException {
        var registry = new ClassRegistry(ExtensionApiLoader.loadDefault());
        var parent = new LirClassDef("PropParent", "RefCounted");
        var parentShared = new LirPropertyDef("shared", GdIntType.INT);
        parentShared.setStatic(true);
        parent.addProperty(parentShared);
        parent.addProperty(new LirPropertyDef("inst", GdIntType.INT));
        var child = new LirClassDef("PropChild", "PropParent");
        registry.addGdccClass(parent);
        registry.addGdccClass(child);

        var inherited = registry.findPropertyInHierarchy("PropChild", "shared");
        assertNotNull(inherited);
        assertEquals("PropParent", inherited.ownerClass().getName());
        assertSame(parentShared, inherited.property());
        // The any-staticness variant is the skeleton conflict-check surface: instance members match too.
        assertNotNull(registry.findPropertyInHierarchy("PropChild", "inst"));
        assertNull(registry.findPropertyInHierarchy("PropChild", "missing"));
        assertNull(registry.findPropertyInHierarchy("MissingStart", "shared"));
    }

    @Test
    void findStaticPropertyInHierarchyShouldSkipInstanceMembersAndReachEngineRoots() throws IOException {
        var registry = new ClassRegistry(ExtensionApiLoader.loadDefault());
        var parent = new LirClassDef("StaticPropParent", "RefCounted");
        parent.addProperty(new LirPropertyDef("inst", GdIntType.INT));
        var staticProp = new LirPropertyDef("shared", GdIntType.INT);
        staticProp.setStatic(true);
        parent.addProperty(staticProp);
        var child = new LirClassDef("StaticPropChild", "StaticPropParent");
        registry.addGdccClass(parent);
        registry.addGdccClass(child);

        var lookup = registry.findStaticPropertyInHierarchy("StaticPropChild", "shared");
        assertNotNull(lookup);
        assertEquals("StaticPropParent", lookup.ownerClass().getName());
        assertSame(staticProp, lookup.property());
        // Instance members never satisfy the static route lookup, even with a matching name.
        assertNull(registry.findStaticPropertyInHierarchy("StaticPropChild", "inst"));
        // Engine classes expose only instance properties, so static lookup walks past them.
        assertNull(registry.findStaticPropertyInHierarchy("Node2D", "position"));
        assertNotNull(registry.findPropertyInHierarchy("Node2D", "position"));
    }

    @Test
    void checkAssignableSupportsContainerCovariance() throws IOException {
        var registry = new ClassRegistry(ExtensionApiLoader.loadDefault());
        assertTrue(registry.checkAssignable(
                new GdArrayType(GdIntType.INT),
                new GdArrayType(GdVariantType.VARIANT)
        ));
        assertTrue(registry.checkAssignable(
                new GdArrayType(new GdObjectType("Node3D")),
                new GdArrayType(new GdObjectType("Node"))
        ));
        assertTrue(registry.checkAssignable(
                new GdDictionaryType(GdStringNameType.STRING_NAME, GdIntType.INT),
                new GdDictionaryType(GdVariantType.VARIANT, GdVariantType.VARIANT)
        ));
        assertTrue(registry.checkAssignable(
                new GdDictionaryType(GdStringNameType.STRING_NAME, new GdObjectType("Node3D")),
                new GdDictionaryType(GdStringNameType.STRING_NAME, new GdObjectType("Node"))
        ));
    }

    @Test
    void checkAssignableRejectsNonCovariantContainerMismatch() throws IOException {
        var registry = new ClassRegistry(ExtensionApiLoader.loadDefault());
        assertFalse(registry.checkAssignable(
                new GdArrayType(GdIntType.INT),
                new GdArrayType(GdFloatType.FLOAT)
        ));
        assertFalse(registry.checkAssignable(
                new GdDictionaryType(GdIntType.INT, GdIntType.INT),
                new GdDictionaryType(GdFloatType.FLOAT, GdIntType.INT)
        ));
        assertFalse(registry.checkAssignable(
                new GdDictionaryType(GdStringNameType.STRING_NAME, GdIntType.INT),
                new GdDictionaryType(GdStringNameType.STRING_NAME, GdFloatType.FLOAT)
        ));
        assertFalse(registry.checkAssignable(
                new GdDictionaryType(GdIntType.INT, GdIntType.INT),
                new GdDictionaryType(GdStringType.STRING, GdIntType.INT)
        ));
        assertFalse(registry.checkAssignable(
                new GdDictionaryType(GdStringNameType.STRING_NAME, GdFloatType.FLOAT),
                new GdDictionaryType(GdStringNameType.STRING_NAME, GdIntType.INT)
        ));
    }

    @Test
    void checkAssignableRejectsFrontendOnlyBoundaryConversions() throws IOException {
        var registry = new ClassRegistry(ExtensionApiLoader.loadDefault());
        assertFalse(registry.checkAssignable(GdIntType.INT, GdFloatType.FLOAT));
        assertFalse(registry.checkAssignable(GdFloatType.FLOAT, GdIntType.INT));
        assertFalse(registry.checkAssignable(GdBoolType.BOOL, GdFloatType.FLOAT));
        assertFalse(registry.checkAssignable(GdIntType.INT, GdBoolType.BOOL));
        assertFalse(registry.checkAssignable(GdStringType.STRING, GdStringNameType.STRING_NAME));
        assertFalse(registry.checkAssignable(GdStringNameType.STRING_NAME, GdStringType.STRING));
        assertFalse(registry.checkAssignable(GdVariantType.VARIANT, GdIntType.INT));
        assertFalse(registry.checkAssignable(GdNilType.NIL, GdObjectType.OBJECT));
        assertFalse(registry.checkAssignable(GdIntVectorType.VECTOR2I, GdFloatVectorType.VECTOR2));
        assertFalse(registry.checkAssignable(GdIntVectorType.VECTOR3I, GdFloatVectorType.VECTOR3));
        assertFalse(registry.checkAssignable(GdIntVectorType.VECTOR4I, GdFloatVectorType.VECTOR4));
        assertFalse(registry.checkAssignable(GdFloatVectorType.VECTOR3, GdIntVectorType.VECTOR3I));
        assertFalse(registry.checkAssignable(GdIntVectorType.VECTOR2I, GdFloatVectorType.VECTOR3));
        assertFalse(registry.checkAssignable(new GdSignalType(), GdVariantType.VARIANT));
        assertFalse(registry.checkAssignable(GdVariantType.VARIANT, new GdSignalType()));
    }

    @Test
    void compatibilityTypeParsingShouldPreserveContainerShapeForUnknownLeafIdentifiers() throws IOException {
        var registry = new ClassRegistry(ExtensionApiLoader.loadDefault());

        assertEquals(
                new GdArrayType(new GdObjectType("FutureEnemy")),
                ClassRegistry.tryParseTextType("Array[FutureEnemy]")
        );
        assertEquals(
                new GdDictionaryType(GdStringType.STRING, new GdObjectType("FutureEnemy")),
                ClassRegistry.tryParseTextType("Dictionary[String, FutureEnemy]")
        );
        assertEquals(
                new GdArrayType(new GdObjectType("FutureEnemy")),
                registry.findType("Array[FutureEnemy]")
        );
        assertEquals(
                new GdDictionaryType(GdStringType.STRING, new GdObjectType("FutureEnemy")),
                registry.findType("Dictionary[String, FutureEnemy]")
        );

        assertNull(registry.tryResolveDeclaredType("Array[FutureEnemy]"));
        assertNull(registry.tryResolveDeclaredType("Dictionary[String, FutureEnemy]"));
    }

    @Test
    void compatibilityTypeParsingShouldRejectInvalidObjectIdentifiers() throws IOException {
        var registry = new ClassRegistry(ExtensionApiLoader.loadDefault());

        assertNull(ClassRegistry.tryParseTextType("1Enemy"));
        assertNull(ClassRegistry.tryParseTextType("bad-name"));
        assertNull(ClassRegistry.tryParseTextType("Array[1Enemy]"));
        assertNull(ClassRegistry.tryParseTextType("Dictionary[String, bad-name]"));

        assertNull(registry.findType("Array[1Enemy]"));
        assertNull(registry.findType("Dictionary[String, bad-name]"));
    }

    @Test
    void declaredTypeParsingShouldAllowBareContainerFamiliesButRejectStructuredNestedContainers() throws IOException {
        var registry = new ClassRegistry(ExtensionApiLoader.loadDefault());

        assertEquals(
                new GdArrayType(new GdArrayType(GdVariantType.VARIANT)),
                registry.tryResolveDeclaredType("Array[Array]")
        );
        assertEquals(
                new GdDictionaryType(GdStringType.STRING, new GdArrayType(GdVariantType.VARIANT)),
                registry.tryResolveDeclaredType("Dictionary[String, Array]")
        );

        assertNull(registry.tryResolveDeclaredType("Array[Array[int]]"));
        assertNull(registry.tryResolveDeclaredType("Dictionary[String, Array[int]]"));
    }

    @Test
    void findDefaultValues() throws IOException {
        var api = ExtensionApiLoader.loadDefault();
        var registry = new ClassRegistry(api);
        var defaultValueSet = new HashSet<String>();
        for (var gdClass : registry.getExtensionGdClassList()) {
            for (var method : gdClass.methods()) {
                for (var arg : method.arguments()) {
                    if (arg.defaultValue() != null) {
                        defaultValueSet.add(arg.defaultValue());
                    }
                }
            }
        }
        IO.println("Found " + defaultValueSet.size() + " unique default values across all API methods");
        IO.println(defaultValueSet);
    }

    @Test
    void utilitySignatureShouldNormalizeTypedarrayMetadataThroughRegistry() {
        var registry = new ClassRegistry(new ExtensionAPI(
                null,
                List.of(),
                List.of(),
                List.of(),
                List.of(
                        new ExtensionUtilityFunction(
                                "typedarray_default_utility",
                                "void",
                                "test",
                                false,
                                0,
                                List.of(
                                        new ExtensionFunctionArgument(
                                                "specialization_constants",
                                                "typedarray::RDPipelineSpecializationConstant",
                                                "Array[RDPipelineSpecializationConstant]([])",
                                                null
                                        )
                                )
                        )
                ),
                List.of(),
                List.of(
                        new ExtensionGdClass(
                                "RDPipelineSpecializationConstant",
                                false,
                                true,
                                "RefCounted",
                                "servers",
                                List.of(),
                                List.of(),
                                List.of(),
                                List.of(),
                                List.of()
                        )
                ),
                List.of(),
                List.of()
        ));

        var signature = registry.findUtilityFunctionSignature("typedarray_default_utility");
        assertNotNull(signature);
        assertEquals(1, signature.parameterCount());
        assertEquals(
                new GdArrayType(new GdObjectType("RDPipelineSpecializationConstant")),
                signature.parameters().getFirst().type()
        );
        assertEquals(
                "Array[RDPipelineSpecializationConstant]([])",
                signature.parameters().getFirst().defaultValue()
        );
    }

    @Test
    void utilityWithoutDeclaredReturnTypeNormalizesToVoidForSharedConsumers() throws IOException {
        var registry = new ClassRegistry(ExtensionApiLoader.loadDefault());

        var printUtility = assertInstanceOf(
                ExtensionUtilityFunction.class,
                registry.resolveFunctions("print").getFirst()
        );
        assertNull(printUtility.returnType());
        assertEquals(GdVoidType.VOID, printUtility.getReturnType());

        var printSignature = registry.findUtilityFunctionSignature("print");
        assertNotNull(printSignature);
        assertEquals(GdVoidType.VOID, printSignature.returnType());
    }

    @Test
    void extensionMetadataConsumersStillUseCompatibilityTextTypeParsingForUnknownObjectLeaves() {
        var utility = new ExtensionUtilityFunction(
                "spawn_wave",
                "Array[FutureEnemy]",
                "test",
                false,
                0,
                List.of(new ExtensionFunctionArgument(
                        "payload",
                        "Dictionary[String, FutureEnemy]",
                        null,
                        null
                ))
        );
        var builtinClass = new ExtensionBuiltinClass(
                "FutureCarrier",
                false,
                List.of(),
                List.of(new ExtensionBuiltinClass.ClassMethod(
                        "spawn_array",
                        "Array[FutureEnemy]",
                        false,
                        false,
                        false,
                        false,
                        0,
                        List.of(new ExtensionFunctionArgument("target", "FutureEnemy", null, null)),
                        List.of(),
                        new ExtensionBuiltinClass.ClassMethod.ReturnValue("Array[FutureEnemy]")
                )),
                List.of(),
                List.of(),
                List.of(new ExtensionBuiltinClass.MemberInfo("items", "Array[FutureEnemy]")),
                List.of()
        );
        var engineClass = new ExtensionGdClass(
                "FutureSpawner",
                false,
                true,
                "RefCounted",
                "test",
                List.of(),
                List.of(new ExtensionGdClass.ClassMethod(
                        "spawn_dictionary",
                        false,
                        false,
                        false,
                        false,
                        0,
                        List.of(),
                        new ExtensionGdClass.ClassMethod.ClassMethodReturn("Dictionary[String, FutureEnemy]"),
                        List.of(new ExtensionFunctionArgument("target", "FutureEnemy", null, null))
                )),
                List.of(),
                List.of(new ExtensionGdClass.PropertyInfo(
                        "queue",
                        "Array[FutureEnemy]",
                        true,
                        true,
                        "",
                        "get_queue",
                        "set_queue",
                        null
                )),
                List.of()
        );

        assertEquals(
                new GdArrayType(new GdObjectType("FutureEnemy")),
                utility.getReturnType()
        );
        assertEquals(
                new GdDictionaryType(GdStringType.STRING, new GdObjectType("FutureEnemy")),
                utility.getParameter(0).getType()
        );

        assertEquals(
                new GdArrayType(new GdObjectType("FutureEnemy")),
                engineClass.getProperties().getFirst().getType()
        );
        assertEquals(
                new GdObjectType("FutureEnemy"),
                engineClass.getFunctions().getFirst().getParameter(0).getType()
        );
        assertEquals(
                new GdDictionaryType(GdStringType.STRING, new GdObjectType("FutureEnemy")),
                engineClass.getFunctions().getFirst().getReturnType()
        );

        assertEquals(
                new GdArrayType(new GdObjectType("FutureEnemy")),
                builtinClass.getProperties().getFirst().getType()
        );
        assertEquals(
                new GdObjectType("FutureEnemy"),
                builtinClass.getFunctions().getFirst().getParameter(0).getType()
        );
        assertEquals(
                new GdArrayType(new GdObjectType("FutureEnemy")),
                builtinClass.getFunctions().getFirst().getReturnType()
        );
    }

    private record ParameterSpec(String name, GdType type, String defaultValueFunc) {
    }

    private static LirFunctionDef abstractFunction(String name, GdType returnType, ParameterSpec... parameters) {
        var function = new LirFunctionDef(name);
        function.setAbstract(true);
        function.setReturnType(returnType);
        for (var parameter : parameters) {
            function.addParameter(new LirParameterDef(parameter.name(), parameter.type(), parameter.defaultValueFunc(), function));
        }
        return function;
    }
}
