package gd.script.gdcc.hir;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.List;

/// A class declaration containing its members in declaration order.
///
/// @param name            the exact canonical class name
/// @param superName       the exact canonical parent class name
/// @param isAbstract      whether the class may leave instance contracts abstract
/// @param isTool          whether the source declaration is marked tool
/// @param sourceFile      the original logical source path, if present
/// @param sourceClassName the original source class name, if present
/// @param annotations     the direct annotations in declaration order
/// @param signals         the signal declarations in order
/// @param properties      the property declarations in order
/// @param functions       the function declarations in order
public record HirClass(
        @NotNull String name,
        @NotNull String superName,
        boolean isAbstract,
        boolean isTool,
        @Nullable String sourceFile,
        @Nullable String sourceClassName,
        @NotNull List<HirAnnotation> annotations,
        @NotNull List<HirSignal> signals,
        @NotNull List<HirProperty> properties,
        @NotNull List<HirFunctionDecl> functions
) {
    public HirClass {
        annotations = List.copyOf(annotations);
        signals = List.copyOf(signals);
        properties = List.copyOf(properties);
        functions = List.copyOf(functions);
    }

    @NotNull HirClass withFunctions(@NotNull List<HirFunctionDecl> functions) {
        return new HirClass(name, superName, isAbstract, isTool, sourceFile, sourceClassName, annotations,
                signals, properties, functions);
    }
}
