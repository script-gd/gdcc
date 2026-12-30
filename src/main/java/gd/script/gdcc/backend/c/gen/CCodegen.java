package gd.script.gdcc.backend.c.gen;

import gd.script.gdcc.backend.Codegen;
import gd.script.gdcc.backend.CodegenContext;
import gd.script.gdcc.backend.GeneratedFile;
import gd.script.gdcc.backend.TemplateLoader;
import gd.script.gdcc.backend.c.gen.binding.GenerateRenderFacade;
import gd.script.gdcc.backend.c.gen.binding.GodotBindingSupport;
import gd.script.gdcc.backend.c.gen.binding.usage.GodotBindingUsageBuffer;
import gd.script.gdcc.backend.c.gen.binding.usage.GodotBindingUsageSession;
import gd.script.gdcc.backend.c.gen.fatptr.CObjectFatPtrCollector;
import gd.script.gdcc.backend.c.gen.insn.*;
import gd.script.gdcc.enums.GdInstruction;
import gd.script.gdcc.enums.LifecycleProvenance;
import gd.script.gdcc.insn.CallIntrinsicInsn;
import gd.script.gdcc.insn.ConstructArrayInsn;
import gd.script.gdcc.insn.ConstructBuiltinInsn;
import gd.script.gdcc.insn.ConstructDictionaryInsn;
import gd.script.gdcc.insn.DestructInsn;
import gd.script.gdcc.insn.GotoInsn;
import gd.script.gdcc.insn.LirEdge;
import gd.script.gdcc.insn.LirInstruction;
import gd.script.gdcc.insn.LirTerminator;
import gd.script.gdcc.insn.LiteralBoolInsn;
import gd.script.gdcc.insn.LiteralFloatInsn;
import gd.script.gdcc.insn.LiteralIntInsn;
import gd.script.gdcc.insn.LiteralNilInsn;
import gd.script.gdcc.insn.LiteralNullInsn;
import gd.script.gdcc.insn.LiteralStringInsn;
import gd.script.gdcc.insn.LiteralStringNameInsn;
import gd.script.gdcc.insn.LoadPropertyInsn;
import gd.script.gdcc.insn.Phase.Lir;
import gd.script.gdcc.insn.PropertyAccessMode;
import gd.script.gdcc.insn.ReturnInsn;
import gd.script.gdcc.insn.StorePropertyInsn;
import gd.script.gdcc.lir.*;
import gd.script.gdcc.lir.validation.ControlFlowIntegrityValidator;
import gd.script.gdcc.lir.validation.LirPublicAbiValidator;
import gd.script.gdcc.lir.validation.LifecycleInstructionRestrictionValidator;
import gd.script.gdcc.scope.ParameterDef;
import gd.script.gdcc.scope.RefCountedStatus;
import gd.script.gdcc.type.*;
import gd.script.gdcc.util.CCodeFormatter;
import gd.script.gdcc.util.GodotPathUtil;
import gd.script.gdcc.util.StringUtil;
import freemarker.template.Configuration;
import freemarker.template.DefaultObjectWrapperBuilder;
import freemarker.template.TemplateException;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

public class CCodegen implements Codegen {
    private static final Logger LOGGER = LoggerFactory.getLogger(CCodegen.class);
    private static final EnumMap<GdInstruction, CInsnGen<? extends LirInstruction<Lir>>> INSN_GENS = new EnumMap<>(GdInstruction.class);

    static {
        registerInsnGen(new NopInsnGen());
        registerInsnGen(new LineNumberInsnGen());
        registerInsnGen(new AssertObjectLiveInsnGen());
        registerInsnGen(new AssertInsnGen());
        registerInsnGen(new ObjectIsNullInsnGen());
        registerInsnGen(new VariantIsNilInsnGen());
        registerInsnGen(new GetVariantTypeInsnGen());
        registerInsnGen(new IsInstanceOfInsnGen());
        registerInsnGen(new BuiltinCastInsnGen());
        registerInsnGen(new ObjectCastInsnGen());
        registerInsnGen(new ControlFlowInsnGen());
        registerInsnGen(new NewDataInsnGen());
        registerInsnGen(new AssignInsnGen());
        registerInsnGen(new LoadPropertyInsnGen());
        registerInsnGen(new StorePropertyInsnGen());
        registerInsnGen(new OwnReleaseObjectInsnGen());
        registerInsnGen(new DestructInsnGen());
        registerInsnGen(new AwaitInsnGen());
        registerInsnGen(new PackUnpackVariantInsnGen());
        registerInsnGen(new CallGlobalInsnGen());
        registerInsnGen(new CallMethodInsnGen());
        registerInsnGen(new CallSuperMethodInsnGen());
        registerInsnGen(new CallStaticMethodInsnGen());
        registerInsnGen(new CallIntrinsicInsnGen());
        registerInsnGen(new ConstructInsnGen());
        registerInsnGen(new ContainerLiteralInsnGen());
        registerInsnGen(new OperatorInsnGen());
        registerInsnGen(new LoadStaticInsnGen());
        registerInsnGen(new StoreStaticInsnGen());
        registerInsnGen(new IndexLoadInsnGen());
        registerInsnGen(new IndexStoreInsnGen());
    }

    public CodegenContext ctx;
    public LirModule module;
    private CGenHelper helper;
    /// Canonical class name → raw metadata JSON, populated by `CClassMetadataSupport` synthesis
    /// during prepare(); drives the intrinsic-body replacement in `generateFuncBody`. Empty for
    /// fixtures that never ran prepare-time synthesis.
    private @NotNull Map<String, String> metadataJsonByClass = Map.of();
    /// Validator for block layout and successor integrity.
    private final ControlFlowIntegrityValidator controlFlowValidator = new ControlFlowIntegrityValidator();
    /// Validator for compiler-only type leaks on ABI-like LIR surfaces.
    private final LirPublicAbiValidator publicAbiValidator = new LirPublicAbiValidator();
    /// Validator for lifecycle instruction usage restrictions.
    private final LifecycleInstructionRestrictionValidator lifecycleValidator = new LifecycleInstructionRestrictionValidator();

    private static void registerInsnGen(@NotNull CInsnGen<? extends LirInstruction<Lir>> insnGen) {
        for (var opcode : insnGen.getInsnOpcodes()) {
            INSN_GENS.put(opcode, insnGen);
        }
    }

    private static boolean containsInstruction(@NotNull LirBasicBlock block, @NotNull LirInstruction<Lir> instruction) {
        for (var existingInsn : block.getInstructions()) {
            if (existingInsn == instruction || LirInstructionOps.checkEquals(existingInsn, instruction)) {
                return true;
            }
        }
        return false;
    }

    private void appendInsnIfAbsent(@NotNull LirFunctionDef func,
                                    @NotNull LirBasicBlock block,
                                    @NotNull LirInstruction<Lir> instruction) {
        if (containsInstruction(block, instruction)) {
            LOGGER.warn("Function {} block {} already contains instruction {}, skip append.",
                    func.getName(),
                    block.id(),
                    instruction);
            return;
        }
        if (instruction instanceof LirTerminator<Lir> terminator) {
            block.setTerminator(terminator);
            return;
        }
        block.appendNonTerminatorInstruction(instruction);
    }

    private @NotNull GotoInsn<Lir> resolvePrepareEntryGoto(@NotNull LirFunctionDef func, @NotNull LirBasicBlock prepareBB) {
        var terminator = prepareBB.getTerminator();
        if (terminator instanceof GotoInsn<Lir> gotoInsn
                && !"__prepare__".equals(LirEdge.labelOf(gotoInsn.target()))) {
            return gotoInsn;
        }
        LOGGER.warn("Function {} already enters __prepare__ without a non-self goto target, keep __prepare__ as goto target.",
                func.getName());
        return GotoInsn.lir("__prepare__");
    }

