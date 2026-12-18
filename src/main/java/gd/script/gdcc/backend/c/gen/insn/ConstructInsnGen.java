package gd.script.gdcc.backend.c.gen.insn;

import gd.script.gdcc.backend.c.gen.CBodyBuilder;
import gd.script.gdcc.backend.c.gen.CInsnGen;
import gd.script.gdcc.backend.c.gen.CHrxIdentityCatalog;
import gd.script.gdcc.backend.c.gen.StandaloneCallableSpecSupport;
import gd.script.gdcc.enums.GdInstruction;
import gd.script.gdcc.gdextension.ExtensionGdClass;
import gd.script.gdcc.insn.ConstructArrayInsn;
import gd.script.gdcc.insn.ConstructBuiltinInsn;
import gd.script.gdcc.insn.ConstructDictionaryInsn;
import gd.script.gdcc.insn.ConstructLambdaInsn;
import gd.script.gdcc.insn.ConstructObjectInsn;
import gd.script.gdcc.insn.ConstructCallableInsn;
import gd.script.gdcc.insn.ConstructSignalInsn;
import gd.script.gdcc.insn.ConstructStandaloneCallableInsn;
import gd.script.gdcc.insn.ConstructionInstruction;
import gd.script.gdcc.insn.LirSlot;
import gd.script.gdcc.insn.Operand;
import gd.script.gdcc.insn.Phase.Lir;
import gd.script.gdcc.insn.StandaloneCallableKind;
import gd.script.gdcc.lir.LirVariable;
import gd.script.gdcc.scope.ClassDef;
import gd.script.gdcc.scope.FunctionDef;
import gd.script.gdcc.scope.RefCountedStatus;
import gd.script.gdcc.type.GdArrayType;
import gd.script.gdcc.type.GdDictionaryType;
import gd.script.gdcc.type.GdObjectType;
import gd.script.gdcc.type.GdPackedArrayType;
import gd.script.gdcc.type.GdCallableType;
import gd.script.gdcc.type.GdCompilerType;
import gd.script.gdcc.type.GdNilType;
import gd.script.gdcc.type.GdSignalType;
import gd.script.gdcc.type.GdType;
import gd.script.gdcc.type.GdVariantType;
import gd.script.gdcc.type.GdVoidType;
import gd.script.gdcc.util.StringUtil;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;

import static gd.script.gdcc.insn.LirSlot.defId;
import static gd.script.gdcc.insn.LirSlot.useId;

/// C code generator for construct instructions:
/// - construct_builtin
/// - construct_array
/// - construct_dictionary
/// - construct_object
/// - construct_signal
/// - construct_callable
/// - construct_standalone_callable
/// - construct_lambda
public final class ConstructInsnGen implements CInsnGen<ConstructionInstruction<Lir>> {
    private record ObjectConstructTarget(
            @NotNull GdObjectType constructedType,
            @NotNull ClassDef classDef,
            boolean needsExternalRefCountedInit
    ) {
    }

    @Override
    public @NotNull EnumSet<GdInstruction> getInsnOpcodes() {
        return EnumSet.of(
                GdInstruction.CONSTRUCT_BUILTIN,
                GdInstruction.CONSTRUCT_ARRAY,
                GdInstruction.CONSTRUCT_DICTIONARY,
                GdInstruction.CONSTRUCT_OBJECT,
                GdInstruction.CONSTRUCT_SIGNAL,
                GdInstruction.CONSTRUCT_CALLABLE,
                GdInstruction.CONSTRUCT_STANDALONE_CALLABLE,
                GdInstruction.CONSTRUCT_LAMBDA
        );
    }

