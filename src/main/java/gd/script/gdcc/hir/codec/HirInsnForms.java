package gd.script.gdcc.hir.codec;

import gd.script.gdcc.enums.GdInstruction;
import gd.script.gdcc.hir.codec.HirInstructionCodec.IdProjection;
import gd.script.gdcc.hir.codec.HirInstructionCodec.IdResolution;
import gd.script.gdcc.hir.codec.HirLineCursor.Kind;
import gd.script.gdcc.hir.codec.HirLineCursor.Token;
import gd.script.gdcc.insn.HirDef;
import gd.script.gdcc.insn.HirInstruction;
import gd.script.gdcc.insn.Phase.Hir;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Collections;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.Function;

/// Defines the result and ordered field shapes shared by the HIR instruction wire format.
final class HirInsnForms {
    private HirInsnForms() {
    }

    enum ResultRule {
        REQUIRED,
        OPTIONAL,
        NONE
    }

    interface FieldCodec<T> {
        void write(T value, HirLineWriter line, IdProjection ids);

        T read(HirLineCursor cursor, IdResolution ids);
    }

    interface Factory0<I> {
        I create(@Nullable HirDef result);
    }

    interface Factory1<I, A> {
        I create(@Nullable HirDef result, A a);
    }

    interface Factory2<I, A, B> {
        I create(@Nullable HirDef result, A a, B b);
    }

    interface Factory3<I, A, B, C> {
        I create(@Nullable HirDef result, A a, B b, C c);
    }

    /// @param <I>   concrete instruction type
    /// @param <T>   field value type
    /// @param codec wire shape for this field
    /// @param get   reads the field from the instruction without interpreting it
    record Field<I, T>(FieldCodec<T> codec, Function<@NotNull I, T> get) {
        void write(@NotNull I instruction, HirLineWriter line, IdProjection ids) {
            codec.write(get.apply(instruction), line, ids);
        }
    }

    interface Payload<I> {
        void write(@NotNull I instruction, HirLineWriter line, IdProjection ids);

        I read(@Nullable Token result, HirLineCursor cursor, IdResolution ids);
    }

    static <I, T> Field<I, T> field(FieldCodec<T> codec, Function<@NotNull I, T> get) {
        return new Field<>(codec, get);
    }

    static <I> Payload<I> fields(Factory0<I> factory) {
        return payload((_, _, _) -> {}, (result, cursor, ids) ->
                finishFields(result, cursor, ids, factory));
    }

    static <I, A> Payload<I> fields(Field<I, A> a, Factory1<I, A> factory) {
        return payload(a::write, (result, cursor, ids) -> {
            var first = a.codec().read(cursor, ids);
            return finishFields(result, cursor, ids, definition -> factory.create(definition, first));
        });
    }

    static <I, A, B> Payload<I> fields(Field<I, A> a, Field<I, B> b, Factory2<I, A, B> factory) {
        return payload((instruction, line, ids) -> {
            a.write(instruction, line, ids);
            b.write(instruction, line, ids);
        }, (result, cursor, ids) -> {
            var first = a.codec().read(cursor, ids);
            var second = b.codec().read(cursor, ids);
            return finishFields(result, cursor, ids, definition -> factory.create(definition, first, second));
        });
    }

    static <I, A, B, C> Payload<I> fields(Field<I, A> a, Field<I, B> b, Field<I, C> c,
                                          Factory3<I, A, B, C> factory) {
        return fields(a, b, c, null, factory);
    }

    static <I, A, B, C> Payload<I> fields(Field<I, A> a, Field<I, B> b, Field<I, C> c,
                                          @Nullable BiConsumer<A, B> checkFirstTwo,
                                          Factory3<I, A, B, C> factory) {
        return payload((instruction, line, ids) -> {
            a.write(instruction, line, ids);
            b.write(instruction, line, ids);
            c.write(instruction, line, ids);
        }, (result, cursor, ids) -> {
            var first = a.codec().read(cursor, ids);
            var secondColumn = checkFirstTwo == null ? -1 : cursor.peek().column();
            var second = b.codec().read(cursor, ids);
            if (checkFirstTwo != null) {
                try {
                    checkFirstTwo.accept(first, second);
                } catch (IllegalArgumentException ex) {
                    throw cursor.error(secondColumn, ex.getMessage());
                }
            }
            var third = c.codec().read(cursor, ids);
            return finishFields(result, cursor, ids, definition -> factory.create(definition, first, second, third));
        });
    }

