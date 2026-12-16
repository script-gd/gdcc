package gd.script.gdcc.hir.codec;

import gd.script.gdcc.exception.InvalidHirModuleException;
import gd.script.gdcc.hir.HirModuleBuilder.BodyEditor;
import gd.script.gdcc.hir.codec.HirInstructionCodec.IdResolution;
import gd.script.gdcc.hir.codec.HirXmlInput.Element;
import gd.script.gdcc.insn.HirDef;
import gd.script.gdcc.insn.HirFunctionDomain.BlockId;
import gd.script.gdcc.insn.HirFunctionDomain.ValueId;
import gd.script.gdcc.insn.HirInstruction;
import gd.script.gdcc.insn.HirOwnership;
import gd.script.gdcc.insn.HirTerminator;
import gd.script.gdcc.insn.Phase.Hir;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import static gd.script.gdcc.hir.codec.HirXmlStructure.checkAttributes;
import static gd.script.gdcc.hir.codec.HirXmlStructure.checkStructuralText;
import static gd.script.gdcc.hir.codec.HirXmlStructure.decodeFreeAttribute;
import static gd.script.gdcc.hir.codec.HirXmlStructure.invalid;
import static gd.script.gdcc.hir.codec.HirXmlStructure.readOwnership;
import static gd.script.gdcc.hir.codec.HirXmlStructure.requireAttribute;

/// Binds one concrete function's XML body in its fresh editor domain.
final class HirXmlBodyReader {
    private static final Pattern WIRE_ID = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*|[0-9]+");

    private final BodyEditor editor;
    private final Map<String, Block> blocks = new LinkedHashMap<>();
    private final Map<String, ValueId> values = new HashMap<>();
    private final Map<String, Result> results = new LinkedHashMap<>();
    private final Set<String> claimedResults = new HashSet<>();

    private HirXmlBodyReader(BodyEditor editor) {
        this.editor = editor;
    }

    static Shape readShape(Element variables, Element basicBlocks) {
        checkAttributes(variables);
        checkStructuralText(variables);
        for (var variable : variables.children()) {
            if (!variable.name().equals("variable")) {
                throw invalid(variable, "unexpected <" + variable.name() + "> in <variables>");
            }
            checkDefinitionShape(variable);
        }
        checkAttributes(basicBlocks, "entry");
        checkStructuralText(basicBlocks);
        requireAttribute(basicBlocks, "entry");
        if (basicBlocks.children().isEmpty()) {
            throw invalid(basicBlocks, "<basic_blocks> must contain at least one <basic_block>");
        }
        var blocks = new ArrayList<BlockShape>(basicBlocks.children().size());
        for (var block : basicBlocks.children()) {
            blocks.add(readBlockShape(block));
        }
        return new Shape(variables.children(), basicBlocks, List.copyOf(blocks));
    }

    private static BlockShape readBlockShape(Element element) {
        if (!element.name().equals("basic_block")) {
            throw invalid(element, "unexpected <" + element.name() + "> in <basic_blocks>");
        }
        checkAttributes(element, "id", "name");
        checkStructuralText(element);
        requireAttribute(element, "id");
        Element parameters = null;
        Element instructions = null;
        for (var child : element.children()) {
            switch (child.name()) {
                case "parameters" -> {
                    if (parameters != null) {
                        throw invalid(child, "duplicate <parameters> in <basic_block>");
                    }
                    parameters = child;
                }
                case "instructions" -> {
                    if (instructions != null) {
                        throw invalid(child, "duplicate <instructions> in <basic_block>");
                    }
                    instructions = child;
                }
                default -> throw invalid(child, "unexpected <" + child.name() + "> in <basic_block>");
            }
        }
        if (parameters == null || instructions == null) {
            throw invalid(element, "<basic_block> requires <parameters> and <instructions>");
        }
        checkAttributes(parameters);
        checkStructuralText(parameters);
        for (var parameter : parameters.children()) {
            if (!parameter.name().equals("parameter")) {
                throw invalid(parameter, "unexpected <" + parameter.name() + "> in block <parameters>");
            }
            checkDefinitionShape(parameter);
        }
        checkInstructionContent(instructions);
        return new BlockShape(element, parameters.children(), instructions);
    }