    @Override
    public void generateCCode(@NotNull CBodyBuilder bodyBuilder) {
        var instruction = bodyBuilder.getCurrentInsn(this);
        var resultVar = resolveResultVariable(bodyBuilder, instruction);
        var target = bodyBuilder.targetOfVar(resultVar);

        try {
            switch (instruction) {
                case ConstructBuiltinInsn(_, var args) -> {
                    var ctorArgs = resolveConstructorArguments(bodyBuilder, args);
                    bodyBuilder.helper().builtinBuilder().constructBuiltin(bodyBuilder, target, ctorArgs);
                }
                case ConstructArrayInsn(_, var className) -> {
                    switch (resultVar.type()) {
                        case GdArrayType arrayType -> {
                            validateArrayTypeHint(bodyBuilder, className, arrayType);
                            bodyBuilder.helper().builtinBuilder().constructBuiltin(bodyBuilder, target, List.of());
                        }
                        case GdPackedArrayType _ -> {
                            validatePackedArrayTypeHint(bodyBuilder, className);
                            bodyBuilder.helper().builtinBuilder().constructBuiltin(bodyBuilder, target, List.of());
                        }
                        default -> throw bodyBuilder.invalidInsn(
                                "Result variable ID '" + resultVar.id() + "' must be Array or Packed*Array type"
                        );
                    }
                }
                case ConstructDictionaryInsn(_, var keyClassName, var valueClassName) -> {
                    if (!(resultVar.type() instanceof GdDictionaryType dictionaryType)) {
                        throw bodyBuilder.invalidInsn("Result variable ID '" + resultVar.id() + "' must be Dictionary type");
                    }
                    validateDictionaryTypeHint(bodyBuilder, keyClassName, valueClassName, dictionaryType);
                    bodyBuilder.helper().builtinBuilder().constructBuiltin(bodyBuilder, target, List.of());
                }
                case ConstructObjectInsn(_, var className) -> {
                    var objectTarget = validateConstructObjectTarget(bodyBuilder, resultVar, className);
                    if (objectTarget.classDef() instanceof ExtensionGdClass) {
                        bodyBuilder.recordUsedEngineConstructor(objectTarget.constructedType());
                    }
                    var constructCall = renderObjectConstructCall(objectTarget);
                    bodyBuilder.assignVar(
                            target,
                            // `construct_object` materializes a fresh object. Mark it as OWNED here so
                            // the destination slot consumes the constructor result instead of retaining it again.
                            bodyBuilder.valueOfOwnedExpr(
                                    constructCall,
                                    objectTarget.constructedType(),
                                    CBodyBuilder.PtrKind.RAW_PRODUCER
                            )
                    );
                }
                case ConstructSignalInsn(_, var receiver, var signalName) -> {
                    var receiverVarId = useId(receiver);
                    if (!(resultVar.type() instanceof GdSignalType)) {
                        throw bodyBuilder.invalidInsn(
                                "Result variable ID '" + resultVar.id() + "' must be Signal type for construct_signal"
                        );
                    }
                    var receiverVar = resolveSignalReceiverVariable(bodyBuilder, receiverVarId);
                    var livePtr = bodyBuilder.renderLiveGodotObjectPtr(
                            bodyBuilder.valueOfVar(receiverVar).generateCode(),
                            (GdObjectType) receiverVar.type()
                    );
                    bodyBuilder.assignVar(
                            target,
                            // Signal is a destroyable builtin value and only stores a non-owning ObjectID.
                            bodyBuilder.valueOfExpr(
                                    "godot_new_Signal_with_Object_StringName("
                                            + livePtr
                                            + ", "
                                            + CBodyBuilder.renderStaticStringNameLiteral(signalName)
                                            + ")",
                                    resultVar.type()
                            )
                    );
                }
                case ConstructCallableInsn(_, var receiver, var methodName) -> {
                var receiverVarId = useId(receiver);
                    if (!(resultVar.type() instanceof GdCallableType)) {
                        throw bodyBuilder.invalidInsn(
                                "Result variable ID '" + resultVar.id() + "' must be Callable type for construct_callable"
                        );
                    }
                    emitConstructCallable(bodyBuilder, target, resultVar, receiverVarId, methodName);
                }
                case ConstructStandaloneCallableInsn(_, var kind, var ownerName, var callableName) -> {
                    if (!(resultVar.type() instanceof GdCallableType)) {
                        throw bodyBuilder.invalidInsn(
                                "Result variable ID '" + resultVar.id()
                                        + "' must be Callable type for construct_standalone_callable"
                        );
                    }
                    emitConstructStandaloneCallable(bodyBuilder, target, resultVar, kind, ownerName, callableName);
                }
                case ConstructLambdaInsn(_, var lambdaName, var captures) -> {
                    if (!(resultVar.type() instanceof GdCallableType)) {
                        throw bodyBuilder.invalidInsn(
                                "Result variable ID '" + resultVar.id()
                                        + "' must be Callable type for construct_lambda"
                        );
                    }
                    emitConstructLambda(bodyBuilder, target, resultVar, lambdaName, captures);
                }
                default -> throw bodyBuilder.invalidInsn(
                        "Unsupported construction instruction: " + instruction.opcode().opcode()
                );
            }
        } catch (IllegalArgumentException ex) {
            throw bodyBuilder.invalidInsn(ex.getMessage());
        }
    }

