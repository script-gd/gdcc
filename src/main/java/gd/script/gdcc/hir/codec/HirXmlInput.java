package gd.script.gdcc.hir.codec;

import gd.script.gdcc.exception.InvalidHirModuleException;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.xml.XMLConstants;
import javax.xml.stream.Location;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/// Reads namespace-free XML 1.0 without taking ownership of the caller's stream.
final class HirXmlInput {
    private HirXmlInput() {
    }

    static Element read(InputStream input) throws IOException {
        var source = new CallerInput(Objects.requireNonNull(input, "input"));
        Element root;
        try {
            var reader = secureFactory().createXMLStreamReader(source, StandardCharsets.UTF_8.name());
            try {
                root = readDocument(reader);
            } finally {
                reader.close();
            }
        } catch (XMLStreamException e) {
            // Parser-generated decoding errors can also have an IOException cause.
            if (source.failure != null) {
                throw source.failure;
            }
            var location = e.getLocation();
            var context = location == null ? "HIR XML" : "HIR XML " + position(location);
            throw new InvalidHirModuleException(context + ": " + e.getMessage(), e);
        }
        // StAX may interpret a caller's EOFException as a successful end of document.
        if (source.failure != null) {
            throw source.failure;
        }
        return root;
    }

    private static XMLInputFactory secureFactory() {
        var factory = XMLInputFactory.newDefaultFactory();
        factory.setProperty("jdk.xml.dtd.support", "deny");
        factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
        factory.setProperty(XMLInputFactory.IS_NAMESPACE_AWARE, true);
        factory.setProperty(XMLConstants.ACCESS_EXTERNAL_DTD, "");
        factory.setXMLResolver((_, _, _, _) -> {
            throw new XMLStreamException("External XML resource resolution is forbidden");
        });
        return factory;
    }

    private static Element readDocument(XMLStreamReader reader) throws XMLStreamException {
        var version = reader.getVersion();
        if (version != null && !version.equals("1.0")) {
            throw invalid(reader, "expected XML version 1.0");
        }
        var encoding = reader.getCharacterEncodingScheme();
        if (encoding != null && !StandardCharsets.UTF_8.name().equalsIgnoreCase(encoding)) {
            throw invalid(reader, "expected UTF-8 encoding");
        }

        var open = new ArrayDeque<ElementBuilder>();
        Element root = null;
        while (reader.hasNext()) {
            switch (reader.next()) {
                case XMLStreamConstants.START_ELEMENT -> open.push(startElement(reader));
                case XMLStreamConstants.END_ELEMENT -> {
                    var element = open.pop().finish();
                    if (open.isEmpty()) {
                        root = element;
                    } else {
                        open.peek().children.add(element);
                    }
                }
                case XMLStreamConstants.CHARACTERS, XMLStreamConstants.CDATA, XMLStreamConstants.SPACE -> {
                    var element = open.peek();
                    if (element != null) {
                        element.text.append(reader.getTextCharacters(), reader.getTextStart(), reader.getTextLength());
                    }
                }
                case XMLStreamConstants.COMMENT, XMLStreamConstants.PROCESSING_INSTRUCTION -> {
                    var element = open.peek();
                    if (element != null && element.firstCommentOrProcessingInstruction == null) {
                        element.firstCommentOrProcessingInstruction = position(reader.getLocation());
                    }
                }
                case XMLStreamConstants.DTD -> throw invalid(reader, "DOCTYPE is forbidden");
                case XMLStreamConstants.ENTITY_REFERENCE -> throw invalid(reader, "Unresolved entity reference");
                default -> {
                }
            }
        }
        if (root == null) {
            throw invalid(reader, "missing document element");
        }
        return root;
    }

    private static ElementBuilder startElement(XMLStreamReader reader) {
        if (hasExtraNamespace(reader) || isQualified(reader.getPrefix(), reader.getNamespaceURI())) {
            throw invalid(reader, "XML namespaces are not supported");
        }
        var element = new ElementBuilder(reader.getLocalName(), position(reader.getLocation()));
        for (var index = 0; index < reader.getAttributeCount(); index++) {
            if (isQualified(reader.getAttributePrefix(index), reader.getAttributeNamespace(index))) {
                throw invalid(reader, "XML namespaces are not supported");
            }
            element.attributes.put(reader.getAttributeLocalName(index), reader.getAttributeValue(index));
        }
        return element;
    }

    private static boolean hasExtraNamespace(XMLStreamReader reader) {
        for (var index = 0; index < reader.getNamespaceCount(); index++) {
            var prefix = reader.getNamespacePrefix(index);
            var namespace = reader.getNamespaceURI(index);
            if (XMLConstants.XML_NS_PREFIX.equals(prefix) && XMLConstants.XML_NS_URI.equals(namespace)) {
                continue;
            }
            if (isQualified(prefix, namespace)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isQualified(@Nullable String prefix, @Nullable String namespace) {
        return (prefix != null && !prefix.isEmpty()) || (namespace != null && !namespace.isEmpty());
    }

    private static Position position(Location location) {
        return new Position(location.getLineNumber(), location.getColumnNumber());
    }

    private static InvalidHirModuleException invalid(XMLStreamReader reader, String message) {
        return new InvalidHirModuleException("HIR XML " + position(reader.getLocation()) + ": " + message);
    }

    /// A 1-based XML parser location, independent of positions within instruction text.
    record Position(int line, int column) {
        @Override
        public @NotNull String toString() {
            return "line " + line + ", column " + column;
        }
    }

    /// @param text the untrimmed concatenation of the immediate text and CDATA nodes
    /// @param firstCommentOrProcessingInstruction the first direct comment or processing instruction, if any
    record Element(
            String name,
            Position position,
            Map<String, String> attributes,
            List<Element> children,
            String text,
            @Nullable Position firstCommentOrProcessingInstruction
    ) {
        Element {
            attributes = Collections.unmodifiableMap(new LinkedHashMap<>(attributes));
            children = List.copyOf(children);
        }
    }

    private static final class ElementBuilder {
        private final String name;
        private final Position position;
        private final Map<String, String> attributes = new LinkedHashMap<>();
        private final List<Element> children = new ArrayList<>();
        private final StringBuilder text = new StringBuilder();
        private @Nullable Position firstCommentOrProcessingInstruction;

        private ElementBuilder(String name, Position position) {
            this.name = name;
            this.position = position;
        }

        private Element finish() {
            return new Element(name, position, attributes, children, text.toString(),
                    firstCommentOrProcessingInstruction);
        }
    }

    private static final class CallerInput extends FilterInputStream {
        private @Nullable IOException failure;

        private CallerInput(InputStream input) {
            super(input);
        }

        @Override
        public int read() throws IOException {
            try {
                return super.read();
            } catch (IOException e) {
                failure = e;
                throw e;
            }
        }

        @Override
        public int read(byte @NotNull [] buffer, int offset, int length) throws IOException {
            try {
                return super.read(buffer, offset, length);
            } catch (IOException e) {
                failure = e;
                throw e;
            }
        }

        @Override
        public void close() {
            // StAX can close its input when it reaches EOF.
        }
    }
}
