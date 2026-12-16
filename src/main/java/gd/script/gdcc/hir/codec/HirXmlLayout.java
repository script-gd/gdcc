package gd.script.gdcc.hir.codec;

import gd.script.gdcc.exception.InvalidHirModuleException;
import gd.script.gdcc.hir.HirAnnotation;
import gd.script.gdcc.hir.HirClass;
import gd.script.gdcc.hir.HirFunction;
import gd.script.gdcc.hir.HirFunctionDecl;
import gd.script.gdcc.hir.HirLambda;
import gd.script.gdcc.hir.HirModule;
import gd.script.gdcc.hir.HirProperty;
import gd.script.gdcc.hir.HirSignal;
import gd.script.gdcc.insn.HirDef;
import gd.script.gdcc.insn.HirFunctionDomain.BlockId;
import gd.script.gdcc.insn.HirFunctionDomain.ValueId;
import gd.script.gdcc.insn.HirInstruction;
import gd.script.gdcc.insn.HirOwnership;
import gd.script.gdcc.insn.Phase.Hir;
import gd.script.gdcc.type.GdType;
import org.jetbrains.annotations.Nullable;

import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamWriter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/// Writes the canonical declaration and CFG layout of a validated HIR module.
final class HirXmlLayout {
    private final XMLStreamWriter xml;

    private HirXmlLayout(XMLStreamWriter xml) {
        this.xml = xml;
    }

    /// Writes a complete document without flushing or closing the supplied XML writer.
    static void writeDocument(XMLStreamWriter xml, HirModule module) throws XMLStreamException {
        new HirXmlLayout(xml).writeModule(module);
    }

    private void writeModule(HirModule module) throws XMLStreamException {
        xml.writeStartDocument("UTF-8", "1.0");
        xml.writeCharacters("\n");
        xml.writeStartElement("hir");
        xml.writeAttribute("version", "1");
        writeFreeAttribute("name", module.name());
        var position = "Module '" + module.name() + "'";
        for (var owner : module.classes()) {
            writeClass(owner, position + ", class '" + owner.name() + "'");
        }
        xml.writeEndElement();
        xml.writeEndDocument();
    }

    private void writeClass(HirClass owner, String position) throws XMLStreamException {
        xml.writeStartElement("class_def");
        xml.writeAttribute("name", owner.name());
        xml.writeAttribute("super", owner.superName());
        writeFlag("is_abstract", owner.isAbstract());
        writeFlag("is_tool", owner.isTool());
        writeFreeAttribute("source_file", owner.sourceFile());
        writeFreeAttribute("source_class_name", owner.sourceClassName());
        writeAnnotations(owner.annotations());

        if (!owner.signals().isEmpty()) {
            xml.writeStartElement("signals");
            for (var signal : owner.signals()) {
                writeSignal(signal, position + ", signal '" + signal.name() + "'");
            }
            xml.writeEndElement();
        }
        if (!owner.properties().isEmpty()) {
            xml.writeStartElement("properties");
            for (var property : owner.properties()) {
                writeProperty(property, position + ", property '" + property.name() + "'");
            }
            xml.writeEndElement();
        }
        if (!owner.functions().isEmpty()) {
            xml.writeStartElement("functions");
            for (var function : owner.functions()) {
                writeFunction(function, position + ", function '" + function.name() + "'");
            }
            xml.writeEndElement();
        }
        xml.writeEndElement();
    }

    private void writeSignal(HirSignal signal, String position) throws XMLStreamException {
        xml.writeStartElement("signal");
        xml.writeAttribute("name", signal.name());
        writeAnnotations(signal.annotations());
        if (startList("parameters", signal.parameters())) {
            for (var parameter : signal.parameters()) {
                writeSignatureParameter(parameter.name(), parameter.type(), null, null, position);
            }
            xml.writeEndElement();
        }
        xml.writeEndElement();
    }

    private void writeProperty(HirProperty property, String position) throws XMLStreamException {
        var hasAnnotations = !property.annotations().isEmpty();
        if (hasAnnotations) {
            xml.writeStartElement("property");
        } else {
            xml.writeEmptyElement("property");
        }
        xml.writeAttribute("name", property.name());
        xml.writeAttribute("type", HirXmlTypeCodec.encode(property.type(), position));
        writeFlag("is_static", property.isStatic());
        writeOptionalAttribute("init_func", property.initFunc());
        writeOptionalAttribute("getter_func", property.getterFunc());
        writeOptionalAttribute("setter_func", property.setterFunc());
        if (hasAnnotations) {
            writeAnnotations(property.annotations());
            xml.writeEndElement();
        }
    }