    private @NotNull LirVariable resolveResultVariable(@NotNull CBodyBuilder bodyBuilder,
                                                       @NotNull ConstructionInstruction<Lir> instruction) {
        var resultId = defId(instruction.result());
        if (resultId == null) {
            throw bodyBuilder.invalidInsn("Construction instruction missing result variable ID");
        }
        var resultVar = bodyBuilder.func().getVariableById(resultId);
        if (resultVar == null) {
            throw bodyBuilder.invalidInsn("Result variable ID '" + resultId + "' does not exist");
        }
        if (resultVar.ref()) {
            throw bodyBuilder.invalidInsn("Result variable ID '" + resultId + "' cannot be a reference");
        }
        return resultVar;
    }

    private @NotNull LirVariable resolveSignalReceiverVariable(
            @NotNull CBodyBuilder bodyBuilder,
            @NotNull String receiverVarId
    ) {
        var actualReceiverId = StringUtil.requireTrimmedNonBlank(receiverVarId, "construct_signal receiver");
        var receiverVar = bodyBuilder.func().getVariableById(actualReceiverId);
        if (receiverVar == null) {
            throw bodyBuilder.invalidInsn("construct_signal receiver variable ID '" + actualReceiverId + "' not found");
        }
        if (!(receiverVar.type() instanceof GdObjectType)) {
            throw bodyBuilder.invalidInsn(
                    "construct_signal receiver variable ID '" + actualReceiverId + "' must be Object type"
            );
        }
        return receiverVar;
    }

    /// Object receivers use the ObjectID constructor. Non-Object builtins pack a
    /// temporary Variant and use `godot_Callable_create`. Variant receivers stay illegal.
    private void emitConstructCallable(
            @NotNull CBodyBuilder bodyBuilder,
            @NotNull CBodyBuilder.TargetRef target,
            @NotNull LirVariable resultVar,
            @NotNull String receiverVarId,
            @NotNull String methodName
    ) {
        var actualReceiverId = StringUtil.requireTrimmedNonBlank(receiverVarId, "construct_callable receiver");
        var receiverVar = bodyBuilder.func().getVariableById(actualReceiverId);
        if (receiverVar == null) {
            throw bodyBuilder.invalidInsn("construct_callable receiver variable ID '" + actualReceiverId + "' not found");
        }
        switch (receiverVar.type()) {
            case GdObjectType objectType -> {
                var livePtr = bodyBuilder.renderLiveGodotObjectPtr(
                        bodyBuilder.valueOfVar(receiverVar).generateCode(),
                        objectType
                );
                bodyBuilder.assignVar(
                        target,
                        bodyBuilder.valueOfExpr(
                                "godot_new_Callable_with_Object_StringName("
                                        + livePtr
                                        + ", "
                                        + CBodyBuilder.renderStaticStringNameLiteral(methodName)
                                        + ")",
                                resultVar.type()
                        )
                );
            }
            case GdVariantType _ -> throw bodyBuilder.invalidInsn(
                    "construct_callable receiver variable ID '" + actualReceiverId
                            + "' must not be Variant"
            );
            default -> {
                if (!isPackableBuiltinReceiver(receiverVar.type())) {
                    throw bodyBuilder.invalidInsn(
                            "construct_callable receiver variable ID '" + actualReceiverId
                                    + "' must be Object or non-Object builtin type"
                    );
                }
                var packedReceiver = InsnGenSupport.materializeVariantOperand(
                        bodyBuilder,
                        receiverVar,
                        "callable_receiver"
                );
                var receiverArg = InsnGenSupport.renderArgumentCode(
                        bodyBuilder,
                        packedReceiver.variantValue(),
                        "construct_callable"
                );
                bodyBuilder.assignVar(
                        target,
                        bodyBuilder.valueOfExpr(
                                // Callable.create is a static builtin method: its wrapper takes no
                                // self parameter.
                                "godot_Callable_create("
                                        + receiverArg
                                        + ", "
                                        + CBodyBuilder.renderStaticStringNameLiteral(methodName)
                                        + ")",
                                resultVar.type()
                        )
                );
                InsnGenSupport.destroyInitializedTemps(bodyBuilder, packedReceiver.tempVar());
            }
        }
    }