    private void generateDefaultGetterSetterInitialization() {
        if (ctx == null || module == null) {
            throw new IllegalStateException("CCodegen not prepared. Call prepare() before generateDefaultGetterSetter().");
        }
        helper.beginPropertySynthesis();
        for (var classDef : module.getClassDefs()) {
            for (var propertyDef : classDef.getProperties()) {
                // Static properties stay entirely out of instance member synthesis: no
                // getter/setter, and no `_field_init_` default helper either. Static default
                // values are materialized inline by the module-lifecycle defaults section,
                // so on static properties `initFunc != null` keeps meaning "source has an
                // explicit initializer". Instance properties instead may carry a synthesized
                // default helper, distinguishable via `isInitializerSynthesizedByBackend`.
                if (propertyDef.isStatic()) {
                    continue;
                }
                // A frozen-eligible onready property must keep its unmarked source init
                // reference; a cleared or marker-poisoned initFunc fails here instead of
                // falling into the `_field_init_` backfill below.
                if (helper.checkOnreadyInitializer(classDef, propertyDef)) {
                    requireOnreadySourceInitFunction(classDef, propertyDef);
                }
                preparePropertyAccessor(classDef, propertyDef, CPropertyAccessor.Kind.GETTER);
                preparePropertyAccessor(classDef, propertyDef, CPropertyAccessor.Kind.SETTER);
                if (propertyDef.getInitFunc() == null) {
                    var initName = "_field_init_" + propertyDef.getName();
                    var func = createPropertyDefaultInitializer(classDef, propertyDef, initName);
                    helper.addPropertyHelper(classDef, func);
                    // Marker goes last so a mid-build failure cannot publish a synthetic init
                    // name without it; later sessions use it to tell this backfill from source.
                    propertyDef.setBackendSynthesizedInitFunc(initName);
                }
            }
            // Source-initializer onready properties keep their real initFunc for the
            // ready-time apply; construction first-writes the type default through this
            // reserved helper instead.
            for (var onreadyProperty : helper.onreadyPlan().classPlan(classDef.getName()).onreadyInitializers()) {
                var defaultName = helper.renderOnreadyFieldDefaultFunctionName(onreadyProperty);
                requireOnreadyDefaultNameUnaliased(classDef, defaultName);
                if (helper.functionsNamed(classDef, defaultName).isEmpty()) {
                    helper.addPropertyHelper(classDef, createPropertyDefaultInitializer(classDef, onreadyProperty, defaultName));
                } else {
                    requireOnreadyFieldDefaultFunction(classDef, onreadyProperty);
                }
            }
        }
    }

    /// Defaults bypass accessors. Registration adapters deliberately do the opposite: the
    /// ordinary property instruction dispatches to the real method and a failed conversion
    /// exits this adapter rather than the engine caller.
    private void preparePropertyAccessor(@NotNull LirClassDef owner, @NotNull LirPropertyDef property,
                                         @NotNull CPropertyAccessor.Kind kind) {
        var getter = kind == CPropertyAccessor.Kind.GETTER;
        var name = getter ? property.getGetterFunc() : property.getSetterFunc();
        var mode = PropertyAccessMode.RAW;
        if (name == null) {
            name = (getter ? "_field_getter_" : "_field_setter_") + property.getName();
            if (getter) {
                property.setGetterFunc(name);
            } else {
                property.setSetterFunc(name);
            }
        } else {
            var accessor = getter ? helper.propertyGetter(owner, property) : helper.propertySetter(owner, property);
            if (!accessor.needsAdapter()) {
                return;
            }
            mode = PropertyAccessMode.DEFAULT;
            name = accessor.registrationName();
        }

        var function = new LirFunctionDef(name, "entry");
        function.setReturnType(getter ? property.getType() : GdVoidType.VOID);
        function.addParameter(new LirParameterDef("self", new GdObjectType(owner.getName()), null, function));
        var entry = new LirBasicBlock("entry");
        if (getter) {
            var result = function.createAndAddTmpVariable(property.getType());
            entry.appendInstruction(LoadPropertyInsn.lir(result.id(), property.getName(), "self", mode));
            entry.appendInstruction(ReturnInsn.lir(result.id()));
        } else {
            function.addParameter(new LirParameterDef("value", property.getType(), null, function));
            entry.appendInstruction(StorePropertyInsn.lir(property.getName(), "self", "value", mode));
            entry.appendInstruction(ReturnInsn.lir(null));
        }
        function.addBasicBlock(entry);
        // A second generation session sees the prior adapter, including its prepare/finally blocks.
        var matches = helper.functionsNamed(owner, name);
        if (matches.isEmpty()) {
            helper.addPropertyHelper(owner, function);
        } else if (mode != PropertyAccessMode.DEFAULT || matches.size() != 1
                || !(matches.getFirst() instanceof LirFunctionDef existing)
                || !entry.equals(existing.getBasicBlock("entry"))
                || !CVtablePlanner.checkGdccOverrideSignature(function, existing)) {
            throw new IllegalStateException("Conflicting property helper " + owner.getName() + "." + name);
        }
    }

    /// Builds the hidden single-owner-self default-value helper shared by the `_field_init_`
    /// backfill and the `_onready_field_default_` slot.
    private @NotNull LirFunctionDef createPropertyDefaultInitializer(
            @NotNull LirClassDef classDef,
            @NotNull LirPropertyDef propertyDef,
            @NotNull String name
    ) {
        var func = new LirFunctionDef(name);
        func.setHidden(true);
        func.setReturnType(propertyDef.getType());
        func.addParameter(new LirParameterDef("self", new GdObjectType(classDef.getName()), null, func));
        var tmpVar = func.createAndAddTmpVariable(propertyDef.getType());
        var bb = new LirBasicBlock("entry");
        func.addBasicBlock(bb);
        switch (propertyDef.getType()) {
            case GdCompilerType _ -> throw new IllegalStateException(
                    "compiler-only type leaked into property initializer: " + propertyDef.getType().getTypeName()
            );
            case GdObjectType _ -> bb.appendNonTerminatorInstruction(LiteralNullInsn.lir(tmpVar.id()));
            case GdVariantType _, GdNilType _ ->
                    bb.appendNonTerminatorInstruction(LiteralNilInsn.lir(tmpVar.id()));
            case GdBoolType _ -> bb.appendNonTerminatorInstruction(LiteralBoolInsn.lir(tmpVar.id(), false));
            case GdIntType _ -> bb.appendNonTerminatorInstruction(LiteralIntInsn.lir(tmpVar.id(), 0));
            case GdFloatType _ -> bb.appendNonTerminatorInstruction(LiteralFloatInsn.lir(tmpVar.id(), 0.0));
            case GdStringType _ ->
                    bb.appendNonTerminatorInstruction(LiteralStringInsn.lir(tmpVar.id(), ""));
            case GdStringNameType _ ->
                    bb.appendNonTerminatorInstruction(LiteralStringNameInsn.lir(tmpVar.id(), ""));
            case GdArrayType gdArrayType ->
                    bb.appendNonTerminatorInstruction(ConstructArrayInsn.lir(tmpVar.id(), gdArrayType.getValueType().getTypeName()));
            case GdPackedArrayType _ ->
                    bb.appendNonTerminatorInstruction(ConstructArrayInsn.lir(tmpVar.id(), null));
            case GdDictionaryType gdDictionaryType ->
                    bb.appendNonTerminatorInstruction(ConstructDictionaryInsn.lir(tmpVar.id(), gdDictionaryType.getKeyType().getTypeName(), gdDictionaryType.getValueType().getTypeName()));
            default -> bb.appendNonTerminatorInstruction(ConstructBuiltinInsn.lir(tmpVar.id(), List.of()));
        }
        bb.setTerminator(ReturnInsn.lir(tmpVar.id()));
        func.setEntryBlockId("entry");
        return func;
    }

    /// The reserved default name is dedicated to construction defaults: no property's
    /// initFunc may reference it, or the source value would be produced at construction.
    private void requireOnreadyDefaultNameUnaliased(
            @NotNull LirClassDef classDef,
            @NotNull String defaultName
    ) {
        for (var property : classDef.getProperties()) {
            if (defaultName.equals(property.getInitFunc())) {
                throw new IllegalStateException(
                        "Property '" + classDef.getName() + "." + property.getName()
                                + "' must not reference reserved onready default helper '"
                                + defaultName + "' as its init function"
                );
            }
        }
    }

    /// Resolves the `_onready_field_default_<prop>` occupant and validates it against the
    /// shared init-helper contract.
    private @NotNull LirFunctionDef requireOnreadyFieldDefaultFunction(
            @NotNull LirClassDef classDef,
            @NotNull LirPropertyDef propertyDef
    ) {
        var defaultName = helper.renderOnreadyFieldDefaultFunctionName(propertyDef);
        requireOnreadyDefaultNameUnaliased(classDef, defaultName);
        var matches = helper.functionsNamed(classDef, defaultName);
        var count = matches.size();
        if (count == 0) {
            throw new IllegalStateException(
                    "Onready default function '" + classDef.getName() + "." + defaultName
                            + "' for property '" + propertyDef.getName() + "' does not exist"
            );
        }
        if (count != 1) {
            throw new IllegalStateException(
                    "Expected exactly one onready default function '" + classDef.getName() + "." + defaultName
                            + "' for property '" + propertyDef.getName() + "', but found " + count
            );
        }
        var function = (LirFunctionDef) matches.getFirst();
        validatePropertyInitFunctionReadyForCodegen(classDef, propertyDef, function);
        return function;
    }

