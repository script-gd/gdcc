package gd.script.gdcc.lir.parser;

import gd.script.gdcc.insn.LirInstruction;
import gd.script.gdcc.insn.Phase.Lir;
import org.jetbrains.annotations.NotNull;

import java.io.IOException;
import java.io.Writer;
import java.util.List;

/// Interface for serializing LIR block instructions.
public interface LirBlockInsnSerializer {
    void serialize(@NotNull List<LirInstruction<Lir>> insnList, @NotNull Writer writer) throws IOException;
}
