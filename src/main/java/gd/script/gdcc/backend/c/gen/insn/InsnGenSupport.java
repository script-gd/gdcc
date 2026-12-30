package gd.script.gdcc.backend.c.gen.insn;

import gd.script.gdcc.backend.c.gen.CBodyBuilder;
import gd.script.gdcc.backend.c.gen.PackedRefCNames;
import gd.script.gdcc.lir.LirVariable;
import gd.script.gdcc.type.GdArrayType;
import gd.script.gdcc.type.GdCompilerType;
import gd.script.gdcc.type.GdNilType;
import gd.script.gdcc.type.GdObjectType;
import gd.script.gdcc.type.GdPackedArrayType;
import gd.script.gdcc.type.GdType;
import gd.script.gdcc.type.GdVariantType;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Objects;

/// Shared helper for instruction generators.
///
/// Centralizes:
/// - variant operand materialization (pack non-Variant to temporary Variant)
/// - Nil -> Variant materialization via the dedicated nullary constructor
/// - argument code rendering with preCode handling and temp-guard validation
final class InsnGenSupport {
    private InsnGenSupport() {
    }

    static void rejectCompilerOnlyVariable(@NotNull CBodyBuilder bodyBuilder,
                                           @NotNull LirVariable variable,
                                           @NotNull String useSite) {
        if (variable.type() instanceof GdCompilerType compilerOnlyType) {
            throw bodyBuilder.invalidInsn(
                    "compiler-only type leaked into " + useSite + " variable '" + variable.id() +
                            "': " + compilerOnlyType.getTypeName()
            );
        }
    }

    static void rejectCompilerOnlyType(@NotNull CBodyBuilder bodyBuilder,
                                       @NotNull GdType type,
                                       @NotNull String useSite) {
        if (type instanceof GdCompilerType compilerOnlyType) {
            throw bodyBuilder.invalidInsn(
                    "compiler-only type leaked into " + useSite + ": " + compilerOnlyType.getTypeName()
            );
        }
    }

    /// `Nil` does not belong to the unary `godot_new_Variant_with_<Type>` family.
    static void packVariantAssign(@NotNull CBodyBuilder bodyBuilder,
                                  @NotNull CBodyBuilder.TargetRef target,
                                  @NotNull LirVariable valueVar) {
        rejectCompilerOnlyVariable(bodyBuilder, valueVar, "Variant pack source");
        packVariantAssign(bodyBuilder, target, bodyBuilder.valueOfVar(valueVar));
    }

    static void packVariantAssign(@NotNull CBodyBuilder bodyBuilder,
                                  @NotNull CBodyBuilder.TargetRef target,
                                  @NotNull CBodyBuilder.ValueRef value) {
        if (value.type() instanceof GdNilType) {
            bodyBuilder.callAssign(target, "godot_new_Variant_nil", GdVariantType.VARIANT, List.of());
            return;
        }

        var packFunctionName = bodyBuilder.helper().renderPackFunctionName(value.type());
        bodyBuilder.callAssign(target, packFunctionName, GdVariantType.VARIANT, List.of(value));
    }

    /// @param liveTemps initialized, instruction-owned temps in declaration order (including any
    ///                  temporary source); a rejected packed payload bypasses the caller's cleanup
    static void unpackVariantAssign(@NotNull CBodyBuilder bodyBuilder,
                                    @NotNull CBodyBuilder.TargetRef target,
                                    @NotNull GdType targetType,
                                    @NotNull CBodyBuilder.ValueRef variantValue,
                                    @NotNull String useSite,
                                    @Nullable CBodyBuilder.TempVar @NotNull ... liveTemps) {
        rejectCompilerOnlyType(bodyBuilder, targetType, useSite);
        if (targetType instanceof GdPackedArrayType packedTargetType) {
            emitPackedUnpackAssign(bodyBuilder, target, packedTargetType, variantValue, useSite, liveTemps);
            return;
        }
        var unpackFunctionName = bodyBuilder.helper().renderUnpackFunctionName(targetType);
        if (targetType instanceof GdObjectType objectType) {
            // Object unpack materializes a BORROWED fat pointer; destination slot decides retain.
            var variantArg = bodyBuilder.renderArgument(variantValue, false);
            if (variantArg.preCode() != null && !variantArg.preCode().isBlank()) {
                bodyBuilder.appendRaw(variantArg.preCode());
            }
            if (!variantArg.temps().isEmpty()) {
                throw bodyBuilder.invalidInsn("object Variant unpack must not require temporaries at " + useSite);
            }
            bodyBuilder.assignVar(
                    target,
                    bodyBuilder.valueOfExpr(
                            unpackFunctionName + "(" + variantArg.code() + ")",
                            objectType,
                            CBodyBuilder.PtrKind.FAT_PTR
                    )
            );
            return;
        }
        bodyBuilder.callAssign(target, unpackFunctionName, targetType, List.of(variantValue));
    }