    /// Copies `_capture->name` into the matching lambda local before `__prepare__`.
    /// Capture slots are excluded from default construction, so this is their first write.
    /// Coroutine lambdas skip this entirely: their body has no `_capture` parameter — the start
    /// thunk copies captures into typed frame fields at the call boundary instead,
    /// and the body reads/writes the frame fields directly via `CBodyBuilder`.
    private void emitLambdaCapturePrologue(
            @NotNull CBodyBuilder bodyBuilder,
            @NotNull LirClassDef clazz,
            @NotNull LirFunctionDef func
    ) {
        if (func.isCoroutine()) {
            return;
        }
        if (!func.isLambda() || func.getCaptureCount() == 0) {
            return;
        }
        for (var capture : func.getCaptures().values()) {
            var local = func.getVariableById(capture.getName());
            if (local == null) {
                throw new IllegalStateException(
                        "Lambda '" + clazz.getName() + "." + func.getName()
                                + "' is missing the local slot for capture '" + capture.getName() + "'"
                );
            }
            var sourceExpr = "_capture->" + capture.getName();
            if (capture.getType() instanceof GdObjectType objectType) {
                bodyBuilder.applyPropertyInitializerFirstWrite(
                        "$" + local.id(),
                        objectType,
                        sourceExpr,
                        objectType,
                        CBodyBuilder.PtrKind.FAT_PTR,
                        CBodyBuilder.OwnershipKind.BORROWED
                );
            } else {
                bodyBuilder.appendRaw("$" + local.id() + " = "
                        + helper.renderLambdaCaptureCopyExpr(capture.getType(), sourceExpr)
                        + ";\n");
            }
        }
    }

    private void generateFunctionPrepareBlock() {
        for (var classDef : module.getClassDefs()) {
            for (var func : classDef.getFunctions()) {
                var prepareBB = func.getBasicBlock("__prepare__");
                if (prepareBB == null) {
                    prepareBB = new LirBasicBlock("__prepare__");
                    func.addBasicBlock(prepareBB);
                }
                // initialize variables
                var parameterNames = func.getParameters().stream()
                        .map(ParameterDef::getName)
                        .collect(HashSet<String>::new, HashSet::add, HashSet::addAll);
                for (var variable : func.getVariables().values()) {
                    if (parameterNames.contains(variable.id())) {
                        continue;
                    }
                    if (func.getCapture(variable.id()) != null) {
                        continue;
                    }
                    if (variable.ref()) {
                        continue;
                    }
                    // Discarded void-return calls no longer publish result slots, but backend still
                    // skips any stray void variables so invalid IR fails at the real opcode/value
                    // contract boundary instead of drifting into a fake constructor path.
                    if (variable.type() instanceof GdVoidType) {
                        continue;
                    }
                    var initInsn = switch (variable.type()) {
                        case GdCompilerType compilerType -> CallIntrinsicInsn.lir(
                                variable.id(),
                                helper.renderCompilerOnlyInitFunctionName(compilerType),
                                List.of()
                        );
                        case GdObjectType _ -> LiteralNullInsn.lir(variable.id());
                        case GdVariantType _, GdNilType _ -> LiteralNilInsn.lir(variable.id());
                        case GdBoolType _ -> LiteralBoolInsn.lir(variable.id(), false);
                        case GdIntType _ -> LiteralIntInsn.lir(variable.id(), 0);
                        case GdFloatType _ -> LiteralFloatInsn.lir(variable.id(), 0.0);
                        case GdStringType _ -> LiteralStringInsn.lir(variable.id(), "");
                        case GdStringNameType _ -> LiteralStringNameInsn.lir(variable.id(), "");
                        case GdArrayType gdArrayType ->
                                ConstructArrayInsn.lir(variable.id(), gdArrayType.getValueType().getTypeName());
                        case GdPackedArrayType _ -> ConstructArrayInsn.lir(variable.id(), null);
                        case GdDictionaryType gdDictionaryType ->
                                ConstructDictionaryInsn.lir(variable.id(), gdDictionaryType.getKeyType().getTypeName(), gdDictionaryType.getValueType().getTypeName());
                        default -> ConstructBuiltinInsn.lir(variable.id(), List.of());
                    };
                    appendInsnIfAbsent(func, prepareBB, initInsn);
                }
                var funcEntry = func.getEntryBlockId();
                var gotoInsn = "__prepare__".equals(funcEntry)
                        ? resolvePrepareEntryGoto(func, prepareBB)
                        : GotoInsn.lir(funcEntry);
                appendInsnIfAbsent(func, prepareBB, gotoInsn);
                func.setEntryBlockId("__prepare__");
            }
        }
    }

    /// `initFunc == null` means backend still owns default-value helper synthesis. Once a property
    /// points at a named init function, backend only accepts an already materialized executable body.
    private void validatePropertyInitFunctionsReadyForCodegen() {
        for (var classDef : module.getClassDefs()) {
            for (var propertyDef : classDef.getProperties()) {
                // Static properties without a source initializer carry `initFunc == null` because
                // no default helper is synthesized for them; their defaults are materialized
                // inline by the module lifecycle defaults section, so there is nothing to validate.
                if (propertyDef.isStatic() && propertyDef.getInitFunc() == null) {
                    continue;
                }
                validatePropertyInitFunctionReadyForCodegen(classDef, propertyDef);
            }
        }
    }

    private void validatePropertyInitFunctionReadyForCodegen(
            @NotNull LirClassDef classDef,
            @NotNull LirPropertyDef propertyDef
    ) {
        if (helper.checkOnreadyInitializer(classDef, propertyDef)) {
            requireOnreadySourceInitFunction(classDef, propertyDef);
            return;
        }
        var function = resolvePropertyInitFunction(classDef, propertyDef);
        validatePropertyInitFunctionReadyForCodegen(classDef, propertyDef, function);
    }

    /// Resolves the real source init helper for a frozen-eligible onready property: frozen
    /// membership is required, `initFunc` must be non-null and backend-unmarked (a cleared
    /// or marker-poisoned source reference is not silently backfilled or reclassified),
    /// then the resolved helper passes shared signature + readiness validation.
    private @NotNull LirFunctionDef requireOnreadySourceInitFunction(
            @NotNull LirClassDef classDef,
            @NotNull LirPropertyDef propertyDef
    ) {
        if (ctx == null || module == null) {
            throw new IllegalStateException("CCodegen not prepared. Call prepare() before resolving onready init functions.");
        }
        if (!helper.checkOnreadyInitializer(classDef, propertyDef)) {
            throw new IllegalStateException(
                    "Property '" + classDef.getName() + "." + propertyDef.getName()
                            + "' is not a source-initializer onready property in the frozen plan;"
                            + " the onready source-init route is frozen-eligible only"
            );
        }
        if (propertyDef.getInitFunc() == null || propertyDef.isInitializerSynthesizedByBackend()) {
            throw new IllegalStateException(
                    "Property '" + classDef.getName() + "." + propertyDef.getName()
                            + "' is a frozen onready initializer but lost its source provenance"
                            + " (initFunc is null or backend-synthesized);"
                            + " source initializers must keep an unmarked source init function"
            );
        }
        var function = resolvePropertyInitFunction(classDef, propertyDef);
        validatePropertyInitFunctionReadyForCodegen(classDef, propertyDef, function);
        return function;
    }

    /// Signature + executable-body readiness for a resolved init helper, shared by the
    /// `initFunc`-named route and the reserved `_onready_field_default_` occupant.
    private void validatePropertyInitFunctionReadyForCodegen(
            @NotNull LirClassDef classDef,
            @NotNull LirPropertyDef propertyDef,
            @NotNull LirFunctionDef function
    ) {
        validatePropertyInitFunctionSignature(classDef, propertyDef, function);
        if (function.getBasicBlockCount() == 0 || function.getEntryBlockId().isEmpty()) {
            throw new IllegalStateException(
                    "Property '"
                            + classDef.getName()
                            + "."
                            + propertyDef.getName()
                            + "' references shell-only init function '"
                            + function.getName()
                            + "'; property init must be fully lowered before backend codegen"
            );
        }
        if (!function.hasBasicBlock(function.getEntryBlockId())) {
            throw new IllegalStateException(
                    "Property '"
                            + classDef.getName()
                            + "."
                            + propertyDef.getName()
                            + "' references init function '"
                            + function.getName()
                            + "' with invalid entry block ID: "
                            + function.getEntryBlockId()
            );
        }
    }

