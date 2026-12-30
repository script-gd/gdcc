package gd.script.gdcc.frontend.lowering;

import dev.superice.gdparser.frontend.ast.PropertyAccessor;
import gd.script.gdcc.frontend.sema.FrontendBinding;
import gd.script.gdcc.frontend.sema.FrontendBindingKind;
import gd.script.gdcc.insn.PropertyAccessMode;
import gd.script.gdcc.lir.LirPropertyDef;
import gd.script.gdcc.type.GdArrayType;
import gd.script.gdcc.type.GdDictionaryType;
import gd.script.gdcc.type.GdObjectType;
import gd.script.gdcc.type.GdPackedArrayType;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/// One property layer, shared by CFG scheduling and instruction emission. Reads and writes
/// are independent: a getter changing a component reads storage but still calls the setter.
///
/// @param liveField an ordinary read can use the current field after a key runs
/// @param liveAssignmentRoot an assignment can delay the root read or refresh it during commit
public record FrontendPropertyAccess(
        @NotNull PropertyAccessMode readMode,
        @NotNull PropertyAccessMode writeMode,
        boolean liveField,
        boolean liveAssignmentRoot
) {
    public static final FrontendPropertyAccess DEFAULT =
            new FrontendPropertyAccess(PropertyAccessMode.DEFAULT, PropertyAccessMode.DEFAULT, false, false);
    private static final FrontendPropertyAccess LIVE_FIELD =
            new FrontendPropertyAccess(PropertyAccessMode.DEFAULT, PropertyAccessMode.DEFAULT, true, true);

    public static @NotNull FrontendPropertyAccess forBareName(
            @Nullable FunctionLoweringContext context,
            @NotNull FrontendBinding binding
    ) {
        if (binding.kind() != FrontendBindingKind.PROPERTY
                || !(binding.declarationSite() instanceof LirPropertyDef property)) {
            return DEFAULT;
        }
        var getter = property.getGetterFunc();
        var setter = property.getSetterFunc();
        if (getter == null && setter == null) {
            return property.isStatic() ? DEFAULT : LIVE_FIELD;
        }
        var ordinary = getter == null ? directRead(property, PropertyAccessMode.DEFAULT) : DEFAULT;
        if (context == null || context.kind() != FunctionLoweringContext.Kind.EXECUTABLE_BODY
                || context.targetFunction().isStatic() != property.isStatic()) {
            return ordinary;
        }
        // Overrides keep the declaring property, but have their own implementation.
        // A single function can also implement more than one property's accessor.
        var function = context.targetFunction();
        for (var implementation : context.analysisData().accessorsFor(context.sourceOwner())) {
            if (implementation.function() != function || implementation.property() != property) {
                continue;
            }
            var direction = implementation.accessor().kind();
            if (direction == PropertyAccessor.Kind.GET && function.getName().equals(getter)) {
                return directRead(property, PropertyAccessMode.RAW);
            }
            if (direction == PropertyAccessor.Kind.SET && function.getName().equals(setter)) {
                var live = !property.isStatic() && getter == null;
                return new FrontendPropertyAccess(PropertyAccessMode.DEFAULT, PropertyAccessMode.RAW, live, live);
            }
        }
        return ordinary;
    }

    /// A setter receives the modified snapshot, not a field rebound by the RHS. Only a
    /// statically shared root bypasses that setter; a Variant might still hold a value type.
    private static @NotNull FrontendPropertyAccess directRead(
            @NotNull LirPropertyDef property, @NotNull PropertyAccessMode readMode
    ) {
        // Even a raw static load is a snapshot, never a live instance field.
        if (property.isStatic()) {
            return new FrontendPropertyAccess(readMode, PropertyAccessMode.DEFAULT, false, false);
        }
        var shared = switch (property.getType()) {
            case GdArrayType _, GdDictionaryType _, GdObjectType _, GdPackedArrayType _ -> true;
            default -> false;
        };
        return new FrontendPropertyAccess(readMode, PropertyAccessMode.DEFAULT, true,
                property.getSetterFunc() == null || shared);
    }
}
