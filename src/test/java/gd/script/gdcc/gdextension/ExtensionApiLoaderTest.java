package gd.script.gdcc.gdextension;

import gd.script.gdcc.scope.PropertyDef;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

public class ExtensionApiLoaderTest {
    @Test
    void loadExtensionApiFromResource() throws IOException {
        var api = ExtensionApiLoader.loadDefault();
        assertNotNull(api, "api should not be null");
        // basic header checks
        assertNotNull(api.header(), "header should not be null");
        assertEquals(4, api.header().versionMajor());
        assertEquals(5, api.header().versionMinor());
        assertTrue(api.globalEnums() != null && !api.globalEnums().isEmpty());

        // Round-trip: serialize then ensure serialization produces non-empty JSON
        var json = ExtensionApiLoader.toJson(api);
        assertNotNull(json);
        assertTrue(json.length() > 100);

        // Check builtin class 'String' has constructors
        var builtinString = api.builtinClasses().stream().filter(c -> "String".equals(c.name())).findFirst();
        assertTrue(builtinString.isPresent(), "builtin class String should be present");
        var stringClass = builtinString.get();
        assertNotNull(stringClass.constructors(), "String constructors should not be null");
        assertFalse(stringClass.constructors().isEmpty());

        // Check a strong example class: AESContext in classes (has enums, constructors, hasDestructor)
        var aesOpt = api.classes().stream().filter(c -> "AESContext".equals(c.name())).findFirst();
        assertTrue(aesOpt.isPresent(), "AESContext class should be present");
        var aes = aesOpt.get();
        assertNotNull(aes.enums(), "AES enums should not be null");
        assertFalse(aes.enums().isEmpty());

        // builtin members/constants fields exist (may be empty)
        assertNotNull(stringClass.members());
        assertNotNull(stringClass.constants());
    }

    @Test
    void checkDefaultValueParsing() throws IOException {
        var arguments = ExtensionApiLoader.loadDefault().classes().stream()
                .filter(cls -> cls.name().equals("PhysicsBody2D"))
                .flatMap(cls -> cls.methods().stream())
                .filter(method -> method.name().equals("test_move"))
                .findFirst().orElseThrow().arguments();
        assertEquals(List.of("from", "motion", "collision", "safe_margin", "recovery_as_collision"),
                arguments.stream().map(ExtensionFunctionArgument::name).toList());
        assertNull(arguments.getFirst().defaultValue());
        assertNull(arguments.get(1).defaultValue());
        assertEquals("null", arguments.get(2).defaultValue());
        assertEquals("0.08", arguments.get(3).defaultValue());
        assertEquals("false", arguments.getLast().defaultValue());
    }

    @Test
    void builtinConstantTypeShouldBeParsed() throws IOException {
        var api = ExtensionApiLoader.loadDefault();
        var vector3Class = api.builtinClasses().stream()
                .filter(builtinClass -> "Vector3".equals(builtinClass.name()))
                .findFirst()
                .orElseThrow();
        var backConstant = vector3Class.constants().stream()
                .filter(constant -> "BACK".equals(constant.name()))
                .findFirst()
                .orElseThrow();
        assertEquals("Vector3", backConstant.type());
        assertEquals("Vector3(0, 0, 1)", backConstant.value());
    }

    @Test
    void builtinMembersShouldBeParsedAndNormalizedIntoPropertySurface() throws IOException {
        var api = ExtensionApiLoader.loadDefault();

        var vector3Class = api.builtinClasses().stream()
                .filter(builtinClass -> "Vector3".equals(builtinClass.name()))
                .findFirst()
                .orElseThrow();
        assertEquals(List.of("x", "y", "z"), vector3Class.members().stream().map(ExtensionBuiltinClass.MemberInfo::name).toList());
        assertTrue(vector3Class.getProperties().stream().map(PropertyDef::getName).toList().containsAll(List.of("x", "y", "z")));

        var colorClass = api.builtinClasses().stream()
                .filter(builtinClass -> "Color".equals(builtinClass.name()))
                .findFirst()
                .orElseThrow();
        assertTrue(colorClass.members().stream().map(ExtensionBuiltinClass.MemberInfo::name).toList().containsAll(List.of("r", "g", "b", "a")));
        assertTrue(colorClass.getProperties().stream().map(PropertyDef::getName).toList().containsAll(List.of("r", "g", "b", "a")));
    }
}