    private static void checkDefinitionShape(Element element) {
        checkAttributes(element, "id", "type", "ownership", "name");
        checkStructuralText(element);
        if (!element.children().isEmpty()) {
            throw invalid(element.children().getFirst(), "unexpected child of <" + element.name() + ">");
        }
        requireAttribute(element, "id");
        requireAttribute(element, "type");
    }

    static void read(BodyEditor editor, Shape shape, List<HirOwnership> entryOwnerships, String position) {
        new HirXmlBodyReader(editor).read(shape, entryOwnerships, position);
    }

    private void read(Shape shape, List<HirOwnership> entryOwnerships, String position) {
        final BlockId entry;
        try {
            readResults(shape.variables());
            entry = readBlocks(shape, entryOwnerships);
        } catch (InvalidHirModuleException e) {
            throw new InvalidHirModuleException(position + ": " + e.getMessage(), e);
        }
        editor.setEntryBlock(entry);
        for (var blockEntry : blocks.entrySet()) {
            readInstructions(blockEntry.getValue(), position + ", block '" + blockEntry.getKey() + "'");
        }
        for (var result : results.entrySet()) {
            if (!claimedResults.contains(result.getKey())) {
                throw invalid(result.getValue().element(),
                        position + ": orphan variable '" + result.getKey() + "' has no instruction result");
            }
        }
    }

    private void readResults(List<Element> variables) {
        for (var variable : variables) {
            var wireId = requireWireId(variable, "id");
            if (results.containsKey(wireId)) {
                throw invalid(variable, "duplicate variable ID '" + wireId + "'");
            }
            results.put(wireId, new Result(readDefinition(variable, wireId, readOwnership(variable)), variable));
        }
    }

    private BlockId readBlocks(Shape shape, List<HirOwnership> entryOwnerships) {
        var entryId = requireWireId(shape.basicBlocks(), "entry");
        if (shape.blocks().stream().noneMatch(block -> entryId.equals(block.element().attributes().get("id")))) {
            throw invalid(shape.basicBlocks(), "unknown entry block ID '" + entryId + "'");
        }
        for (var block : shape.blocks()) {
            readBlock(block, entryId, entryOwnerships);
        }
        return blocks.get(entryId).id();
    }

    private void readBlock(BlockShape shape, String entryId, List<HirOwnership> entryOwnerships) {
        var element = shape.element();
        var wireId = requireWireId(element, "id");
        if (blocks.containsKey(wireId)) {
            throw invalid(element, "duplicate block ID '" + wireId + "'");
        }
        var defs = new ArrayList<HirDef>(shape.parameters().size());
        for (var parameter : shape.parameters()) {
            var valueWireId = requireWireId(parameter, "id");
            if (results.containsKey(valueWireId)) {
                throw invalid(parameter, "block parameter '" + valueWireId + "' also appears in <variables>");
            }
            HirOwnership ownership;
            if (wireId.equals(entryId)) {
                checkAttributes(parameter, "id", "type", "name");
                if (defs.size() >= entryOwnerships.size()) {
                    throw invalid(parameter, "expected " + entryOwnerships.size() + " entry block parameters, got "
                            + shape.parameters().size());
                }
                ownership = entryOwnerships.get(defs.size());
            } else {
                ownership = readOwnership(parameter);
            }
            defs.add(readDefinition(parameter, valueWireId, ownership));
        }
        var name = element.attributes().get("name");
        var id = name == null ? editor.allocateBlock() : editor.allocateBlock(decodeFreeAttribute(element, "name", name));
        editor.addBlock(id, defs);
        blocks.put(wireId, new Block(id, shape.instructions()));
    }

    private HirDef readDefinition(Element element, String wireId, HirOwnership ownership) {
        if (values.containsKey(wireId)) {
            throw invalid(element, "duplicate value ID '" + wireId + "'");
        }
        var type = HirXmlTypeCodec.decodeDefinition(element.attributes().get("type"),
                HirXmlStructure.position(element) + " @type");
        var name = element.attributes().get("name");
        var id = name == null ? editor.allocateValue() : editor.allocateValue(decodeFreeAttribute(element, "name", name));
        values.put(wireId, id);
        return new HirDef(id, type, ownership);
    }