    private boolean isPackableBuiltinReceiver(@NotNull GdType type) {
        return !(type instanceof GdObjectType)
                && !(type instanceof GdVariantType)
                && !(type instanceof GdVoidType)
                && !(type instanceof GdNilType)
                && !(type instanceof GdCompilerType)
                && type.getGdExtensionType() != null;
    }

    private void emitConstructStandaloneCallable(
            @NotNull CBodyBuilder bodyBuilder,
            @NotNull CBodyBuilder.TargetRef target,
            @NotNull LirVariable resultVar,
            @NotNull StandaloneCallableKind kind,
            @NotNull String ownerName,
            @NotNull String callableName
    ) {
        StandaloneCallableSpecSupport.StandaloneCallableSpec spec;
        try {
            spec = StandaloneCallableSpecSupport.resolve(bodyBuilder.classRegistry(), kind, ownerName, callableName);
        } catch (IllegalStateException e) {
            throw bodyBuilder.invalidInsn(e.getMessage());
        }
        // The trailing identity argument is consumed only in thunk (editor) mode; the
        // symbol is defined at the top of entry.c by the module identity catalog.
        var identitySymbol = CHrxIdentityCatalog.standaloneIdentitySymbol(kind, spec.ownerName(), spec.callableName());
        bodyBuilder.assignVar(
                target,
                bodyBuilder.valueOfExpr(
                        "gdcc_new_standalone_callable("
                                + "u8\"" + escapeCString(kind.token()) + "\", "
                                + "u8\"" + escapeCString(spec.ownerName()) + "\", "
                                + "u8\"" + escapeCString(spec.callableName()) + "\", "
                                + spec.utilityHash() + "LL, "
                                + spec.argumentCount() + ", "
                                + spec.vararg() + ", "
                                + spec.returnsValue() + ", "
                                + "&" + identitySymbol
                                + ")",
                        resultVar.type()
                )
        );
    }

