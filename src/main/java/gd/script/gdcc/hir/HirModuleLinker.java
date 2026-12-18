package gd.script.gdcc.hir;

import gd.script.gdcc.exception.InvalidHirFunctionException;
import gd.script.gdcc.exception.InvalidHirModuleException;
import gd.script.gdcc.hir.verify.HirSymbolVerifier;
import gd.script.gdcc.hir.verify.HirTypeVerifier;
import gd.script.gdcc.type.GdType;
import gd.script.gdcc.util.StringUtil;
import org.jetbrains.annotations.Nullable;

import java.util.HashSet;
import java.util.List;
import java.util.Set;


/// Checks declaration shape without resolving references to classes, members, or helpers.
final class HirModuleLinker {
    private HirModuleLinker() {
    }

    static void checkDeclarations(String moduleName, List<HirClass> classes) {
        if (moduleName == null || StringUtil.isUnicodeBlank(moduleName)) {
            throw invalid("Module", "name must not be blank");
        }
        var position = "Module '" + moduleName + "'";
        var names = new HashSet<String>();
        for (var owner : classes) {
            if (!names.add(owner.name())) {
                throw invalid(position, "duplicate class '" + owner.name() + "'");
            }
            checkClassName(owner.name(), position + " class name");
            checkClassName(owner.superName(), classPosition(position, owner) + " superclass");
        }
        try {
            for (var owner : classes) {
                var at = classPosition(position, owner);
                checkMembers(owner, at);
            }
        } catch (InvalidHirFunctionException ex) {
            throw new InvalidHirModuleException(ex.getMessage(), ex);
        }
    }

    static void checkBodySignature(String position, HirFunctionDecl declaration, HirFunction body) {
        if (!declaration.name().equals(body.name())) {
            throw invalid(position, "body name '" + body.name() + "' does not match its declaration");
        }
        // The module carries only one signature on the wire; its two in-memory descriptions must agree.
        var signature = body.signature();
        if (declaration.isCoroutine() != signature.isCoroutine()) {
            throw invalid(position, "body coroutine flag does not match its declaration");
        }
        if (declaration.isLambda() != signature.isLambda()) {
            throw invalid(position, "body lambda role does not match its declaration");
        }
        var captures = declaration.captures();
        if (captures.size() != signature.captureCount()) {
            throw invalid(position, "body capture count does not match its declaration");
        }
        if (captures.size() + declaration.parameters().size() != signature.parameterTypes().size()) {
            throw invalid(position, "body signature parameter count does not match its declaration");
        }
        for (var i = 0; i < captures.size(); i++) {
            checkSameType(captures.get(i).type(), signature.parameterTypes().get(i),
                    position + " body signature capture #" + (i + 1));
        }
        for (var i = 0; i < declaration.parameters().size(); i++) {
            checkSameType(declaration.parameters().get(i).type(), signature.parameterTypes().get(captures.size() + i),
                    position + " body signature parameter #" + (i + 1));
        }
        if (!declaration.entryOwnerships().equals(signature.parameterOwnerships())) {
            throw invalid(position, "body signature input ownership does not match its declaration");
        }
        if (declaration.returnOwnership() != signature.returnOwnership()) {
            throw invalid(position, "body signature return ownership does not match its declaration");
        }
        checkSameType(declaration.returnType(), signature.returnType(), position + " body signature return type");
    }

    private static void checkMembers(HirClass owner, String position) {
        checkAnnotations(owner.annotations(), position);
        var signalNames = new HashSet<String>();
        for (var signal : owner.signals()) {
            checkUniqueSymbol(signal.name(), signalNames, position + " signal");
            var at = position + ", signal '" + signal.name() + "'";
            checkAnnotations(signal.annotations(), at);
            var parameters = new HashSet<String>();
            for (var parameter : signal.parameters()) {
                checkUniqueSymbol(parameter.name(), parameters, at + " parameter");
                HirTypeVerifier.checkShape(parameter.type(), at + " parameter '" + parameter.name() + "'");
            }
        }
        var propertyNames = new HashSet<String>();
        for (var property : owner.properties()) {
            checkUniqueSymbol(property.name(), propertyNames, position + " property");
            var at = position + ", property '" + property.name() + "'";
            checkAnnotations(property.annotations(), at);
            HirTypeVerifier.checkShape(property.type(), at + " type");
            checkOptionalSymbol(property.initFunc(), at + " init_func");
            checkOptionalSymbol(property.getterFunc(), at + " getter_func");
            checkOptionalSymbol(property.setterFunc(), at + " setter_func");
        }
        var functions = new HashSet<String>();
        for (var function : owner.functions()) {
            checkUniqueSymbol(function.name(), functions, position + " function");
            var at = position + ", function '" + function.name() + "'";
            checkAnnotations(function.annotations(), at);
            for (var capture : function.captures()) {
                checkSymbol(capture.name(), at + " capture");
                HirTypeVerifier.checkShape(capture.type(), at + " capture '" + capture.name() + "'");
            }
            var names = new HashSet<String>();
            for (var parameter : function.parameters()) {
                checkUniqueSymbol(parameter.name(), names, at + " parameter");
                var parameterAt = at + " parameter '" + parameter.name() + "'";
                HirTypeVerifier.checkShape(parameter.type(), parameterAt);
                checkOptionalSymbol(parameter.defaultValueFunc(), parameterAt + " default_value_func");
            }
            HirTypeVerifier.checkShape(function.returnType(), at + " return type");
        }
    }

    private static void checkOptionalSymbol(@Nullable String name, String position) {
        if (name != null) {
            checkSymbol(name, position);
        }
    }

    private static void checkSameType(GdType expected, GdType actual, String position) {
        if (!HirTypeVerifier.sameShape(expected, actual)) {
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
        if (!HirTypeVerifier.isClassName(name)) {
            throw invalid(position, "invalid canonical class name '" + name + "'");
        }
    }

    private static void checkSymbol(@Nullable String name, String position) {
        if (name == null || name.isEmpty()) {
            throw invalid(position, "symbol must not be empty");
        }
        for (var index = 0; index < name.length(); ) {
            var codePoint = name.codePointAt(index);
            if (HirSymbolVerifier.isInvalidXmlCharacter(codePoint)) {
                throw invalid(position, "symbol contains an invalid XML character U+" + Integer.toHexString(codePoint));
            }
            if (HirSymbolVerifier.isWhitespace(codePoint)) {
                throw invalid(position, "symbol must not contain whitespace");
            }
            index += Character.charCount(codePoint);
        }
    }

    private static String classPosition(String modulePosition, HirClass owner) {
        return modulePosition + ", class '" + owner.name() + "'";
    }

    private static InvalidHirModuleException invalid(String position, String reason) {
        return new InvalidHirModuleException(position + ": " + reason);
    }
}