    /// Variant -> packed unpack:
    /// - exact family payload: identity-sharing Variant holder copy (three-way sharing is the
    ///   contract — no struct detach at the boundary);
    /// - Array payload: cross-type conversion through whitelist (d) `new_from_array`, producing an
    ///   independent array (interpreter-probed behavior for `var p: Packed*Array = variantArray`);
    /// - any other payload kind: runtime type error with default-return, matching the
    ///   interpreter's failed typed assignment (the statement does not take effect).
    private static void emitPackedUnpackAssign(@NotNull CBodyBuilder bodyBuilder,
                                               @NotNull CBodyBuilder.TargetRef target,
                                               @NotNull GdPackedArrayType packedTargetType,
                                               @NotNull CBodyBuilder.ValueRef variantValue,
                                               @NotNull String useSite,
                                               @Nullable CBodyBuilder.TempVar @NotNull ... liveTemps) {
        var variantArg = bodyBuilder.renderArgument(variantValue, false);
        if (variantArg.preCode() != null && !variantArg.preCode().isBlank()) {
            bodyBuilder.appendRaw(variantArg.preCode());
        }
        if (!variantArg.temps().isEmpty()) {
            throw bodyBuilder.invalidInsn("packed Variant unpack must not require temporaries at " + useSite);
        }
        var variantAddrExpr = variantArg.code();

        bodyBuilder.appendLine("if (" + PackedRefCNames.isExpr(packedTargetType, variantAddrExpr) + ") {");
        // Carrier-first overwrite discipline: the identity-sharing holder copy is produced BEFORE
        // the old slot value is destroyed, so this branch stays safe even if a future route ever
        // aliases the source Variant and the target packed slot (same discipline as
        // CBodyBuilder's stable-carrier slot writes).
        bodyBuilder.moveOwnedCallIntoSlot(
                target,
                "godot_new_Variant_with_Variant(" + variantAddrExpr + ")",
                packedTargetType
        );
        bodyBuilder.appendLine("} else if (godot_variant_get_type(" + variantAddrExpr
                + ") == GDEXTENSION_VARIANT_TYPE_ARRAY) {");
        var arrayTemp = bodyBuilder.newTempVariable("packed_unpack_array",
                new GdArrayType(GdVariantType.VARIANT),
                "godot_new_Array_with_Variant(" + variantAddrExpr + ")");
        bodyBuilder.declareTempVar(arrayTemp);
        bodyBuilder.callAssign(target, PackedRefCNames.helperName(packedTargetType, "new_from_array"),
                packedTargetType, List.of(arrayTemp));
        bodyBuilder.destroyTempVar(arrayTemp);
        bodyBuilder.appendLine("} else {");
        emitRuntimeFailureReturn(bodyBuilder,
                "Cannot assign Variant of incompatible payload type to " + packedTargetType.getTypeName()
                        + " (" + useSite + ")", liveTemps);
        bodyBuilder.appendLine("}");
        // The generated failure branch consumes these values; either successful conversion still owns them.
        for (var temp : liveTemps) {
            if (temp != null) {
                temp.setInitialized(true);
            }
        }
    }

    static @NotNull VariantOperand materializeVariantOperand(@NotNull CBodyBuilder bodyBuilder,
                                                             @NotNull LirVariable operandVar,
                                                             @NotNull String tempPrefix) {
        if (operandVar.type() instanceof GdVariantType) {
            return new VariantOperand(bodyBuilder.valueOfVar(operandVar), null);
        }

        var tempVariant = bodyBuilder.newTempVariable(tempPrefix, GdVariantType.VARIANT);
        bodyBuilder.declareTempVar(tempVariant);
        packVariantAssign(bodyBuilder, tempVariant, operandVar);
        return new VariantOperand(tempVariant, tempVariant);
    }

    static @NotNull String renderArgumentCode(@NotNull CBodyBuilder bodyBuilder,
                                              @NotNull CBodyBuilder.ValueRef valueRef,
                                              @NotNull String instructionContext) {
        var rendered = bodyBuilder.renderArgument(valueRef, false);
        if (rendered.preCode() != null && !rendered.preCode().isBlank()) {
            bodyBuilder.appendRaw(rendered.preCode());
        }
        if (!rendered.temps().isEmpty()) {
            throw bodyBuilder.invalidInsn("Unexpected temporary variables in argument code for " +
                    instructionContext + ": " +
                    rendered.temps().stream().map(CBodyBuilder.TempVar::name).toList());
        }
        return rendered.code();
    }

    /// Destroys any still-initialized temps in reverse declaration order (last-in first-out).
    static void destroyInitializedTemps(@NotNull CBodyBuilder bodyBuilder,
                                        @Nullable CBodyBuilder.TempVar @NotNull ... temps) {
        for (var i = temps.length - 1; i >= 0; i--) {
            var temp = temps[i];
            if (temp != null) {
                bodyBuilder.destroyTempVar(temp);
            }
        }
    }

    /// Prints a stable runtime error, destroys the listed temps, then leaves via default-return cleanup.
    static void emitRuntimeFailureReturn(@NotNull CBodyBuilder bodyBuilder,
                                         @NotNull String errorDescription,
                                         @Nullable CBodyBuilder.TempVar @NotNull ... tempsToDestroy) {
        bodyBuilder.appendLine(
                "GDCC_PRINT_RUNTIME_ERROR(\"" + errorDescription + "\", __func__, __FILE__, __LINE__);"
        );
        destroyInitializedTemps(bodyBuilder, tempsToDestroy);
        bodyBuilder.returnDefault();
    }

    record VariantOperand(@NotNull CBodyBuilder.ValueRef variantValue,
                          @Nullable CBodyBuilder.TempVar tempVar) {
        VariantOperand {
            Objects.requireNonNull(variantValue);
        }
    }
}
