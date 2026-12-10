package gd.script.gdcc.hir;

import gd.script.gdcc.exception.InvalidHirFunctionException;
import gd.script.gdcc.exception.InvalidHirModuleException;
import gd.script.gdcc.hir.verify.HirModuleTypeVerifier;
import gd.script.gdcc.scope.ClassRegistry;
import gd.script.gdcc.scope.ScopeOwnerKind;
import gd.script.gdcc.type.GdObjectType;
import gd.script.gdcc.type.GdType;
import gd.script.gdcc.type.GdVoidType;
import org.jetbrains.annotations.Nullable;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static gd.script.gdcc.frontend.FrontendClassNameContract.CORO_STATE_CLASS_SEPARATOR;
import static gd.script.gdcc.frontend.FrontendClassNameContract.startsWithCoroStateClassPrefix;

/// Checks module declaration shape and links against the already collected owner facts.
final class HirModuleLinker {
    private HirModuleLinker() {
    }

    static void checkDeclarations(String moduleName, List<HirClass> classes, HirInstructionFacts facts) {
        if (moduleName == null || moduleName.codePoints().allMatch(HirModuleLinker::isWhitespace)) {
            throw invalid("Module", "name must not be blank");
        }
        var position = "Module '" + moduleName + "'";
        for (var owner : classes) {
            checkClassName(owner.name(), position + " class name");
            checkClassName(owner.superName(), classPosition(position, owner) + " superclass");
        }
        var checkedOwners = new HashSet<String>();
        try {
            for (var owner : classes) {
                var at = classPosition(position, owner);
                checkParentChain(owner.superName(), facts, checkedOwners, at);
                checkMembers(owner, facts, at);
            }
            for (var owner : classes) {
                if (!owner.isAbstract()) {
                    var contracts = facts.findAbstractInstanceContracts(owner.name());
                    var at = classPosition(position, owner);
                    if (contracts == null) {
                        throw invalid(at, "cannot establish its abstract instance contracts");
                    }
                    for (var contract : contracts) {
                        if (!HirModuleInstructionFacts.isImplemented(contract)) {
                            var nearest = contract.nearest();
                            throw invalid(at, "does not implement abstract instance contract '"
                                    + contract.declaringOwner() + "." + contract.name() + "'"
                                    + (nearest == null ? "" : "; nearest declaration is on '" + nearest.declaringOwner() + "'"));
                        }
                    }
                }
            }
        } catch (InvalidHirFunctionException ex) {
            throw new InvalidHirModuleException(ex.getMessage(), ex);
        }
    }

    static void checkBodySignature(String position, HirFunctionDecl declaration, HirFunction body) {
        if (!declaration.name().equals(body.name())) {
            throw invalid(position, "body name '" + body.name() + "' does not match its declaration");
        }
        var signature = body.signature();
        if (declaration.parameters().size() != signature.parameterTypes().size()) {
            throw invalid(position, "body signature parameter count does not match its declaration");
        }
        for (var i = 0; i < signature.parameterTypes().size(); i++) {
            checkSameType(declaration.parameters().get(i).type(), signature.parameterTypes().get(i),
                    position + " body signature parameter #" + (i + 1));
        }
        checkSameType(declaration.returnType(), signature.returnType(), position + " body signature return type");
    }

    private static void checkParentChain(String name, HirInstructionFacts facts, Set<String> checked, String position) {
        var path = new HashSet<String>();
        var current = name;
        while (!checked.contains(current)) {
            checkClassName(current, position + " superclass chain");
            if (!path.add(current)) {
                throw invalid(position, "inheritance cycle through '" + current + "'");
            }
            var knownType = ClassRegistry.tryParseStrictTextType(current, null);
            var object = facts.findObjectClass(current);
            var parent = facts.findObjectSuperclass(current);
            if ((knownType != null && !(knownType instanceof GdObjectType)) || facts.isAmbiguousTypeName(current)
                    || object == null || parent == null || !parent.equals(object.superName())
                    || (object.ownerKind() != ScopeOwnerKind.ENGINE && object.ownerKind() != ScopeOwnerKind.GDCC)) {
                throw invalid(position, "superclass '" + current + "' is not a known canonical Object class");
            }
            if (parent.isEmpty()) {
                break;
            }
            current = parent;
        }
        checked.addAll(path);
    }