    private @NotNull LirFunctionDef resolvePropertyInitFunction(
            @NotNull LirClassDef classDef,
            @NotNull LirPropertyDef propertyDef
    ) {
        var initFuncName = propertyDef.getInitFunc();
        if (initFuncName == null) {
            throw new IllegalStateException(
                    "Property '" + classDef.getName() + "." + propertyDef.getName() + "' does not define initFunc"
            );
        }
        var matches = helper.functionsNamed(classDef, initFuncName);
        if (matches.isEmpty()) {
            throw new IllegalStateException(
                    "Property init function '"
                            + classDef.getName()
                            + "."
                            + initFuncName
                            + "' referenced by property '"
                            + propertyDef.getName()
                            + "' does not exist"
            );
        }
        if (matches.size() != 1) {
            throw new IllegalStateException(
                    "Expected exactly one property init function '"
                            + classDef.getName()
                            + "."
                            + initFuncName
                            + "' for property '"
                            + propertyDef.getName()
                            + "', but found "
                            + matches.size()
            );
        }
        return (LirFunctionDef) matches.getFirst();
    }

    /// Property-init helpers are always internal single-return helpers with the owning-class `self`
    /// parameter. Backend keeps this contract explicit so template rendering never has to guess
    /// whether a named `initFunc` still needs repair.
    private void validatePropertyInitFunctionSignature(
            @NotNull LirClassDef classDef,
            @NotNull LirPropertyDef propertyDef,
            @NotNull LirFunctionDef function
    ) {
        if (!function.isHidden()) {
            throw new IllegalStateException(
                    "Property '"
                            + classDef.getName()
                            + "."
                            + propertyDef.getName()
                            + "' references non-hidden init function '"
                            + function.getName()
                            + "'; property init helpers must stay internal to backend/template wiring"
            );
        }
        if (!function.getReturnType().equals(propertyDef.getType())) {
            throw new IllegalStateException(
                    "Property '"
                            + classDef.getName()
                            + "."
                            + propertyDef.getName()
                            + "' references init function '"
                            + function.getName()
                            + "' with mismatched return type "
                            + function.getReturnType().getTypeName()
                            + "; expected "
                            + propertyDef.getType().getTypeName()
            );
        }
        // Every init route calls the helper with the plain C signature only: special
        // function kinds and captures would change that signature without a matching
        // apply-helper calling convention.
        if (function.isCoroutine() || function.isLambda() || function.isAbstract()
                || function.isVararg() || !function.getCaptures().isEmpty()) {
            throw new IllegalStateException(
                    "Property '"
                            + classDef.getName()
                            + "."
                            + propertyDef.getName()
                            + "' references init function '"
                            + function.getName()
                            + "' with special function flags or captures;"
                            + " init helpers must be plain synchronous functions"
            );
        }
        // Static property init helpers follow the static shell contract: hidden (checked above),
        // explicitly static, zero parameters — they run without any instance and are invoked
        // from the module lifecycle path to write shared storage.
        if (propertyDef.isStatic()) {
            if (!function.isStatic()) {
                throw new IllegalStateException(
                        "Property '"
                                + classDef.getName()
                                + "."
                                + propertyDef.getName()
                                + "' references non-static init function '"
                                + function.getName()
                                + "'; static property init helpers must be static"
                );
            }
            if (function.getParameterCount() != 0) {
                throw new IllegalStateException(
                        "Property '"
                                + classDef.getName()
                                + "."
                                + propertyDef.getName()
                                + "' references static init function '"
                                + function.getName()
                                + "' with "
                                + function.getParameterCount()
                                + " parameters; expected zero parameters"
                );
            }
            return;
        }
        // Instance helpers share one signature contract with the reserved
        // `_onready_field_default_` slot: an explicitly static function never qualifies,
        // even when it happens to declare a self-typed first parameter.
        if (function.isStatic()) {
            throw new IllegalStateException(
                    "Property '"
                            + classDef.getName()
                            + "."
                            + propertyDef.getName()
                            + "' references static init function '"
                            + function.getName()
                            + "'; instance property init helpers must be non-static"
            );
        }
        if (function.getParameterCount() != 1) {
            throw new IllegalStateException(
                    "Property '"
                            + classDef.getName()
                            + "."
                            + propertyDef.getName()
                            + "' references init function '"
                            + function.getName()
                            + "' with "
                            + function.getParameterCount()
                            + " parameters; expected exactly one owning-class self parameter"
            );
        }

        var selfParameter = function.getParameter(0);
        if (selfParameter == null
                || !selfParameter.getName().equals("self")
                || !selfParameter.getType().equals(new GdObjectType(classDef.getName()))) {
            throw new IllegalStateException(
                    "Property '"
                            + classDef.getName()
                            + "."
                            + propertyDef.getName()
                            + "' references init function '"
                            + function.getName()
                            + "' with invalid self parameter; expected `self: "
                            + classDef.getName()
                            + "`"
            );
        }
    }

    private void ensureFunctionFinallyBlock() {
        for (var classDef : module.getClassDefs()) {
            for (var func : classDef.getFunctions()) {
                var finallyBB = func.getBasicBlock("__finally__");
                if (finallyBB == null) {
                    finallyBB = new LirBasicBlock("__finally__");
                    func.addBasicBlock(finallyBB);
                }

                var parameterNames = func.getParameters().stream()
                        .map(ParameterDef::getName)
                        .collect(HashSet<String>::new, HashSet::add, HashSet::addAll);
                for (var variable : func.getVariables().values()) {
                    if (!shouldInsertAutoGeneratedFinallyDestruct(func, variable, parameterNames)) {
                        continue;
                    }
                    appendInsnIfAbsent(func, finallyBB,
                            DestructInsn.lir(variable.id(), LifecycleProvenance.AUTO_GENERATED));
                }
                if (func.getReturnType() instanceof GdVoidType) {
                    appendInsnIfAbsent(func, finallyBB, ReturnInsn.lir(null));
                } else {
                    appendInsnIfAbsent(func, finallyBB, ReturnInsn.lir("_return_val"));
                }
            }
        }
    }

    /// `__finally__` auto-cleanup is slot-based: it only targets managed local slots still owned by the
    /// current function. `_return_val` stays outside this set because it is the hidden return-publish
    /// boundary declared by `CBodyBuilder`, not a normal LIR variable slot. Coroutine lambda captures
    /// are excluded for coroutine bodies: their owning storage is the typed frame field, destroyed
    /// exactly once by `free_instance` (same discipline as coroutine parameter fields, spec §3.10);
    /// synchronous lambda capture locals stay ordinary owning slots and keep their auto-destruct.
    private boolean shouldInsertAutoGeneratedFinallyDestruct(@NotNull LirFunctionDef func,
                                                             @NotNull LirVariable variable,
                                                             @NotNull Set<String> parameterNames) {
        if ("_return_val".equals(variable.id())) {
            return false;
        }
        if (parameterNames.contains(variable.id()) || variable.ref()) {
            return false;
        }
        if (func.isCoroutine() && func.getCapture(variable.id()) != null) {
            return false;
        }
        if (!variable.type().isDestroyable()) {
            return false;
        }
        if (variable.type() instanceof GdObjectType objectType) {
            var refCountedStatus = ctx.classRegistry().getRefCountedStatus(objectType);
            // Godot does not auto-free non-RefCounted objects at local scope exit.
            // They stay under explicit user-managed lifetime (`free`, `queue_free`, etc.).
            return refCountedStatus != RefCountedStatus.NO;
        }
        return true;
    }

    /// Builds the coroutine frame context for a `__coro_body` render, or null for ordinary
    /// synchronous functions. The state struct name is shared with the state-class templates.
    private @Nullable CCoroutineFrameContext newCoroutineFrameContext(@NotNull LirClassDef clazz,
                                                                      @NotNull LirFunctionDef func) {
        if (!func.isCoroutine()) {
            return null;
        }
        return new CCoroutineFrameContext(helper.renderCoroStateClassName(clazz, func));
    }

    public @NotNull String generateFuncBody(@NotNull LirClassDef clazz,
                                            @NotNull LirFunctionDef func) {
        return generateFuncBody(clazz, func, GodotBindingUsageBuffer.noOp());
    }