    private static void checkInstructionContent(Element instructions) {
        checkAttributes(instructions);
        if (!instructions.children().isEmpty()) {
            throw invalid(instructions.children().getFirst(), "<instructions> accepts only text or CDATA");
        }
        var unexpected = instructions.firstCommentOrProcessingInstruction();
        if (unexpected != null) {
            throw new InvalidHirModuleException("HIR XML " + unexpected
                    + ": <instructions> accepts only text or CDATA");
        }
    }

    private void readInstructions(Block block, String position) {
        var hasTerminator = false;
        var physicalLine = 0;
        var lines = block.instructions().text().lines().iterator();
        while (lines.hasNext()) {
            var line = lines.next();
            physicalLine++;
            var start = 0;
            while (start < line.length() && (line.charAt(start) == ' ' || line.charAt(start) == '\t')) {
                start++;
            }
            if (start == line.length()) {
                continue;
            }
            if (hasTerminator) {
                throw lineError(position, physicalLine, start + 1, "instruction after terminator");
            }
            HirInstruction<Hir> instruction;
            try {
                instruction = HirInstructionCodec.readLine(line, physicalLine, new Resolution(position, physicalLine));
            } catch (IllegalArgumentException e) {
                throw new InvalidHirModuleException(position + ", <instructions>: " + e.getMessage(), e);
            }
            if (instruction instanceof HirTerminator<Hir> terminator) {
                editor.setTerminator(block.id(), terminator);
                hasTerminator = true;
            } else {
                editor.appendInstruction(block.id(), instruction);
            }
        }
        if (!hasTerminator) {
            throw invalid(block.instructions(), position + ": missing terminator");
        }
    }

    private static String requireWireId(Element element, String attribute) {
        var wireId = element.attributes().get(attribute);
        if (!WIRE_ID.matcher(wireId).matches()) {
            throw invalid(element, "invalid wire ID '" + wireId + "' for attribute '" + attribute + "'");
        }
        return wireId;
    }

    private static InvalidHirModuleException lineError(String position, int line, int column, String message) {
        return new InvalidHirModuleException(position + ", <instructions> line " + line + ", column " + column
                + ": " + message);
    }

    /// @param variables   result declarations in document order
    /// @param basicBlocks container holding the entry attribute and XML location
    /// @param blocks      checked block shapes in document order
    record Shape(List<Element> variables, Element basicBlocks, List<BlockShape> blocks) {
    }

    /// @param element      block attributes and XML location
    /// @param parameters   block parameter declarations in document order
    /// @param instructions original XML instruction text and position
    private record BlockShape(Element element, List<Element> parameters, Element instructions) {
    }

    /// @param id           allocated identity of the block
    /// @param instructions original XML instruction text and position
    private record Block(BlockId id, Element instructions) {
    }

    /// @param definition the value identity and declared result type
    /// @param element    the variable declaration used for orphan diagnostics
    private record Result(HirDef definition, Element element) {
    }

    private final class Resolution implements IdResolution {
        private final String position;
        private final int line;

        private Resolution(String position, int line) {
            this.position = position;
            this.line = line;
        }

        @Override
        public HirDef requireResult(String rawId, int column) {
            var result = results.get(rawId);
            if (result == null) {
                var message = values.containsKey(rawId)
                        ? "result ID '" + rawId + "' is already a block parameter"
                        : "missing <variable> for result ID '" + rawId + "'";
                throw lineError(position, line, column, message);
            }
            if (!claimedResults.add(rawId)) {
                throw lineError(position, line, column, "duplicate instruction result ID '" + rawId + "'");
            }
            return result.definition();
        }

        @Override
        public ValueId requireValue(String rawId, int column, String role) {
            var id = values.get(rawId);
            if (id == null) {
                throw lineError(position, line, column, "unknown value ID '" + rawId + "' in " + role);
            }
            return id;
        }

        @Override
        public BlockId requireBlock(String rawId, int column, String role) {
            var block = blocks.get(rawId);
            if (block == null) {
                throw lineError(position, line, column, "unknown target block ID '" + rawId + "' in " + role);
            }
            return block.id();
        }
    }
}