    private static void checkMembers(HirClass owner, HirInstructionFacts facts, String position) {
        checkAnnotations(owner.annotations(), position);
        var signalNames = new HashSet<String>();
        for (var signal : owner.signals()) {
            checkUniqueSymbol(signal.name(), signalNames, position + " signal");
            var at = position + ", signal '" + signal.name() + "'";
            checkAnnotations(signal.annotations(), at);
            var parameters = new HashSet<String>();
            for (var parameter : signal.parameters()) {
                checkUniqueSymbol(parameter.name(), parameters, at + " parameter");
                HirModuleTypeVerifier.checkValueType(parameter.type(), facts, at + " parameter '" + parameter.name() + "'");
            }
        }
        var propertyNames = new HashSet<String>();
        for (var property : owner.properties()) {
            checkUniqueSymbol(property.name(), propertyNames, position + " property");
            var at = position + ", property '" + property.name() + "'";
            checkAnnotations(property.annotations(), at);
            HirModuleTypeVerifier.checkValueType(property.type(), facts, at + " type");
        }
        var functions = new HashMap<String, HirFunctionDecl>();
        for (var function : owner.functions()) {
            checkSymbol(function.name(), position + " function name");
            if (functions.putIfAbsent(function.name(), function) != null) {
                throw invalid(position, "duplicate function '" + function.name() + "'");
            }
            checkFunction(owner, function, facts, position + ", function '" + function.name() + "'");
        }
        for (var property : owner.properties()) {
            checkPropertyLinks(property, functions, position + ", property '" + property.name() + "'");
        }
        for (var function : owner.functions()) {
            checkDefaultLinks(function, functions, position + ", function '" + function.name() + "'");
        }
    }

    private static void checkFunction(
            HirClass owner, HirFunctionDecl function, HirInstructionFacts facts, String position) {
        checkAnnotations(function.annotations(), position);
        if (function.isAbstract() && (function.isStatic() || !owner.isAbstract() || function.body() != null)) {
            throw invalid(position, "an abstract function must be non-static, bodyless and owned by an abstract class");
        }
        var parameters = function.parameters();
        if (!function.isStatic()) {
            if (parameters.isEmpty()
                    || !(parameters.getFirst().type() instanceof GdObjectType(var className))
                    || !owner.name().equals(className)) {
                throw invalid(position, "instance receiver must have the exact owner type '" + owner.name() + "'");
            }
            if (parameters.getFirst().defaultValueFunc() != null) {
                throw invalid(position, "instance receiver cannot have a default_value_func");
            }
        }
        var names = new HashSet<String>();
        var sawDefault = false;
        for (var parameter : parameters) {
            checkUniqueSymbol(parameter.name(), names, position + " parameter");
            var at = position + " parameter '" + parameter.name() + "'";
            HirModuleTypeVerifier.checkValueType(parameter.type(), facts, at);
            if (parameter.defaultValueFunc() != null) {
                sawDefault = true;
            } else if (sawDefault) {
                throw invalid(at, "default_value_func declarations must form a contiguous suffix");
            }
        }
        HirModuleTypeVerifier.checkReturnType(function.returnType(), facts, position + " return type");
    }

    private static void checkPropertyLinks(HirProperty property, Map<String, HirFunctionDecl> functions, String position) {
        if (property.initFunc() != null) {
            var at = position + " init_func";
            var helper = requireHelper(property.initFunc(), functions, at);
            if (!helper.isHidden() || helper.isStatic() != property.isStatic()
                    || helper.parameters().size() != (property.isStatic() ? 0 : 1)) {
                throw invalid(at, "expected a hidden initializer of the same staticness with only its receiver, if any");
            }
            checkSameType(property.type(), helper.returnType(), at + " return type");
        }
        if (property.isStatic() && (property.getterFunc() != null || property.setterFunc() != null)) {
            throw invalid(position, "static properties cannot declare getter_func or setter_func");
        }
        if (property.getterFunc() != null) {
            var at = position + " getter_func";
            var getter = requireHelper(property.getterFunc(), functions, at);
            checkAccessor(getter, 1, at);
            checkSameType(property.type(), getter.returnType(), at + " return type");
        }
        if (property.setterFunc() != null) {
            var at = position + " setter_func";
            var setter = requireHelper(property.setterFunc(), functions, at);
            checkAccessor(setter, 2, at);
            checkSameType(property.type(), setter.parameters().get(1).type(), at + " value parameter");
            checkSameType(GdVoidType.VOID, setter.returnType(), at + " return type");
        }
    }

    private static void checkAccessor(HirFunctionDecl helper, int parameterCount, String position) {
        if (helper.isStatic() || helper.isHidden() || isMalformedIdentifier(helper.name())
                || helper.name().equals("_init") || helper.name().equals("new")
                || helper.parameters().size() != parameterCount) {
            throw invalid(position, "expected a bindable instance accessor with " + parameterCount + " parameter(s)");
        }
    }

