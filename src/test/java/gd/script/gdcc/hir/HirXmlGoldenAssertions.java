package gd.script.gdcc.hir;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class HirXmlGoldenAssertions {
    private HirXmlGoldenAssertions() {
    }

    static String fixtureText(String path) throws IOException {
        try (var stream = HirXmlGoldenAssertions.class.getResourceAsStream(path)) {
            assertNotNull(stream, path);
            // Match Java text blocks and LF-delimited opcode sections even after a CRLF checkout.
            return new String(stream.readAllBytes(), UTF_8).replace("\r\n", "\n");
        }
    }

    static void assertGolden(String resource, byte[] xml, String... wireAnchors) throws Exception {
        try (var stream = HirXmlGoldenAssertions.class.getResourceAsStream("/hir/writer/" + resource)) {
            assertNotNull(stream, resource);
            assertDocument(stream.readAllBytes(), xml);
            var actualText = new String(xml, UTF_8);
            for (var anchor : wireAnchors) {
                assertTrue(actualText.contains(anchor), () -> "Missing canonical XML text: " + anchor);
            }
        }
    }

    static void assertDocument(byte[] golden, byte[] xml) throws Exception {
        var expected = parse(golden);
        var actual = parse(xml);
        assertEquals(expected.getXmlVersion(), actual.getXmlVersion(), "XML version");
        assertEquals(expected.getXmlEncoding(), actual.getXmlEncoding(), "XML encoding");
        compareElements(expected.getDocumentElement(), actual.getDocumentElement(), "");
    }

    private static Document parse(byte[] bytes) throws Exception {
        var factory = DocumentBuilderFactory.newDefaultInstance();
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
        return factory.newDocumentBuilder().parse(new ByteArrayInputStream(bytes));
    }

    private static void compareElements(Element expected, Element actual, String parent) {
        var path = parent + "/" + expected.getTagName();
        assertEquals(expected.getTagName(), actual.getTagName(), path);
        assertEquals(attributes(expected), attributes(actual), path + " attributes");
        if (expected.getTagName().equals("instructions")) {
            assertEquals(instructionLines(expected, path), instructionLines(actual, path), path);
        } else {
            var expectedChildren = childElements(expected, path);
            var actualChildren = childElements(actual, path);
            assertEquals(expectedChildren.size(), actualChildren.size(), path + " child count");
            for (var i = 0; i < expectedChildren.size(); i++) {
                compareElements(expectedChildren.get(i), actualChildren.get(i), path + "[" + i + "]");
            }
        }
    }

    private static Map<String, String> attributes(Element element) {
        var result = new HashMap<String, String>();
        var attributes = element.getAttributes();
        for (var i = 0; i < attributes.getLength(); i++) {
            var attribute = attributes.item(i);
            result.put(attribute.getNodeName(), attribute.getNodeValue());
        }
        return result;
    }

    private static List<Element> childElements(Element element, String path) {
        var children = new ArrayList<Element>();
        for (var child = element.getFirstChild(); child != null; child = child.getNextSibling()) {
            if (child instanceof Element childElement) {
                children.add(childElement);
            } else {
                assertTrue(child.getNodeType() == Node.TEXT_NODE && child.getNodeValue().isBlank(),
                        () -> "Unexpected content under " + path);
            }
        }
        return children;
    }

    private static List<String> instructionLines(Element element, String path) {
        for (var child = element.getFirstChild(); child != null; child = child.getNextSibling()) {
            assertEquals(Node.TEXT_NODE, child.getNodeType(), path + " must contain direct instruction text");
        }
        return element.getTextContent().lines().map(String::strip).filter(line -> !line.isEmpty()).toList();
    }
}
