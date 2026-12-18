package gd.script.gdcc.scope;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.List;

/// Synthetic GDScript signatures and their direct runtime routes, in registration order.
public enum GdScriptLanguageUtility {
    LEN("len", "int", false, "gdcc_len", List.of(new Parameter("var", "Variant"))),
    CHAR("char", "String", false, "gdcc_char", List.of(new Parameter("code", "int"))),
    ORD("ord", "int", false, "gdcc_ord", List.of(new Parameter("char", "String"))),
    // The runtime returns Array, and the declared signature has no fixed arguments.
    RANGE("range", "Array", true, "gdcc_range", List.of()),
    IS_INSTANCE_OF("is_instance_of", "bool", false, "gdcc_is_instance_of_global",
            List.of(new Parameter("value", "Variant"), new Parameter("type", "Variant"))),
    // Lowering rewrites this to a ResourceLoader call instead of a direct runtime helper.
    LOAD("load", "Resource", false, null, List.of(new Parameter("path", "String")));

    private static final List<GdScriptLanguageUtility> DEFINITIONS = List.of(values());

    private final String functionName;
    private final String returnType;
    private final boolean vararg;
    private final @Nullable String directCName;
    private final List<Parameter> parameters;

    GdScriptLanguageUtility(String functionName, String returnType, boolean vararg,
                            @Nullable String directCName, List<Parameter> parameters) {
        this.functionName = functionName;
        this.returnType = returnType;
        this.vararg = vararg;
        this.directCName = directCName;
        this.parameters = parameters;
    }

    public static @NotNull List<GdScriptLanguageUtility> definitions() {
        return DEFINITIONS;
    }

    public static @Nullable GdScriptLanguageUtility find(String canonicalName) {
        for (var definition : DEFINITIONS) {
            if (definition.functionName.equals(canonicalName)) {
                return definition;
            }
        }
        return null;
    }

    public String functionName() {
        return functionName;
    }

    public String returnType() {
        return returnType;
    }

    public boolean isVararg() {
        return vararg;
    }

    public @Nullable String directCName() {
        return directCName;
    }

    public List<Parameter> parameters() {
        return parameters;
    }

    /// @param name the signature's parameter name
    /// @param type the parameter's extension metadata type
    public record Parameter(String name, String type) {
    }
}
