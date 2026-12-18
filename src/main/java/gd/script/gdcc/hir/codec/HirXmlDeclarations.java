package gd.script.gdcc.hir.codec;

import gd.script.gdcc.hir.HirAnnotation;
import gd.script.gdcc.hir.HirCapture;
import gd.script.gdcc.hir.HirClass;
import gd.script.gdcc.hir.HirFunctionDecl;
import gd.script.gdcc.hir.HirLambda;
import gd.script.gdcc.hir.HirLambdaMeta;
import gd.script.gdcc.hir.HirModuleBuilder;
import gd.script.gdcc.hir.HirParameter;
import gd.script.gdcc.hir.HirProperty;
import gd.script.gdcc.hir.HirSignal;
import gd.script.gdcc.hir.HirSignalParameter;
import gd.script.gdcc.hir.codec.HirXmlBodyReader.Shape;
import gd.script.gdcc.hir.codec.HirXmlInput.Element;
import gd.script.gdcc.type.GdType;
import gd.script.gdcc.type.GdVoidType;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

import static gd.script.gdcc.hir.codec.HirXmlStructure.checkAttributes;
import static gd.script.gdcc.hir.codec.HirXmlStructure.checkStructuralText;
import static gd.script.gdcc.hir.codec.HirXmlStructure.decodeFreeAttribute;
import static gd.script.gdcc.hir.codec.HirXmlStructure.invalid;
import static gd.script.gdcc.hir.codec.HirXmlStructure.readOwnership;
import static gd.script.gdcc.hir.codec.HirXmlStructure.requireAttribute;

/// Reads the ordered declaration tree and defers concrete bodies to checked module publication.
final class HirXmlDeclarations {
    private HirXmlDeclarations() {
    }

    static HirModuleBuilder read(Element root) {
        var shapes = new IdentityHashMap<Element, Shape>();
        checkDocument(root, shapes);
        var name = decodeFreeAttribute(root, "name", requireAttribute(root, "name"));
        var builder = new HirModuleBuilder(name);
        var bodies = new ArrayList<DeferredBody>();
        var position = "Module '" + name + "'";
        for (var owner : root.children()) {
            builder.addClass(readClass(owner, position, shapes, bodies));
        }
        for (var body : bodies) {
            builder.defineBody(body.owner(), body.function().name(),
                    editor -> HirXmlBodyReader.read(editor, body.shape(), body.function().entryOwnerships(), body.position()));
        }
        return builder;
    }

    /// Checks the whole XML structure before constructing types or registering body authors.
    private static void checkDocument(Element root, Map<Element, Shape> shapes) {
        if (!root.name().equals("hir")) {
            throw invalid(root, "expected <hir> document root");
        }
        checkElement(root, "version", "name");
        var version = requireAttribute(root, "version");
        if (!version.equals("1")) {
            throw invalid(root, "unsupported HIR version '" + version + "' (expected '1')");
        }
        requireAttribute(root, "name");
        checkChildren(root, "class_def");
        checkUniqueAttribute(root.children(), "name", "class");
        for (var owner : root.children()) {
            checkClass(owner, shapes);
        }
    }

    private static void checkClass(Element owner, Map<Element, Shape> shapes) {
        checkElement(owner, "name", "super", "is_abstract", "is_tool", "source_file", "source_class_name");
        requireAttribute(owner, "super");
        readFlag(owner, "is_abstract");
        readFlag(owner, "is_tool");
        checkChildren(owner, "annotation", "signals", "properties", "functions");
        checkAnnotations(owner);
        for (var signal : checkMembers(owner, "signals", "signal")) {
            checkElement(signal, "name");
            checkChildren(signal, "annotation", "parameters");
            checkAnnotations(signal);
            checkSignatureParameters(requireChild(signal, "parameters"), false);
        }
        for (var property : checkMembers(owner, "properties", "property")) {
            checkElement(property, "name", "type", "is_static", "init_func", "getter_func", "setter_func");
            checkTypeAttribute(property);
            readFlag(property, "is_static");
            checkChildren(property, "annotation");
            checkAnnotations(property);
        }
        for (var function : checkMembers(owner, "functions", "function")) {
            checkFunction(function, shapes);
        }
    }

    private static void checkFunction(Element function, Map<Element, Shape> shapes) {
        checkElement(function, "name", "is_static", "is_abstract", "is_vararg", "is_hidden", "is_coroutine", "is_lambda");
        readFlag(function, "is_static");
        var isAbstract = readFlag(function, "is_abstract");
        readFlag(function, "is_vararg");
        readFlag(function, "is_hidden");
        readFlag(function, "is_coroutine");
        checkChildren(function, "annotation", "captures", "meta", "parameters", "return_type", "variables", "basic_blocks");
        checkLambda(function, readFlag(function, "is_lambda"));
        checkAnnotations(function);
        checkSignatureParameters(requireChild(function, "parameters"), true);
        var returnType = requireChild(function, "return_type");
        checkElement(returnType, "type", "ownership");
        checkTypeAttribute(returnType);
        checkChildren(returnType);

        if (isAbstract) {
            var variables = findChild(function, "variables");
            var blocks = findChild(function, "basic_blocks");
            var body = variables != null ? variables : blocks;
            if (body != null) {
                throw invalid(body, "abstract function must not have a body");
            }
            return;
        }
        var variables = requireChild(function, "variables");
        var blocks = requireChild(function, "basic_blocks");
        shapes.put(function, HirXmlBodyReader.readShape(variables, blocks));
    }