    @NotNull String generateFuncBody(@NotNull LirClassDef clazz,
                                     @NotNull LirFunctionDef func,
                                     @NotNull GodotBindingUsageBuffer usageBuffer) {
        if (ctx == null || module == null) {
            throw new IllegalStateException("CCodegen not prepared. Call prepare() before generateBlock().");
        }
        if (CClassMetadataSupport.isMetadataAccessor(metadataJsonByClass, clazz, func)) {
            // Registration uses an ordinary static method, but its lazy, function-local
            // metadata cache cannot be expressed in LIR.
            return CClassMetadataSupport.renderAccessorBody(metadataJsonByClass.get(clazz.getName()));
        }
        controlFlowValidator.validateFunction(func);
        lifecycleValidator.validateFunction(ctx, func);
        // Check if the entry block is valid
        if (!func.hasBasicBlock(func.getEntryBlockId())) {
            throw new IllegalArgumentException("Function " + func.getName() + " has invalid entry block ID: " + func.getEntryBlockId());
        }
        var bodyBuilder = new CBodyBuilder(helper, clazz, func, usageBuffer, newCoroutineFrameContext(clazz, func));
        emitLambdaCapturePrologue(bodyBuilder, clazz, func);
        // A user `_ready` body gets the entry initialization here; coroutine `_ready`
        // entries funnel through the start thunk, which carries the same injection.
        if ("_ready".equals(func.getName()) && !func.isCoroutine()) {
            bodyBuilder.appendRaw(helper.renderOnreadyEntryInitialization(clazz, func));
        }
        // generate blocks
        bodyBuilder.appendRaw("goto " + func.getEntryBlockId() + ";\n");
        for (var bb : func) {
            bodyBuilder.beginBasicBlock(bb.id());
            for (int i = 0; i < bb.getInstructionCount(); i++) {
                var insn = bb.getInstruction(i);
                var insnGen = INSN_GENS.get(insn.opcode());
                if (insnGen == null) {
                    throw new UnsupportedOperationException("Unsupported instruction opcode: " + insn.opcode().opcode());
                }
                bodyBuilder.setCurrentPosition(bb, i, insn);
                insnGen.generateCCode(bodyBuilder);
            }
        }
        return bodyBuilder.build();
    }

    @NotNull String generateFuncBody(@NotNull LirClassDef clazz,
                                     @NotNull LirFunctionDef func,
                                     @NotNull GodotBindingUsageSession godotBindingUsageSession) {
        var usageBuffer = godotBindingUsageSession.newFunctionBuffer();
        var body = generateFuncBody(clazz, func, usageBuffer);
        godotBindingUsageSession.commit(usageBuffer);
        return body;
    }

    /// Renders the constructor-time property initializer apply body.
    /// The init helper still only produces a value; this method owns the direct backing-field first-write
    /// route so property initialization keeps unified slot-write semantics without becoming a setter call.
    private @NotNull String generatePropertyInitApplyBody(@NotNull LirClassDef clazz,
                                                          @NotNull LirPropertyDef property,
                                                          @NotNull GodotBindingUsageBuffer usageBuffer) {
        if (ctx == null || module == null) {
            throw new IllegalStateException("CCodegen not prepared. Call prepare() before generating property init apply code.");
        }
        // Instance-only route: static property writes go through the module-lifecycle static
        // sections (backing variables), never through `self->field` apply helpers.
        if (property.isStatic()) {
            throw new IllegalStateException(
                    "Property '" + clazz.getName() + "." + property.getName()
                            + "' is static; static properties have no constructor-time apply helper"
            );
        }
        // Frozen-eligible onready properties take the dedicated default route; direct
        // callers must not bypass it through this ordinary apply entry.
        if (helper.checkOnreadyInitializer(clazz, property)) {
            throw new IllegalStateException(
                    "Property '" + clazz.getName() + "." + property.getName()
                            + "' is a source-initializer onready property in the frozen plan;"
                            + " use the property default apply route instead"
            );
        }
        var initFunction = resolvePropertyInitFunction(clazz, property);
        validatePropertyInitFunctionReadyForCodegen(clazz, property, initFunction);
        var bodyBuilder = new CBodyBuilder(
                helper,
                clazz,
                initFunction,
                usageBuffer
        );
        emitPropertyConstructionFirstWrite(bodyBuilder, clazz, property, initFunction);
        return bodyBuilder.build();
    }

    /// Shared first-write emission of the constructor-time apply helpers: internal init
    /// helpers take owner fat self while the apply wrapper still receives `Class*`.
    private void emitPropertyConstructionFirstWrite(
            @NotNull CBodyBuilder bodyBuilder,
            @NotNull LirClassDef clazz,
            @NotNull LirPropertyDef property,
            @NotNull LirFunctionDef initFunction
    ) {
        bodyBuilder.applyPropertyInitializerFirstWrite(
                "self->" + property.getName(),
                property.getType(),
                clazz.getName() + "_" + initFunction.getName() + "("
                        + helper.renderOwnerFatSelfFromWrapperPtr(clazz.getName(), "self") + ")",
                initFunction.getReturnType(),
                initFunction.getReturnType() instanceof GdObjectType
                        ? CBodyBuilder.PtrKind.FAT_PTR
                        : CBodyBuilder.PtrKind.NON_OBJECT,
                // Property-init helpers are a dedicated fresh-producer entry: the apply helper must
                // consume the returned object directly instead of re-owning the field write.
                CBodyBuilder.OwnershipKind.OWNED
        );
    }

    @NotNull String generatePropertyInitApplyBody(@NotNull LirClassDef clazz,
                                                  @NotNull LirPropertyDef property,
                                                  @NotNull GodotBindingUsageSession godotBindingUsageSession) {
        var buffer = godotBindingUsageSession.newFunctionBuffer();
        var body = generatePropertyInitApplyBody(clazz, property, buffer);
        godotBindingUsageSession.commit(buffer);
        return body;
    }

    /// Renders the construction-time apply body for a plan-eligible onready property: the
    /// field's first write is the type default produced by `_onready_field_default_<prop>`,
    /// while the real source initializer defers to the ready-time apply. Routing is frozen
    /// plan membership only; ineligible properties fail instead of falling back.
    private @NotNull String generatePropertyDefaultApplyBody(@NotNull LirClassDef clazz,
                                                             @NotNull LirPropertyDef property,
                                                             @NotNull GodotBindingUsageBuffer usageBuffer) {
        if (ctx == null || module == null) {
            throw new IllegalStateException("CCodegen not prepared. Call prepare() before generating property default apply code.");
        }
        if (!helper.checkOnreadyInitializer(clazz, property)) {
            throw new IllegalStateException(
                    "Property '" + clazz.getName() + "." + property.getName()
                            + "' is not a source-initializer onready property in the frozen plan;"
                            + " the default apply route is onready-only"
            );
        }
        var defaultFunction = requireOnreadyFieldDefaultFunction(clazz, property);
        var bodyBuilder = new CBodyBuilder(
                helper,
                clazz,
                defaultFunction,
                usageBuffer
        );
        emitPropertyConstructionFirstWrite(bodyBuilder, clazz, property, defaultFunction);
        return bodyBuilder.build();
    }

    @NotNull String generatePropertyDefaultApplyBody(@NotNull LirClassDef clazz,
                                                     @NotNull LirPropertyDef property,
                                                     @NotNull GodotBindingUsageSession godotBindingUsageSession) {
        var buffer = godotBindingUsageSession.newFunctionBuffer();
        var body = generatePropertyDefaultApplyBody(clazz, property, buffer);
        godotBindingUsageSession.commit(buffer);
        return body;
    }

    /// Renders the ready-time apply body for a plan-eligible onready property: calls the
    /// source init helper and moves its OWNED result into the field, releasing the stored
    /// default. The builder stays position-less on purpose: `__prepare__` suppresses destroys
    /// only for the entry block it owns, while this overwrite must release the old value.
    private @NotNull String generateOnreadyApplyBody(@NotNull LirClassDef clazz,
                                                     @NotNull LirPropertyDef property,
                                                     @NotNull GodotBindingUsageBuffer usageBuffer) {
        var sourceInit = requireOnreadySourceInitFunction(clazz, property);
        var bodyBuilder = new CBodyBuilder(
                helper,
                clazz,
                sourceInit,
                usageBuffer
        );
        bodyBuilder.moveOwnedCallIntoSlot(
                bodyBuilder.targetOfExpr("self->" + property.getName(), property.getType()),
                clazz.getName() + "_" + sourceInit.getName() + "("
                        + helper.renderOwnerFatSelfFromWrapperPtr(clazz.getName(), "self") + ")",
                sourceInit.getReturnType()
        );
        return bodyBuilder.build();
    }

    @NotNull String generateOnreadyApplyBody(@NotNull LirClassDef clazz,
                                             @NotNull LirPropertyDef property,
                                             @NotNull GodotBindingUsageSession godotBindingUsageSession) {
        var buffer = godotBindingUsageSession.newFunctionBuffer();
        var body = generateOnreadyApplyBody(clazz, property, buffer);
        godotBindingUsageSession.commit(buffer);
        return body;
    }

    // ==== Static property module lifecycle ====

