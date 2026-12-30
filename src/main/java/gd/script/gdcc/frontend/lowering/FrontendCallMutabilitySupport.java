package gd.script.gdcc.frontend.lowering;

import gd.script.gdcc.frontend.sema.FrontendCallResolutionKind;
import gd.script.gdcc.frontend.sema.FrontendCallResolutionStatus;
import gd.script.gdcc.frontend.sema.FrontendReceiverKind;
import gd.script.gdcc.frontend.sema.FrontendResolvedCall;
import gd.script.gdcc.gdextension.ExtensionBuiltinClass;
import gd.script.gdcc.gdextension.ExtensionGdClass;
import gd.script.gdcc.type.GdCallableType;
import gd.script.gdcc.type.GdSignalType;
import org.jetbrains.annotations.NotNull;

import java.util.Objects;

/// A dynamic call can mutate shared contents, so it keeps direct-slot alias eligibility and
/// conservative parameter storage. That does not imply the receiver value needs storing back.
public final class FrontendCallMutabilitySupport {
    private FrontendCallMutabilitySupport() {
    }

    public static boolean mayMutateReceiver(@NotNull FrontendResolvedCall resolvedCall) {
        var actualResolvedCall = Objects.requireNonNull(resolvedCall, "resolvedCall must not be null");
        if (actualResolvedCall.receiverKind() != FrontendReceiverKind.INSTANCE) {
            return false;
        }
        if (actualResolvedCall.status() == FrontendCallResolutionStatus.DYNAMIC) {
            return actualResolvedCall.callKind() == FrontendCallResolutionKind.DYNAMIC_FALLBACK;
        }
        if (actualResolvedCall.status() != FrontendCallResolutionStatus.RESOLVED
                || actualResolvedCall.callKind() != FrontendCallResolutionKind.INSTANCE_METHOD) {
            return false;
        }
        // bindv returns a new Callable; connect/disconnect change the signal owner's connections.
        // Their non-const metadata does not mean the handle itself changes.
        if (actualResolvedCall.receiverType() instanceof GdCallableType
                || actualResolvedCall.receiverType() instanceof GdSignalType) {
            return false;
        }
        return switch (actualResolvedCall.declarationSite()) {
            case ExtensionBuiltinClass.ClassMethod builtinMethod -> !builtinMethod.isConst();
            case ExtensionGdClass.ClassMethod engineMethod -> !engineMethod.isConst();
            case null, default -> true;
        };
    }
}