    private interface PayloadWriter<I> {
        void write(@NotNull I instruction, HirLineWriter line, IdProjection ids);
    }

    private interface PayloadReader<I> {
        I read(@Nullable Token result, HirLineCursor cursor, IdResolution ids);
    }

    private static <I> Payload<I> payload(PayloadWriter<I> writer, PayloadReader<I> reader) {
        return new Payload<>() {
            @Override
            public void write(@NotNull I instruction, HirLineWriter line, IdProjection ids) {
                writer.write(instruction, line, ids);
            }

            @Override
            public I read(@Nullable Token result, HirLineCursor cursor, IdResolution ids) {
                return reader.read(result, cursor, ids);
            }
        };
    }

    private static <I> I finishFields(@Nullable Token result, HirLineCursor cursor, IdResolution ids,
                                      Factory0<I> factory) {
        var semicolon = cursor.take();
        if (semicolon.kind() != Kind.SEMICOLON) {
            throw cursor.error(semicolon.column(), "Expected ';' after the instruction fields");
        }
        var end = cursor.peek();
        if (end.kind() != Kind.END) {
            throw cursor.error(end.column(), "Unexpected text after ';'");
        }
        var definition = result == null ? null : ids.requireResult(result.text(), result.column());
        try {
            return factory.create(definition);
        } catch (IllegalArgumentException ex) {
            throw cursor.error(semicolon.column(), ex.getMessage());
        }
    }

    /// @param <I>        the concrete phase-qualified instruction
    /// @param opcode     canonical opcode identity
    /// @param resultRule presence of the SSA definition prefix
    /// @param narrow     checks the concrete instruction shape before projecting fields
    /// @param payload    fields in wire order, excluding the result
    record Row<I extends HirInstruction<Hir>>(
            GdInstruction opcode, ResultRule resultRule,
            Function<HirInstruction<Hir>, @Nullable I> narrow, Payload<I> payload
    ) {
        String writeLine(HirInstruction<Hir> instruction, IdProjection ids) {
            var mnemonic = opcode.opcode();
            var actual = narrow.apply(instruction);
            if (actual == null) {
                throw new IllegalArgumentException("Instruction does not match its HIR form '" + mnemonic + "'");
            }
            var line = new HirLineWriter();
            switch (actual.result()) {
                case null -> {
                    if (resultRule == ResultRule.REQUIRED) {
                        throw new IllegalArgumentException("'" + mnemonic + "' requires a result");
                    }
                }
                case HirDef(var id, _) -> {
                    if (resultRule == ResultRule.NONE) {
                        throw new IllegalArgumentException("'" + mnemonic + "' must not have a result");
                    }
                    line.result(ids.valueId(id));
                }
            }
            line.opcode(mnemonic);
            payload.write(actual, line, ids);
            return line.finish();
        }

        HirInstruction<Hir> readLine(@Nullable Token resultToken, Token mnemonic,
                                     HirLineCursor cursor, IdResolution ids) {
            if (resultToken == null && resultRule == ResultRule.REQUIRED) {
                throw cursor.error(mnemonic.column(), "'" + mnemonic.text() + "' requires a result");
            }
            if (resultToken != null && resultRule == ResultRule.NONE) {
                throw cursor.error(resultToken.column(), "'" + mnemonic.text() + "' must not have a result");
            }
            return payload.read(resultToken, cursor, ids);
        }
    }

    /// @param byOpcode   writer lookup by shared opcode identity
    /// @param byMnemonic reader lookup of the same rows by canonical wire name
    record Registry(Map<GdInstruction, Row<?>> byOpcode, Map<String, Row<?>> byMnemonic) {
    }

    static final class Builder {
        private final EnumMap<GdInstruction, Row<?>> rows = new EnumMap<>(GdInstruction.class);
        private final Map<String, Row<?>> mnemonics = new HashMap<>();

        <I extends HirInstruction<Hir>> void add(
                GdInstruction opcode, ResultRule resultRule,
                Function<HirInstruction<Hir>, @Nullable I> narrow, Payload<I> payload) {
            if (rows.containsKey(opcode) || mnemonics.containsKey(opcode.opcode())) {
                throw new IllegalStateException("Duplicate HIR instruction form '" + opcode.opcode() + "'");
            }
            var row = new Row<>(opcode, resultRule, narrow, payload);
            rows.put(opcode, row);
            mnemonics.put(opcode.opcode(), row);
        }

        Registry build() {
            return new Registry(Collections.unmodifiableMap(new EnumMap<>(rows)), Map.copyOf(mnemonics));
        }
    }
}