    private static @NotNull CBodyBuilder.PtrKind ptrKindOf(@NotNull GdType type) {
        return type instanceof GdObjectType ? CBodyBuilder.PtrKind.FAT_PTR : CBodyBuilder.PtrKind.NON_OBJECT;
    }

    /// Renders the per-class static defaults section body: every static property is
    /// first-written with its materialized type default in declaration order. Backing variables
    /// are zero-initialized file-scope storage, so these writes must never destroy an old value.
    private @NotNull String generateStaticDefaultsBody(@NotNull LirClassDef clazz,
                                                       @NotNull GodotBindingUsageBuffer usageBuffer) {
        if (ctx == null || module == null) {
            throw new IllegalStateException("CCodegen not prepared. Call prepare() before generating static defaults code.");
        }
        // Shell function context: the builder only needs an owner for diagnostics and temp naming;
        // no LIR instructions are executed for this synthesized section.
        var shellFunc = new LirFunctionDef(helper.renderStaticDefaultsSymbol(clazz.getName()));
        var bodyBuilder = new CBodyBuilder(helper, clazz, shellFunc, usageBuffer);
        for (var property : clazz.getProperties()) {
            if (!property.isStatic()) {
                continue;
            }
            var propertyType = property.getType();
            if (propertyType instanceof GdCompilerType) {
                throw new IllegalStateException(
                        "compiler-only type leaked into static property defaults: "
                                + clazz.getName() + "." + property.getName()
                                + " (" + propertyType.getTypeName() + ")"
                );
            }
            var backingExpr = helper.renderStaticBackingSymbol(clazz.getName(), property.getName());
            if (propertyType instanceof GdContainerType) {
                // Containers go through the builtin constructor so typed Array/Dictionary keep
                // their element-type metadata (`renderDefaultValueExprInC` only yields untyped
                // empties). The fresh temp is uninitialized, so the constructor write performs
                // no old-value destroy.
                var temp = bodyBuilder.newTempVariable("static_default", propertyType);
                bodyBuilder.declareTempVar(temp);
                helper.builtinBuilder().constructBuiltin(bodyBuilder, temp, List.of());
                bodyBuilder.applyPropertyInitializerFirstWrite(
                        backingExpr, propertyType, temp.name(), propertyType,
                        ptrKindOf(propertyType), CBodyBuilder.OwnershipKind.OWNED
                );
                // The temp's value moved into the backing slot; nothing further to destroy.
            } else {
                bodyBuilder.applyPropertyInitializerFirstWrite(
                        backingExpr, propertyType, helper.renderDefaultValueExprInC(propertyType), propertyType,
                        ptrKindOf(propertyType), CBodyBuilder.OwnershipKind.OWNED
                );
            }
        }
        return bodyBuilder.build();
    }

    @NotNull String generateStaticDefaultsBody(@NotNull LirClassDef clazz,
                                               @NotNull GodotBindingUsageSession godotBindingUsageSession) {
        var buffer = godotBindingUsageSession.newFunctionBuffer();
        var body = generateStaticDefaultsBody(clazz, buffer);
        godotBindingUsageSession.commit(buffer);
        return body;
    }

    /// Renders the per-class static initializers section body: for each static property
    /// with a source initializer (`initFunc != null` by construction), calls the hidden static
    /// `_field_init_<name>()` helper and overwrites the backing variable. The overwrite runs
    /// through `moveOwnedCallIntoSlot`, so the already-materialized default is destroyed/released
    /// exactly once and the helper result moves in without an extra copy.
    private @NotNull String generateStaticInitializersBody(@NotNull LirClassDef clazz,
                                                           @NotNull GodotBindingUsageBuffer usageBuffer) {
        if (ctx == null || module == null) {
            throw new IllegalStateException("CCodegen not prepared. Call prepare() before generating static initializers code.");
        }
        var shellFunc = new LirFunctionDef(helper.renderStaticInitializersSymbol(clazz.getName()));
        var bodyBuilder = new CBodyBuilder(helper, clazz, shellFunc, usageBuffer);
        for (var property : clazz.getProperties()) {
            if (!property.isStatic() || property.getInitFunc() == null) {
                continue;
            }
            var initFunction = resolvePropertyInitFunction(clazz, property);
            var backingExpr = helper.renderStaticBackingSymbol(clazz.getName(), property.getName());
            // Init helpers are dedicated fresh producers: the returned OWNED value moves into the
            // backing slot after the materialized default is destroyed (destroy-then-move for
            // value semantics; capture → assign → consume → release for objects).
            bodyBuilder.moveOwnedCallIntoSlot(
                    bodyBuilder.targetOfExpr(backingExpr, property.getType()),
                    clazz.getName() + "_" + initFunction.getName() + "()",
                    initFunction.getReturnType()
            );
        }
        return bodyBuilder.build();
    }

    @NotNull String generateStaticInitializersBody(@NotNull LirClassDef clazz,
                                                   @NotNull GodotBindingUsageSession godotBindingUsageSession) {
        var buffer = godotBindingUsageSession.newFunctionBuffer();
        var body = generateStaticInitializersBody(clazz, buffer);
        godotBindingUsageSession.commit(buffer);
        return body;
    }

    /// Renders the `deinitialize()` cleanup for one class's static backing variables: destroyable
    /// values are released/destroyed in reverse declaration order via the shared managed-storage
    /// free formula (`CGenHelper.renderStaticBackingDestroyStmt`). The template calls this for
    /// classes in reverse initialization order before the runtime registries are torn down.
    private @NotNull String generateStaticDeinitializeBody(@NotNull LirClassDef clazz) {
        var body = new StringBuilder();
        var staticProperties = clazz.getProperties().stream().filter(LirPropertyDef::isStatic).toList();
        for (var property : staticProperties.reversed()) {
            var stmt = helper.renderStaticBackingDestroyStmt(
                    property.getType(),
                    helper.renderStaticBackingSymbol(clazz.getName(), property.getName())
            );
            if (!stmt.isEmpty()) {
                body.append(stmt).append("\n");
            }
        }
        return body.toString();
    }

    /// All module classes ordered base-before-derived along the module's inheritance topology:
    /// a class never precedes its in-module superclass. Two consumers depend on this order —
    /// `entry.h` struct definitions embed the parent wrapper by value (`Parent _super`), so the
    /// parent type must be complete first, and Godot refuses to register an extension class whose
    /// parent extension class is not registered yet. Superclasses outside the module (engine or
    /// native roots) impose no constraint. Each pass emits, in module (`LirModule.classDefs`)
    /// order, every class whose in-module superclass is already emitted, so the result is
    /// deterministic for identical input; a class blocked behind its superclass chain can still
    /// land after unrelated classes that follow it in module order, so only the
    /// base-before-derived guarantee is contractual.
    private @NotNull List<LirClassDef> computeInheritanceClassOrder() {
        var classByName = new HashMap<String, LirClassDef>();
        for (var classDef : module.getClassDefs()) {
            classByName.put(classDef.getName(), classDef);
        }
        var remaining = new ArrayList<>(module.getClassDefs());
        var ordered = new ArrayList<LirClassDef>(remaining.size());
        var emittedNames = new HashSet<String>();
        while (!remaining.isEmpty()) {
            var progressed = false;
            for (var iterator = remaining.iterator(); iterator.hasNext(); ) {
                var candidate = iterator.next();
                var superDef = classByName.get(candidate.getSuperName());
                if (superDef == null || emittedNames.contains(superDef.getName())) {
                    ordered.add(candidate);
                    emittedNames.add(candidate.getName());
                    iterator.remove();
                    progressed = true;
                }
            }
            // The frontend rejects inheritance cycles before lowering, so a stall here means a
            // hand-built or corrupted module reached the backend; fail fast instead of emitting
            // silently unordered output.
            if (!progressed) {
                throw new IllegalStateException(
                        "Inheritance cycle among module classes: "
                                + remaining.stream().map(LirClassDef::getName).toList()
                );
            }
        }
        return List.copyOf(ordered);
    }

    /// Godot only looks up the exact extension class name. Propagate along the canonical
    /// base-first order without turning inherited values into declarations in the LIR.
    private static @NotNull Map<String, String> computeEffectiveIconPaths(@NotNull List<LirClassDef> ordered) {
        var paths = new HashMap<String, String>();
        for (var classDef : ordered) {
            if (classDef.hasAnnotation("icon")) {
                var path = classDef.getAnnotation("icon");
                if (GodotPathUtil.isTransportable(path) && GodotPathUtil.isAbsolute(path)) {
                    paths.put(classDef.getName(), path);
                } else {
                    throw new IllegalArgumentException("Invalid absolute icon path for class " + classDef.getName());
                }
            } else {
                var inherited = paths.get(classDef.getSuperName());
                if (inherited != null) {
                    paths.put(classDef.getName(), inherited);
                }
            }
        }
        return Map.copyOf(paths);
    }