    private void writeFunction(HirFunctionDecl function, String position) throws XMLStreamException {
        xml.writeStartElement("function");
        xml.writeAttribute("name", function.name());
        writeFlag("is_static", function.isStatic());
        writeFlag("is_abstract", function.isAbstract());
        writeFlag("is_vararg", function.isVararg());
        writeFlag("is_hidden", function.isHidden());
        writeFlag("is_coroutine", function.isCoroutine());
        writeFlag("is_lambda", function.isLambda());
        writeAnnotations(function.annotations());
        if (function.lambda() != null) {
            writeLambda(function.lambda(), position);
        }
        if (startList("parameters", function.parameters())) {
            for (var parameter : function.parameters()) {
                writeSignatureParameter(parameter.name(), parameter.type(), parameter.ownership(),
                        parameter.defaultValueFunc(), position);
            }
            xml.writeEndElement();
        }
        xml.writeEmptyElement("return_type");
        xml.writeAttribute("type", HirXmlTypeCodec.encode(function.returnType(), position + " return type"));
        if (function.returnOwnership() != null) {
            writeOwnership(function.returnOwnership());
        }
        var body = function.body();
        if (body != null) {
            writeBody(body, position);
        }
        xml.writeEndElement();
    }

    private void writeLambda(HirLambda lambda, String position) throws XMLStreamException {
        if (startList("captures", lambda.captures())) {
            for (var capture : lambda.captures()) {
                xml.writeEmptyElement("capture");
                xml.writeAttribute("name", capture.name());
                xml.writeAttribute("type", HirXmlTypeCodec.encode(capture.type(), position + ", capture '" + capture.name() + "'"));
                writeOwnership(capture.ownership());
            }
            xml.writeEndElement();
        }
        var meta = lambda.meta();
        if (meta != null) {
            xml.writeEmptyElement("meta");
            writeFreeAttribute("source_identity_key", meta.sourceIdentityKey());
            writeFreeAttribute("call_site_context", meta.callSiteContext());
        }
    }

    private void writeSignatureParameter(String name, GdType type, @Nullable HirOwnership ownership,
                                         @Nullable String defaultValueFunc,
                                         String position) throws XMLStreamException {
        xml.writeEmptyElement("parameter");
        xml.writeAttribute("name", name);
        xml.writeAttribute("type", HirXmlTypeCodec.encode(type, position + ", parameter '" + name + "'"));
        if (ownership != null) {
            writeOwnership(ownership);
        }
        writeOptionalAttribute("default_value_func", defaultValueFunc);
    }

    private void writeAnnotations(List<HirAnnotation> annotations) throws XMLStreamException {
        for (var annotation : annotations.stream().sorted(Comparator.comparing(HirAnnotation::key)).toList()) {
            xml.writeEmptyElement("annotation");
            xml.writeAttribute("key", annotation.key());
            writeFreeAttribute("value", annotation.value());
        }
    }

    private void writeBody(HirFunction body, String position) throws XMLStreamException {
        var ids = WireIds.collect(body.blocks());
        if (startList("variables", ids.results())) {
            for (var result : ids.results()) {
                var at = position + ", block '" + ids.blockId(result.block()) + "', instruction #" + result.instructionNumber();
                writeDefinition("variable", result.definition(), body, ids, at + " result", false);
            }
            xml.writeEndElement();
        }

        xml.writeStartElement("basic_blocks");
        var entry = ids.blocks().get(body.entryBlockId());
        if (entry == null) {
            throw new InvalidHirModuleException(position + ": missing or unplaced entry block");
        }
        xml.writeAttribute("entry", entry);
        for (var block : body.blocks()) {
            writeBlock(body, block, ids, position);
        }
        xml.writeEndElement();
    }

    private void writeBlock(HirFunction body, HirFunction.Block block, WireIds ids, String position) throws XMLStreamException {
        var blockId = ids.blockId(block.id());
        var at = position + ", block '" + blockId + "'";
        xml.writeStartElement("basic_block");
        xml.writeAttribute("id", blockId);
        writeFreeAttribute("name", body.blockName(block.id()));
        if (startList("parameters", block.parameters())) {
            var entry = block.id() == body.entryBlockId();
            for (var i = 0; i < block.parameters().size(); i++) {
                var parameter = block.parameters().get(i);
                var location = at + ", parameter #" + (i + 1);
                if (entry && parameter.ownership() != body.signature().parameterOwnerships().get(i)) {
                    throw new InvalidHirModuleException(location + ": entry ownership does not match the signature");
                }
                writeDefinition("parameter", parameter, body, ids, location, entry);
            }
            xml.writeEndElement();
        }

        xml.writeStartElement("instructions");
        var number = 1;
        for (var instruction : block.instructions()) {
            writeInstruction(instruction, ids, at + ", instruction #" + number++);
        }
        var terminator = block.terminator();
        if (terminator == null) {
            throw new InvalidHirModuleException(at + ": missing terminator");
        }
        writeInstruction(terminator, ids, at + ", terminator #" + number);
        xml.writeEndElement();
        xml.writeEndElement();
    }