    private void emitConstructLambda(
            @NotNull CBodyBuilder bodyBuilder,
            @NotNull CBodyBuilder.TargetRef target,
            @NotNull LirVariable resultVar,
            @NotNull String lambdaName,
            @NotNull List<Operand<Lir>> captures
    ) {
        var lambda = resolveLambdaFunction(bodyBuilder, lambdaName);
        var expectedCaptures = List.copyOf(lambda.getCaptures().values());
        if (captures.size() != expectedCaptures.size()) {
            throw bodyBuilder.invalidInsn(
                    "construct_lambda '" + lambdaName + "' capture count "
                            + captures.size() + " does not match function definition "
                            + expectedCaptures.size()
            );
        }
        for (var i = 0; i < expectedCaptures.size(); i++) {
            var expected = expectedCaptures.get(i);
            if (!(captures.get(i) instanceof LirSlot(var captureId))) {
                throw bodyBuilder.invalidInsn(
                        "construct_lambda '" + lambdaName + "' capture #" + (i + 1)
                                + " must be a variable operand"
                );
            }
            if (!expected.getName().equals(captureId)) {
                throw bodyBuilder.invalidInsn(
                        "construct_lambda '" + lambdaName + "' capture #" + (i + 1)
                                + " expected '" + expected.getName() + "' but got '" + captureId + "'"
                );
            }
            var captureVar = bodyBuilder.func().getVariableById(captureId);
            if (captureVar == null) {
                throw bodyBuilder.invalidInsn(
                        "construct_lambda '" + lambdaName + "' capture variable '"
                                + captureId + "' is not declared in the enclosing function"
                );
            }
            if (!bodyBuilder.helper().context().classRegistry().checkAssignable(
                    captureVar.type(),
                    expected.getType()
            )) {
                throw bodyBuilder.invalidInsn(
                        "construct_lambda '" + lambdaName + "' capture '" + captureId
                                + "' type '" + captureVar.type().getTypeName()
                                + "' is not assignable to '" + expected.getType().getTypeName() + "'"
                );
            }
        }

        var helper = bodyBuilder.helper();
        var clazz = bodyBuilder.clazz();
        var userdataExpr = "NULL";
        if (!expectedCaptures.isEmpty()) {
            var captureType = helper.renderLambdaCaptureTypeName(clazz, lambda);
            var blockName = bodyBuilder.newTempVariable("lambda_captures", resultVar.type()).name() + "_block";
            bodyBuilder.appendRaw(captureType + " *" + blockName
                    + " = (" + captureType + " *)godot_mem_alloc(sizeof(" + captureType + "));\n");
            bodyBuilder.appendRaw("if (" + blockName + " == NULL) {\n");
            bodyBuilder.appendLine("    GDCC_PRINT_RUNTIME_ERROR(\"construct_lambda failed to allocate capture block\", __func__, __FILE__, __LINE__);");
            bodyBuilder.appendRaw("} else {\n");
            for (var capture : expectedCaptures) {
                var sourceVar = bodyBuilder.func().getVariableById(capture.getName());
                if (sourceVar == null) {
                    throw bodyBuilder.invalidInsn(
                            "construct_lambda '" + lambdaName + "' capture variable '"
                                    + capture.getName() + "' is not declared in the enclosing function"
                    );
                }
                var field = blockName + "->" + capture.getName();
                // Frame-aware source rendering: inside a coroutine body, captured parameters
                // read their typed frame fields instead of nonexistent `$param` C slots.
                var sourceExpr = bodyBuilder.valueOfVar(sourceVar).generateCode();
                if (capture.getType() instanceof GdObjectType objectType) {
                    bodyBuilder.applyPropertyInitializerFirstWrite(
                            field,
                            objectType,
                            sourceExpr,
                            objectType,
                            CBodyBuilder.PtrKind.FAT_PTR,
                            CBodyBuilder.OwnershipKind.BORROWED
                    );
                } else {
                    bodyBuilder.appendRaw(field + " = "
                            + helper.renderLambdaCaptureCopyFromSlot(
                            capture.getType(),
                            sourceExpr,
                            bodyBuilder.isEffectivelyRef(sourceVar)
                    )
                            + ";\n");
                }
            }
            bodyBuilder.appendRaw("}\n");
            userdataExpr = blockName;
        }

        var objectIdExpr = "0";
        if (!expectedCaptures.isEmpty() && "self".equals(expectedCaptures.getFirst().getName())) {
            var selfVar = bodyBuilder.func().getVariableById("self");
            if (selfVar == null || !(selfVar.type() instanceof GdObjectType)) {
                throw bodyBuilder.invalidInsn(
                        "construct_lambda '" + lambdaName
                                + "' captures self but the enclosing function has no object-typed self slot"
                );
            }
            // Frame-aware: in a coroutine body there is no `$self` C slot; self lives in
            // the frame field `_coro_state->_coro_param_self` (a fat struct with instance_id).
            objectIdExpr = bodyBuilder.valueOfVar(selfVar).generateCode() + ".instance_id";
        }

        bodyBuilder.assignVar(
                target,
                bodyBuilder.valueOfExpr(
                        "gdcc_new_lambda_callable("
                                + userdataExpr + ", "
                                + objectIdExpr + ", "
                                + helper.renderLambdaCallFuncName(clazz, lambda) + ", "
                                + helper.renderLambdaIsValidFuncName(clazz, lambda) + ", "
                                + helper.renderLambdaFreeFuncName(clazz, lambda) + ", "
                                + helper.renderLambdaGetArgumentCountFuncName(clazz, lambda) + ", "
                                // Consumed only in thunk (editor) mode; defined at the
                                // top of entry.c by the module identity catalog.
                                + "&" + helper.renderLambdaHrxIdentitySymbol(clazz, lambda)
                                + ")",
                        resultVar.type()
                )
        );
    }