    /// Classes that declare at least one static property, filtered from the module-wide
    /// base-before-derived inheritance order for the global two-phase static initialization.
    /// The only contractual guarantee is base-before-derived, including transitive ancestors
    /// reached through non-static intermediates (`A -> B -> C` orders `A` after `C` even when
    /// `B` declares no statics); static classes unrelated by inheritance are NOT guaranteed to
    /// keep their module-order relative positions, but the filtered result stays deterministic
    /// for identical input.
    private @NotNull List<LirClassDef> computeStaticInitClassOrder(@NotNull List<LirClassDef> inheritanceOrderedClassDefs) {
        return inheritanceOrderedClassDefs.stream()
                .filter(classDef -> classDef.getProperties().stream().anyMatch(LirPropertyDef::isStatic))
                .toList();
    }

    /// Module-wide C file-scope symbol conflict validation. Collects the
    /// symbols this backend is responsible for — static backing variables, per-class static
    /// defaults/initializers entries, all `${class}_${func}` functions (including synthesized
    /// getter/setter/init helpers), binding entries, property-init apply helpers, and the template-fixed per-class
    /// machinery symbols — and fails fast on any duplicate, reporting both emission sources.
    /// Coroutine/lambda helper families keep their existing risk level and are not re-spelled here.
    private void validateFileScopeSymbolsDisjoint() {
        var symbolSources = new HashMap<String, String>();
        // Fixed module-level symbols visible in entry.c; a user class named
        // e.g. `gdextension` with a function `entry` would otherwise collide with the exported
        // entry point without being reported here.
        registerFileScopeSymbol(symbolSources, "gdextension_entry", "GDExtension entry point (entry.c.ftl)");
        registerFileScopeSymbol(symbolSources, "initialize", "module initialize callback (entry.c.ftl)");
        registerFileScopeSymbol(symbolSources, "deinitialize", "module deinitialize callback (entry.c.ftl)");
        registerFileScopeSymbol(symbolSources, "class_library", "class library storage (entry.h.ftl)");
        registerFileScopeSymbol(symbolSources, "gdcc_bound_entry", "engine method entry type");
        registerFileScopeSymbol(symbolSources, "gdcc_class_call_virtual_entry", "engine virtual callback");
        registerFileScopeSymbol(symbolSources, "gdcc_class_member_taken", "registration guard (gdcc_bind.h)");
        // Lifecycle flag enumerators (anonymous enum in entry.h.ftl): enum constants live in
        // the ordinary file-scope identifier namespace, so a user function/global with the
        // same generated name must fail early — member/property names stay legal.
        for (var flag : List.of("GDCC_FLAG_ONREADY_DONE", "GDCC_FLAG_CTOR_COMPLETE", "GDCC_FLAG_HAS_ONREADY")) {
            registerFileScopeSymbol(symbolSources, flag, "lifecycle flag constant '" + flag + "' (entry.h.ftl)");
        }
        for (var classDef : module.getClassDefs()) {
            var className = classDef.getName();
            // The wrapper typedef is an ordinary file-scope identifier (`typedef struct X X`);
            // registering it makes generated typedef/table/enumerator collisions report both
            // sources instead of reaching the C compiler.
            registerFileScopeSymbol(symbolSources, className, "wrapper typedef of '" + className + "'");
            for (var suffix : List.of(
                    "_class_bind_methods", "_class_create_instance", "_class_free_instance",
                    "_class_constructor", "_class_destructor", "_class_notification",
                    "_class_get_virtual_with_data",
                    "_class_binding_callbacks", "_object_ptr", "_set_object_ptr")) {
                registerFileScopeSymbol(symbolSources, className + suffix, "class machinery of '" + className + "'");
            }
            // The vtable accessor exists only for slot-introducing classes, so it is registered
            // conditionally: a user method named `class_vtable` stays legal on slotless classes
            // but conflicts here exactly like the machinery suffixes above once emitted.
            if (helper.vtablePlanner().introducesSlot(className)) {
                registerFileScopeSymbol(symbolSources, helper.renderVtableAccessorName(className),
                        "vtable accessor of '" + className + "'");
                for (var entry : helper.vtablePlanner().slots(className)) {
                    var slot = entry.slot();
                    if (slot.introducerClassName().equals(className)) {
                        var dispatch = helper.renderDispatchEntryName(slot);
                        var source = "dispatch entry of '" + className + "." + slot.methodName() + "'";
                        registerFileScopeSymbol(symbolSources, dispatch, source);
                        registerFileScopeSymbol(symbolSources, dispatch + "_call", source);
                        registerFileScopeSymbol(symbolSources, dispatch + "_ptrcall", source);
                    }
                }
            }
            for (var function : classDef.getFunctions()) {
                var method = function.getName();
                registerFileScopeSymbol(symbolSources, className + "_" + method,
                        "function '" + className + "." + method + "'");
                // A synthetic default helper such as A__default_run$bound can alias the
                // binding entry for A__default.run, despite '$' being illegal in source names.
                if (!helper.needsBoundEntry(classDef, function)) {
                    continue;
                }
                registerFileScopeSymbol(symbolSources, helper.renderBoundEntryName(className, method),
                        "bound entry of '" + className + "." + method + "'");
                if (helper.needsEditorFrameGate(classDef, function)) {
                    registerVirtualEntrySymbols(symbolSources, classDef, method);
                }
                if (helper.countDefaultSlots(function) > 0) {
                    registerFileScopeSymbol(symbolSources,
                            helper.renderDefaultUserdataInstanceName(classDef, function),
                            "default userdata of '" + className + "." + method + "'");
                }
            }
            var hasStaticProperties = false;
            for (var property : classDef.getProperties()) {
                if (property.isStatic()) {
                    hasStaticProperties = true;
                    registerFileScopeSymbol(symbolSources,
                            helper.renderStaticBackingSymbol(className, property.getName()),
                            "static property backing of '" + className + "." + property.getName() + "'");
                } else {
                    registerFileScopeSymbol(symbolSources,
                            helper.renderPropertyConstructionApplyHelperName(classDef, property),
                            "property construction apply helper of '" + className + "." + property.getName() + "'");
                    if (helper.checkOnreadyInitializer(classDef, property)) {
                        registerFileScopeSymbol(symbolSources,
                                helper.renderOnreadyApplyHelperName(classDef, property),
                                "onready apply helper of '" + className + "." + property.getName() + "'");
                    }
                }
            }
            if (hasStaticProperties) {
                registerFileScopeSymbol(symbolSources, helper.renderStaticDefaultsSymbol(className),
                        "static defaults entry of '" + className + "'");
                registerFileScopeSymbol(symbolSources, helper.renderStaticInitializersSymbol(className),
                        "static initializers entry of '" + className + "'");
            }
            if (helper.onreadyPlan().classPlan(className).chainHasOnreadyInitializer()) {
                // An inherited initializer needs a composite callback even without a local _ready.
                registerVirtualEntrySymbols(symbolSources, classDef, "_ready");
                registerFileScopeSymbol(symbolSources,
                        helper.renderOnreadyChainApplyHelperName(className),
                        "onready chain apply helper of '" + className + "'");
                registerFileScopeSymbol(symbolSources,
                        helper.renderOnreadyRootApplyHelperName(className),
                        "onready root apply adapter of '" + className + "'");
                registerFileScopeSymbol(symbolSources,
                        helper.renderOnreadyReadyHelperName(className),
                        "onready composite ready helper of '" + className + "'");
                registerFileScopeSymbol(symbolSources,
                        helper.renderOnreadyClassNameGetterName(className),
                        "onready class-name key getter of '" + className + "'");
            }
        }
        for (var rootPlan : helper.onreadyPlan().rootLookupPlans()) {
            registerFileScopeSymbol(symbolSources,
                    helper.renderOnreadyLookupEntryTypeName(rootPlan.rootClassName()),
                    "onready lookup entry typedef of root '" + rootPlan.rootClassName() + "'");
            registerFileScopeSymbol(symbolSources,
                    helper.renderOnreadyLookupTableName(rootPlan.rootClassName()),
                    "onready lookup table of root '" + rootPlan.rootClassName() + "'");
            registerFileScopeSymbol(symbolSources,
                    helper.renderOnreadyInitializeHelperName(rootPlan.rootClassName()),
                    "onready entry-initialization helper of root '" + rootPlan.rootClassName() + "'");
        }
    }