    private static void checkLambda(Element function, boolean isLambda) {
        var captures = findChild(function, "captures");
        var meta = findChild(function, "meta");
        if (!isLambda && (captures != null || meta != null)) {
            throw invalid(captures != null ? captures : meta, "only a lambda may declare captures or metadata");
        }
        if (captures != null) {
            checkElement(captures);
            checkChildren(captures, "capture");
            for (var capture : captures.children()) {
                checkElement(capture, "name", "type", "ownership");
                requireAttribute(capture, "name");
                checkTypeAttribute(capture);
                checkChildren(capture);
            }
        }
        if (meta != null) {
            checkElement(meta, "source_identity_key", "call_site_context");
            requireAttribute(meta, "source_identity_key");
            checkChildren(meta);
        }
    }

    private static void checkSignatureParameters(Element parameters, boolean defaultsAllowed) {
        checkElement(parameters);
        checkChildren(parameters, "parameter");
        checkUniqueAttribute(parameters.children(), "name", "parameter");
        for (var parameter : parameters.children()) {
            if (defaultsAllowed) {
                checkElement(parameter, "name", "type", "ownership", "default_value_func");
            } else {
                checkElement(parameter, "name", "type");
            }
            checkTypeAttribute(parameter);
            checkChildren(parameter);
        }
    }

    private static void checkAnnotations(Element parent) {
        var annotations = annotationElements(parent);
        checkUniqueAttribute(annotations, "key", "annotation key");
        for (var annotation : annotations) {
            checkElement(annotation, "key", "value");
            requireAttribute(annotation, "value");
            checkChildren(annotation);
        }
    }

    private static List<Element> checkMembers(Element owner, String containerName, String memberName) {
        var container = findChild(owner, containerName);
        if (container == null) {
            return List.of();
        }
        checkElement(container);
        checkChildren(container, memberName);
        checkUniqueAttribute(container.children(), "name", memberName);
        return container.children();
    }

    private static void checkUniqueAttribute(List<Element> elements, String attribute, String role) {
        var seen = new HashSet<String>();
        for (var element : elements) {
            var value = requireAttribute(element, attribute);
            if (!seen.add(value)) {
                throw invalid(element, "duplicate " + role + " '" + value + "'");
            }
        }
    }

    private static void checkElement(Element element, String... allowedAttributes) {
        checkAttributes(element, allowedAttributes);
        checkStructuralText(element);
    }

    private static void checkChildren(Element element, String... allowedChildren) {
        var allowed = Arrays.asList(allowedChildren);
        for (var child : element.children()) {
            if (!allowed.contains(child.name())) {
                throw invalid(child, "unexpected <" + child.name() + "> in <" + element.name() + ">");
            }
        }
    }

    private static void checkTypeAttribute(Element element) {
        if (requireAttribute(element, "type").isEmpty()) {
            throw invalid(element, "type attribute must not be empty");
        }
    }

    private static HirClass readClass(Element element, String modulePosition, Map<Element, Shape> shapes,
                                      List<DeferredBody> bodies) {
        var name = requireAttribute(element, "name");
        var position = modulePosition + ", class '" + name + "'";
        var signals = members(element, "signals").stream().map(signal -> readSignal(signal, position)).toList();
        var properties = members(element, "properties").stream().map(property -> readProperty(property, position)).toList();
        var functions = members(element, "functions").stream()
                .map(function -> readFunction(function, name, position, shapes.get(function), bodies)).toList();
        return new HirClass(name, requireAttribute(element, "super"),
                readFlag(element, "is_abstract"), readFlag(element, "is_tool"),
                readOptionalFreeAttribute(element, "source_file"), readOptionalFreeAttribute(element, "source_class_name"),
                readAnnotations(element), signals, properties, functions);
    }

    private static HirSignal readSignal(Element element, String classPosition) {
        var name = requireAttribute(element, "name");
        var position = classPosition + ", signal '" + name + "'";
        var parameters = new ArrayList<HirSignalParameter>();
        for (var parameter : requireChild(element, "parameters").children()) {
            var parameterName = requireAttribute(parameter, "name");
            parameters.add(new HirSignalParameter(parameterName,
                    readType(parameter, position + ", parameter '" + parameterName + "'")));
        }
        return new HirSignal(name, readAnnotations(element), parameters);
    }