    private @NotNull FunctionDef resolveLambdaFunction(
            @NotNull CBodyBuilder bodyBuilder,
            @NotNull String lambdaName
    ) {
        for (var function : bodyBuilder.clazz().getFunctions()) {
            if (function.getName().equals(lambdaName)) {
                if (!function.isLambda()) {
                    throw bodyBuilder.invalidInsn(
                            "construct_lambda target '" + lambdaName + "' exists but is not a lambda function"
                    );
                }
                return function;
            }
        }
        throw bodyBuilder.invalidInsn("construct_lambda target '" + lambdaName + "' is not defined on this class");
    }

    private @NotNull String escapeCString(@NotNull String value) {
        return StringUtil.escapeStringLiteral(value);
    }

    private @NotNull List<CBodyBuilder.ValueRef> resolveConstructorArguments(@NotNull CBodyBuilder bodyBuilder,
                                                                             @NotNull List<Operand<Lir>> operands) {
        var args = new ArrayList<CBodyBuilder.ValueRef>(operands.size());
        for (var i = 0; i < operands.size(); i++) {
            var operand = operands.get(i);
            if (!(operand instanceof LirSlot(var variableId))) {
                throw bodyBuilder.invalidInsn("construct_builtin argument #" + (i + 1) + " must be a variable operand");
            }
            var variable = bodyBuilder.func().getVariableById(variableId);
            if (variable == null) {
                throw bodyBuilder.invalidInsn("construct_builtin argument variable ID '" + variableId + "' not found");
            }
            args.add(bodyBuilder.valueOfVar(variable));
        }
        return args;
    }

    private void validateArrayTypeHint(@NotNull CBodyBuilder bodyBuilder,
                                       String className,
                                       @NotNull GdArrayType resultType) {
        var expectedElementType = resolveContainerTypeHint(
                bodyBuilder,
                className,
                "construct_array"
        );
        var actualElementType = resultType.getValueType();
        if (hasDifferentRenderedTypeName(bodyBuilder, expectedElementType, actualElementType)) {
            throw bodyBuilder.invalidInsn(
                    "construct_array type mismatch: operand element type '" +
                            renderTypeName(bodyBuilder, expectedElementType) +
                            "' does not match result variable element type '" +
                            renderTypeName(bodyBuilder, actualElementType) + "'"
            );
        }
    }

    private void validatePackedArrayTypeHint(@NotNull CBodyBuilder bodyBuilder,
                                             String className) {
        if (className == null) {
            return;
        }
        throw bodyBuilder.invalidInsn(
                "construct_array for Packed*Array must not provide class_name; " +
                        "packed array construction is inferred from result variable type"
        );
    }

    private void validateDictionaryTypeHint(@NotNull CBodyBuilder bodyBuilder,
                                            String keyClassName,
                                            String valueClassName,
                                            @NotNull GdDictionaryType resultType) {
        var expectedKeyType = resolveContainerTypeHint(
                bodyBuilder,
                keyClassName,
                "construct_dictionary key"
        );
        var expectedValueType = resolveContainerTypeHint(
                bodyBuilder,
                valueClassName,
                "construct_dictionary value"
        );
        if (hasDifferentRenderedTypeName(bodyBuilder, expectedKeyType, resultType.getKeyType())) {
            throw bodyBuilder.invalidInsn(
                    "construct_dictionary key type mismatch: operand key type '" +
                            renderTypeName(bodyBuilder, expectedKeyType) +
                            "' does not match result variable key type '" +
                            renderTypeName(bodyBuilder, resultType.getKeyType()) + "'"
            );
        }
        if (hasDifferentRenderedTypeName(bodyBuilder, expectedValueType, resultType.getValueType())) {
            throw bodyBuilder.invalidInsn(
                    "construct_dictionary value type mismatch: operand value type '" +
                            renderTypeName(bodyBuilder, expectedValueType) +
                            "' does not match result variable value type '" +
                            renderTypeName(bodyBuilder, resultType.getValueType()) + "'"
            );
        }
    }