    private void writeOwnership(HirOwnership ownership) throws XMLStreamException {
        xml.writeAttribute("ownership", switch (ownership) {
            case TRIVIAL -> "trivial";
            case OWNED -> "owned";
            case BORROWED -> "borrowed";
        });
    }

    private void writeDefinition(String element, HirDef definition, HirFunction body, WireIds ids, String position, boolean entry)
            throws XMLStreamException {
        xml.writeEmptyElement(element);
        xml.writeAttribute("id", ids.valueId(definition.id()));
        xml.writeAttribute("type", HirXmlTypeCodec.encodeDefinition(definition.type(), position));
        if (!entry) {
            writeOwnership(definition.ownership());
        }
        writeFreeAttribute("name", body.valueName(definition.id()));
    }

    private void writeInstruction(HirInstruction<Hir> instruction, WireIds ids, String position) throws XMLStreamException {
        String line;
        try {
            line = HirInstructionCodec.writeLine(instruction, ids);
        } catch (InvalidHirModuleException | IllegalArgumentException ex) {
            throw new InvalidHirModuleException(position + ": " + ex.getMessage(), ex);
        }
        xml.writeCharacters(line);
        xml.writeCharacters("\n");
    }

    private boolean startList(String element, List<?> values) throws XMLStreamException {
        if (values.isEmpty()) {
            xml.writeEmptyElement(element);
            return false;
        }
        xml.writeStartElement(element);
        return true;
    }

    private void writeFlag(String name, boolean enabled) throws XMLStreamException {
        if (enabled) {
            xml.writeAttribute(name, "true");
        }
    }

    private void writeOptionalAttribute(String name, @Nullable String value) throws XMLStreamException {
        if (value != null) {
            xml.writeAttribute(name, value);
        }
    }

    private void writeFreeAttribute(String name, @Nullable String value) throws XMLStreamException {
        if (value != null) {
            xml.writeAttribute(name, HirXmlLexemes.freeAttribute(value));
        }
    }

    /// The result table refers to an instruction's actual definition, not a slot or second definition.
    ///
    /// @param definition        the instruction result and its type
    /// @param block             the result's defining block
    /// @param instructionNumber the one-based instruction position in the block
    private record Result(HirDef definition, BlockId block, int instructionNumber) {
    }

    /// Wire identities for one function, shared between the tables and instruction operands.
    ///
    /// @param blocks  block identities in placement-based numbering
    /// @param values  value identities in definition-based numbering
    /// @param results only the instruction results, in definition order
    private record WireIds(Map<BlockId, String> blocks, Map<ValueId, String> values, List<Result> results)
            implements HirInstructionCodec.IdProjection {
        private static WireIds collect(List<HirFunction.Block> orderedBlocks) {
            var blocks = new IdentityHashMap<BlockId, String>();
            var values = new IdentityHashMap<ValueId, String>();
            var results = new ArrayList<Result>();
            for (var block : orderedBlocks) {
                blocks.put(block.id(), "b" + blocks.size());
                for (var parameter : block.parameters()) {
                    values.put(parameter.id(), "v" + values.size());
                }
                var number = 1;
                for (var instruction : block.instructions()) {
                    for (var definition : instruction.results()) {
                        var result = (HirDef) definition;
                        values.put(result.id(), "v" + values.size());
                        results.add(new Result(result, block.id(), number));
                    }
                    number++;
                }
            }
            return new WireIds(blocks, values, results);
        }

        @Override
        public String blockId(BlockId id) {
            return requireId(blocks, id, "block");
        }

        @Override
        public String valueId(ValueId id) {
            return requireId(values, id, "value");
        }

        private static <I> String requireId(Map<I, String> ids, I id, String role) {
            var wireId = ids.get(id);
            if (wireId == null) {
                throw new InvalidHirModuleException(role + " identity has no wire ID in this function");
            }
            return wireId;
        }
    }
}