    private static HirProperty readProperty(Element element, String classPosition) {
        var name = requireAttribute(element, "name");
        return new HirProperty(name, readType(element, classPosition + ", property '" + name + "'"),
                readFlag(element, "is_static"), readAnnotations(element),
                element.attributes().get("init_func"), element.attributes().get("getter_func"),
                element.attributes().get("setter_func"));
    }

    private static HirFunctionDecl readFunction(Element element, String owner, String classPosition,
                                                @Nullable Shape shape, List<DeferredBody> bodies) {
        var name = requireAttribute(element, "name");
        var position = classPosition + ", function '" + name + "'";
        var isAbstract = readFlag(element, "is_abstract");
        var parameters = new ArrayList<HirParameter>();
        for (var parameter : requireChild(element, "parameters").children()) {
            var parameterName = requireAttribute(parameter, "name");
            parameters.add(new HirParameter(parameterName,
                    readType(parameter, position + ", parameter '" + parameterName + "'"),
                    readOwnership(parameter), parameter.attributes().get("default_value_func")));
        }
        var result = requireChild(element, "return_type");
        var returnType = readType(result, position + " return type");
        if (returnType instanceof GdVoidType) {
            checkAttributes(result, "type");
        }
        var declaration = new HirFunctionDecl(name, readFlag(element, "is_static"), isAbstract,
                readFlag(element, "is_vararg"), readFlag(element, "is_hidden"), readFlag(element, "is_coroutine"),
                readLambda(element, position), readAnnotations(element), parameters, returnType,
                returnType instanceof GdVoidType ? null : readOwnership(result), null);
        if (shape != null) {
            bodies.add(new DeferredBody(owner, declaration, shape, position));
        }
        return declaration;
    }

    private static @Nullable HirLambda readLambda(Element function, String position) {
        if (!readFlag(function, "is_lambda")) {
            return null;
        }
        var captures = new ArrayList<HirCapture>();
        for (var capture : members(function, "captures")) {
            var name = requireAttribute(capture, "name");
            captures.add(new HirCapture(name, readType(capture, position + ", capture '" + name + "'"), readOwnership(capture)));
        }
        var meta = findChild(function, "meta");
        if (meta == null) {
            return new HirLambda(captures, null);
        }
        var key = decodeFreeAttribute(meta, "source_identity_key", requireAttribute(meta, "source_identity_key"));
        var context = readOptionalFreeAttribute(meta, "call_site_context");
        try {
            return new HirLambda(captures, new HirLambdaMeta(key, context));
        } catch (IllegalArgumentException ex) {
            throw invalid(meta, ex.getMessage());
        }
    }

    private static GdType readType(Element element, String position) {
        return HirXmlTypeCodec.decode(requireAttribute(element, "type"),
                position + ", " + HirXmlStructure.position(element));
    }

    private static List<HirAnnotation> readAnnotations(Element parent) {
        var annotations = new ArrayList<HirAnnotation>();
        for (var annotation : annotationElements(parent)) {
            annotations.add(new HirAnnotation(requireAttribute(annotation, "key"),
                    decodeFreeAttribute(annotation, "value", requireAttribute(annotation, "value"))));
        }
        return annotations;
    }

    private static boolean readFlag(Element element, String attribute) {
        var value = element.attributes().get(attribute);
        if (value == null || value.equals("false")) {
            return false;
        }
        if (value.equals("true")) {
            return true;
        }
        throw invalid(element, "attribute '" + attribute + "' must be 'true' or 'false'");
    }

    private static @Nullable String readOptionalFreeAttribute(Element element, String attribute) {
        var value = element.attributes().get(attribute);
        return value == null ? null : decodeFreeAttribute(element, attribute, value);
    }

    private static List<Element> annotationElements(Element parent) {
        return parent.children().stream().filter(child -> child.name().equals("annotation")).toList();
    }

    private static List<Element> members(Element parent, String containerName) {
        var container = findChild(parent, containerName);
        return container == null ? List.of() : container.children();
    }

    private static Element requireChild(Element parent, String name) {
        var child = findChild(parent, name);
        if (child == null) {
            throw invalid(parent, "missing <" + name + ">");
        }
        return child;
    }

    private static @Nullable Element findChild(Element parent, String name) {
        Element first = null;
        for (var child : parent.children()) {
            if (child.name().equals(name)) {
                if (first != null) {
                    throw invalid(child, "duplicate <" + name + "> in <" + parent.name() + ">");
                }
                first = child;
            }
        }
        return first;
    }

    /// An already checked XML body deferred until all declarations have been linked.
    ///
    /// @param owner    the containing class name
    /// @param function the declaration supplying the entry roles
    /// @param shape    the checked result table, entry and ordered blocks
    /// @param position the containing model position for diagnostics
    private record DeferredBody(String owner, HirFunctionDecl function, Shape shape, String position) {
    }
}