    private @NotNull ObjectConstructTarget validateConstructObjectTarget(@NotNull CBodyBuilder bodyBuilder,
                                                                         @NotNull LirVariable resultVar,
                                                                         @NotNull String className) {
        var actualClassName = StringUtil.requireTrimmedNonBlank(className, "construct_object class_name");
        if (!(resultVar.type() instanceof GdObjectType resultType)) {
            throw bodyBuilder.invalidInsn(
                    "Result variable ID '" + resultVar.id() + "' must be Object type for construct_object"
            );
        }

        var constructedType = new GdObjectType(actualClassName);
        var classDef = bodyBuilder.classRegistry().getClassDef(constructedType);
        if (classDef == null) {
            throw bodyBuilder.invalidInsn("construct_object class '" + actualClassName + "' is not registered");
        }
        validateConstructibleClass(bodyBuilder, classDef, actualClassName);
        if (!bodyBuilder.classRegistry().checkAssignable(constructedType, resultType)) {
            throw bodyBuilder.invalidInsn(
                    "construct_object class '" + actualClassName + "' is not assignable to result variable type '" +
                            resultType.getTypeName() + "'"
            );
        }
        return new ObjectConstructTarget(
                constructedType,
                classDef,
                // `*_class_create_instance(...)` stays a raw shared create/bind helper. When generated C
                // explicitly constructs a GDCC RefCounted object, the caller must delay postinitialize
                // until after `gdcc_ref_counted_init_raw(...)` has established the initial reference count.
                !(classDef instanceof ExtensionGdClass)
                        && bodyBuilder.classRegistry().getRefCountedStatus(constructedType) == RefCountedStatus.YES
        );
    }

    /// Render the direct constructor expression for `construct_object`.
    /// Engine classes use GDCC's runtime `godot_new_<EngineClass>()` wrappers, while GDCC classes reuse generated
    /// `*_class_create_instance(...)`. Explicit GDCC `RefCounted` construction suppresses the shared
    /// postinitialize notification first, then replays it from `gdcc_ref_counted_init_raw(..., true)`
    /// after the raw reference count has been initialized.
    private @NotNull String renderObjectConstructCall(@NotNull ObjectConstructTarget target) {
        return switch (target.classDef()) {
            case ExtensionGdClass _ -> "godot_new_" + target.constructedType().getTypeName() + "()";
            default -> {
                var createCall = target.constructedType().getTypeName()
                        + "_class_create_instance(NULL, " + (!target.needsExternalRefCountedInit()) + ")";
                yield target.needsExternalRefCountedInit()
                        ? "gdcc_ref_counted_init_raw(" + createCall + ", true)"
                        : createCall;
            }
        };
    }

    private void validateConstructibleClass(@NotNull CBodyBuilder bodyBuilder,
                                            @NotNull ClassDef classDef,
                                            @NotNull String className) {
        if (classDef.isAbstract()) {
            throw bodyBuilder.invalidInsn("construct_object class '" + className + "' is abstract");
        }
        if (classDef instanceof ExtensionGdClass engineClass && !engineClass.isInstantiable()) {
            throw bodyBuilder.invalidInsn("construct_object class '" + className + "' is not instantiable");
        }
    }

    private @NotNull GdType resolveContainerTypeHint(@NotNull CBodyBuilder bodyBuilder,
                                                     String textType,
                                                     @NotNull String hintLabel) {
        if (textType == null) {
            return GdVariantType.VARIANT;
        }
        if (textType.isBlank()) {
            throw bodyBuilder.invalidInsn(hintLabel + " must not be blank");
        }
        // Low IR container hints still accept registry compatibility parsing so external/manual IR can keep
        // expressing forward object names such as `Array[FutureItem]` while reusing the shared strict core
        // that now lives behind `ClassRegistry.findType(...)`.
        var parsedType = bodyBuilder.classRegistry().findType(textType);
        if (parsedType == null) {
            throw bodyBuilder.invalidInsn(hintLabel + " '" + textType + "' is not a valid type");
        }
        return parsedType;
    }

    private boolean hasDifferentRenderedTypeName(@NotNull CBodyBuilder bodyBuilder,
                                                 @NotNull GdType expectedType,
                                                 @NotNull GdType actualType) {
        return !renderTypeName(bodyBuilder, expectedType).equals(renderTypeName(bodyBuilder, actualType));
    }

    private @NotNull String renderTypeName(@NotNull CBodyBuilder bodyBuilder, @NotNull GdType type) {
        return bodyBuilder.helper().renderGdTypeName(type);
    }
}
