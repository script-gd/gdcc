package gd.script.gdcc.hir.codec;

import gd.script.gdcc.exception.InvalidHirModuleException;
import gd.script.gdcc.hir.HirInstructionFacts;
import gd.script.gdcc.hir.HirModule;
import org.jetbrains.annotations.NotNull;

import javax.xml.stream.XMLOutputFactory;
import javax.xml.stream.XMLStreamException;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Objects;

/// Reads and writes whole HIR XML modules.
public final class HirXmlCodec {
    private HirXmlCodec() {
    }

    /// Reads and validates a complete module without closing the caller's stream.
    /// Reports invalid HIR through [InvalidHirModuleException] and stream failures through [IOException].
    public static @NotNull HirModule read(@NotNull InputStream in, @NotNull HirInstructionFacts facts)
            throws IOException {
        Objects.requireNonNull(in, "in");
        Objects.requireNonNull(facts, "facts");
        return HirXmlDeclarations.read(HirXmlInput.read(in)).finish(facts);
    }

    /// Revalidates the module and encodes it completely before touching the caller's stream.
    /// Does not flush or close the stream. An I/O failure may leave a partial write.
    public static void write(@NotNull HirModule module, @NotNull OutputStream out,
                             @NotNull HirInstructionFacts facts) throws IOException {
        Objects.requireNonNull(out, "out");
        var bytes = module.readValidated(facts, HirXmlCodec::encode);
        out.write(bytes);
    }

    private static byte[] encode(HirModule module) {
        var bytes = new ByteArrayOutputStream();
        try {
            // The byte-stream overload preserves valid supplementary characters as UTF-8.
            var xml = XMLOutputFactory.newDefaultFactory()
                    .createXMLStreamWriter(bytes, StandardCharsets.UTF_8.name());
            HirXmlLayout.writeDocument(xml, module);
            xml.flush();
            xml.close();
        } catch (XMLStreamException e) {
            throw new InvalidHirModuleException("Module '" + module.name() + "': cannot encode HIR XML", e);
        }
        return bytes.toByteArray();
    }
}