    private void registerVirtualEntrySymbols(
            @NotNull Map<String, String> symbolSources,
            @NotNull LirClassDef owner,
            @NotNull String method
    ) {
        var entry = helper.renderVirtualEntryName(owner, method);
        var source = "virtual entry of '" + owner.getName() + "." + method + "'";
        registerFileScopeSymbol(symbolSources, entry, source);
        registerFileScopeSymbol(symbolSources, entry + "_ptrcall", source);
    }

    private static void registerFileScopeSymbol(
            @NotNull Map<String, String> symbolSources,
            @NotNull String symbol,
            @NotNull String source
    ) {
        var previous = symbolSources.putIfAbsent(symbol, source);
        if (previous != null) {
            throw new IllegalStateException(
                    "C file-scope symbol conflict: '" + symbol + "' is emitted by both "
                            + previous + " and " + source
                            + "; rename the conflicting class, function, or property"
            );
        }
    }


    @Override
    public List<GeneratedFile> generate() {
        if (ctx == null || module == null) {
            throw new IllegalStateException("CCodegen not prepared. Call prepare() before generate().");
        }
        // Validate ABI surfaces before backend synthesizes helpers or touches outward metadata.
        publicAbiValidator.validateModule(module);
        this.generateDefaultGetterSetterInitialization();
        this.validatePropertyInitFunctionsReadyForCodegen();
        // Runs after getter/setter/init synthesis so synthesized names join the conflict surface.
        this.validateFileScopeSymbolsDisjoint();
        this.generateFunctionPrepareBlock();
        this.ensureFunctionFinallyBlock();
        for (var classDef : module.getClassDefs()) {
            for (var function : classDef.getFunctions()) {
                controlFlowValidator.validateFunction(function);
                lifecycleValidator.validateFunction(ctx, function);
            }
        }
        var inheritanceOrderedClassDefs = computeInheritanceClassOrder();
        var effectiveIconPaths = computeEffectiveIconPaths(inheritanceOrderedClassDefs);
        var staticInitClassDefs = computeStaticInitClassOrder(inheritanceOrderedClassDefs);
        try {
            var usageSession = GodotBindingUsageSession.forRegistry(ctx.classRegistry());
            // Template-visible registrations are committed only after `entry.c` renders successfully.
            var templateUsageBuffer = usageSession.newFunctionBuffer();
            var bodyRender = new GenerateRenderFacade(
                    (classDef, func) -> generateFuncBody(classDef, func, usageSession),
                    (classDef, property) -> generatePropertyInitApplyBody(classDef, property, usageSession),
                    (classDef, property) -> generatePropertyDefaultApplyBody(classDef, property, usageSession),
                    (classDef, property) -> generateOnreadyApplyBody(classDef, property, usageSession),
                    classDef -> generateStaticDefaultsBody(classDef, usageSession),
                    classDef -> generateStaticInitializersBody(classDef, usageSession),
                    this::generateStaticDeinitializeBody,
                    templateUsageBuffer
            );
            var cTplCtx = new HashMap<>(Map.of(
                    "module", module,
                    "StringUtil", new DefaultObjectWrapperBuilder(Configuration.VERSION_2_3_34)
                            .build().getStaticModels().get(StringUtil.class.getName()),
                    "helper", helper,
                    "bodyRender", bodyRender,
                    "staticInitClassDefs", staticInitClassDefs,
                    "inheritanceOrderedClassDefs", inheritanceOrderedClassDefs,
                    "effectiveIconPaths", effectiveIconPaths
            ));
            if (helper.supportsHotReload()) {
                var catalog = CHrxIdentityCatalog.collect(module, ctx, helper);
                cTplCtx.put("hrxAnchorToken", catalog.anchorTokenHex());
                cTplCtx.put("hrxIdentities", catalog.identities());
                cTplCtx.put("hrxRebindEntries", catalog.rebindEntries());
            }
            var cSrc = TemplateLoader.renderFromClasspath("template/entry.c.ftl", cTplCtx);
            usageSession.commit(templateUsageBuffer);
            var usedEngineMethods = usageSession.engineMethods();
            var usedEngineConstructors = usageSession.engineConstructors();
            var usedModuleLocalBindings = usageSession.moduleLocalBindings();
            // Header guards must be real C identifiers: display-oriented module names may contain
            // spaces or punctuation, which would otherwise collide every generated header behind
            // the same first `#ifndef` identifier and silently suppress their contents.
            var headerGuardPrefix = GodotBindingSupport.cIdentifier(
                    "GDEXTENSION_" + module.getModuleName().toUpperCase(Locale.ROOT)
            );
            var objectFatPtrSpecs = CObjectFatPtrCollector.collect(
                    module,
                    ctx.classRegistry(),
                    usedEngineMethods,
                    usedEngineConstructors,
                    usedModuleLocalBindings
            );
            var bindTplCtx = Map.of(
                    "module", module,
                    "helper", helper,
                    "headerGuardPrefix", headerGuardPrefix,
                    "usedEngineMethods", usedEngineMethods,
                    "usedEngineConstructors", usedEngineConstructors,
                    "usedModuleLocalBindings", usedModuleLocalBindings
            );
            var engineMethodBindsSrc = TemplateLoader.renderFromClasspath(
                    "template/engine_method_binds.h.ftl",
                    bindTplCtx
            );
            var objectFatPtrTypesTplCtx = Map.of(
                    "module", module,
                    "helper", helper,
                    "headerGuardPrefix", headerGuardPrefix,
                    "objectFatPtrSpecs", objectFatPtrSpecs
            );
            var objectFatPtrTypesSrc = TemplateLoader.renderFromClasspath(
                    "template/object_fat_ptr_types.h.ftl",
                    objectFatPtrTypesTplCtx
            );
            var hTplCtx = Map.of(
                    "module", module,
                    "helper", helper,
                    "headerGuardPrefix", headerGuardPrefix,
                    "inheritanceOrderedClassDefs", inheritanceOrderedClassDefs
            );
            var hSrc = TemplateLoader.renderFromClasspath("template/entry.h.ftl", hTplCtx);
            cSrc = CCodeFormatter.format(cSrc);
            engineMethodBindsSrc = CCodeFormatter.format(engineMethodBindsSrc);
            objectFatPtrTypesSrc = CCodeFormatter.format(objectFatPtrTypesSrc);
            hSrc = CCodeFormatter.format(hSrc);

            var cBytes = cSrc.getBytes(StandardCharsets.UTF_8);
            var engineMethodBindsBytes = engineMethodBindsSrc.getBytes(StandardCharsets.UTF_8);
            var objectFatPtrTypesBytes = objectFatPtrTypesSrc.getBytes(StandardCharsets.UTF_8);
            var hBytes = hSrc.getBytes(StandardCharsets.UTF_8);

            var cFile = new GeneratedFile(cBytes, "entry.c");
            var engineMethodBindsFile = new GeneratedFile(engineMethodBindsBytes, "engine_method_binds.h");
            var objectFatPtrTypesFile = new GeneratedFile(objectFatPtrTypesBytes, "object_fat_ptr_types.h");
            var hFile = new GeneratedFile(hBytes, "entry.h");
            return List.of(cFile, engineMethodBindsFile, objectFatPtrTypesFile, hFile);
        } catch (IOException | TemplateException e) {
            throw new RuntimeException("Failed to generate C code: " + e.getMessage(), e);
        }
    }

    @Override
    public void prepare(@NotNull CodegenContext ctx, @NotNull LirModule module) {
        this.ctx = ctx;
        this.module = module;
        var registry = ctx.classRegistry();
        for (var classDef : module.getClassDefs()) {
            registry.addGdccClass(classDef);
        }
        // Class-metadata synthesis runs before CGenHelper construction so the static
        // `() -> Dictionary` binding shape is collected together with user functions.
        this.metadataJsonByClass = CClassMetadataSupport.synthesize(module, ctx, Instant.now()).metadataJsonByClass();
        this.helper = new CGenHelper(ctx, module.getClassDefs());
        // Freeze the onready plan before `generate` backfills `initFunc` — only a
        // pre-synthesis snapshot separates source initializers from synthesized defaults.
        helper.onreadyPlan();
    }

    public boolean hasCoroutineFunctions() {
        if (helper == null) {
            throw new IllegalStateException("CCodegen not prepared. Call prepare() before hasCoroutineFunctions().");
        }
        return helper.hasCoroutineFunctions();
    }

    /// Delegates to the helper's frozen onready session plan.
    @NotNull COnreadyPlan onreadyPlan() {
        if (helper == null) {
            throw new IllegalStateException("CCodegen not prepared. Call prepare() before onreadyPlan().");
        }
        return helper.onreadyPlan();
    }
}