    private static void checkDefaultLinks(
            HirFunctionDecl function, Map<String, HirFunctionDecl> functions, String position) {
        for (var parameter : function.parameters()) {
            if (parameter.defaultValueFunc() == null) {
                continue;
            }
            var at = position + " parameter '" + parameter.name() + "' default_value_func";
            var helper = requireHelper(parameter.defaultValueFunc(), functions, at);
            if (!helper.isHidden() || (function.isStatic() && !helper.isStatic())
                    || helper.parameters().size() != (helper.isStatic() ? 0 : 1)) {
                throw invalid(at, "expected a hidden zero-argument static helper or an instance receiver-only helper");
            }
            checkSameType(parameter.type(), helper.returnType(), at + " return type");
        }
    }

    private static HirFunctionDecl requireHelper(String name, Map<String, HirFunctionDecl> functions, String position) {
        checkSymbol(name, position);
        var helper = functions.get(name);
        if (helper == null) {
            throw invalid(position, "helper '" + name + "' is not declared in the same owner");
        }
        // The module builder already requires a body source for each concrete declaration.
        if (helper.isAbstract() || helper.isVararg()
                || (!helper.parameters().isEmpty() && helper.parameters().getLast().defaultValueFunc() != null)) {
            throw invalid(position, "helper '" + name + "' must be concrete, non-vararg and have no default parameters");
        }
        return helper;
    }

    private static void checkSameType(GdType expected, GdType actual, String position) {
        if (!HirModuleTypeVerifier.sameType(expected, actual)) {
            throw invalid(position, "type must match exactly");
        }
    }

    private static void checkAnnotations(List<HirAnnotation> annotations, String position) {
        var keys = new HashSet<String>();
        for (var annotation : annotations) {
            checkUniqueSymbol(annotation.key(), keys, position + " annotation key");
            // Reject missing values when linking; an empty value is valid.
            //noinspection ConstantValue
            if (annotation.value() == null) {
                throw invalid(position, "missing annotation value for '" + annotation.key() + "'");
            }
        }
    }

    private static void checkUniqueSymbol(@Nullable String name, Set<String> used, String position) {
        checkSymbol(name, position);
        if (!used.add(name)) {
            throw invalid(position, "duplicate name '" + name + "'");
        }
    }

    private static void checkClassName(String name, String position) {
        checkSymbol(name, position);
        if (name.startsWith("compiler::") || startsWithCoroStateClassPrefix(name)
                || name.contains(CORO_STATE_CLASS_SEPARATOR)) {
            throw invalid(position, "reserved class name '" + name + "'");
        }
        if (isMalformedIdentifier(name)) {
            throw invalid(position, "invalid canonical class name '" + name + "'");
        }
    }

    private static boolean isMalformedIdentifier(String name) {
        return !ClassRegistry.isLegalGodotIdentifier(name) || name.codePoints().anyMatch(
                cp -> isWhitespace(cp) || Character.isISOControl(cp) || Character.isIdentifierIgnorable(cp));
    }

    private static void checkSymbol(@Nullable String name, String position) {
        if (name == null || name.isEmpty()) {
            throw invalid(position, "symbol must not be empty");
        }
        for (var index = 0; index < name.length(); ) {
            var codePoint = name.codePointAt(index);
            if (!isXmlCharacter(codePoint)) {
                throw invalid(position, "symbol contains an invalid XML character U+" + Integer.toHexString(codePoint));
            }
            if (isWhitespace(codePoint)) {
                throw invalid(position, "symbol must not contain whitespace");
            }
            index += Character.charCount(codePoint);
        }
    }

    private static boolean isXmlCharacter(int codePoint) {
        return codePoint == '\t' || codePoint == '\n' || codePoint == '\r'
                || (codePoint >= 0x20 && codePoint <= 0xD7FF)
                || (codePoint >= 0xE000 && codePoint <= 0xFFFD)
                || (codePoint >= 0x10000 && codePoint <= 0x10FFFF);
    }

    private static boolean isWhitespace(int codePoint) {
        return Character.isWhitespace(codePoint) || Character.isSpaceChar(codePoint) || codePoint == 0x85;
    }

    private static String classPosition(String modulePosition, HirClass owner) {
        return modulePosition + ", class '" + owner.name() + "'";
    }

    private static InvalidHirModuleException invalid(String position, String reason) {
        return new InvalidHirModuleException(position + ": " + reason);
    }
}
