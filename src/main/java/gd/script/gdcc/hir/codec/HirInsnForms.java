package gd.script.gdcc.hir.codec;

import gd.script.gdcc.hir.codec.HirInstructionCodec.IdProjection;
import gd.script.gdcc.hir.codec.HirInstructionCodec.IdResolution;
import gd.script.gdcc.hir.codec.HirLineCursor.Kind;
import gd.script.gdcc.hir.codec.HirLineCursor.Token;
import gd.script.gdcc.insn.HirDef;
import gd.script.gdcc.insn.HirInstruction;
import gd.script.gdcc.insn.Opcode;
import gd.script.gdcc.insn.Phase.Hir;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;
import java.util.function.Function;

/// Defines the result and ordered field shapes shared by the HIR instruction wire format.
final class HirInsnForms {
    private HirInsnForms() {
    }

    enum ResultRule {
        REQUIRED(1, 1),
        OPTIONAL(0, 1),
        NONE(0, 0),
        CALL(1, 2),
        PAIR(2, 2);

        private final int minimum;
        private final int maximum;

        ResultRule(int minimum, int maximum) {
            this.minimum = minimum;
            this.maximum = maximum;
        }

        private @Nullable String error(String mnemonic, int count) {
            if (this == PAIR && count != 2) {
                return "'" + mnemonic + "' requires exactly two results";
            }
            if (count < minimum) {
                return "'" + mnemonic + "' requires a result";
            }
            if (count > maximum) {
                return switch (maximum) {
                    case 0 -> "'" + mnemonic + "' must not have a result";
                    case 1 -> "'" + mnemonic + "' accepts at most one result";
                    default -> "'" + mnemonic + "' accepts at most " + maximum + " results";
                };
            }
            return null;
        }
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

    interface Factory4<I, A, B, C, D> {
        I create(@Nullable HirDef result, A a, B b, C c, D d);
    }

    interface ResultsFactory3<I, A, B, C> {
        I create(List<HirDef> results, A a, B b, C c);
    }

    private interface ResultsFactory<I> {
        I create(List<HirDef> results);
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

        I read(List<Token> results, HirLineCursor cursor, IdResolution ids);
    }

    static <I, T> Field<I, T> field(FieldCodec<T> codec, Function<@NotNull I, T> get) {
        return new Field<>(codec, get);
    }

    static <I> Payload<I> fields(Factory0<I> factory) {
        return payload((_, _, _) -> {
        }, (result, cursor, ids) ->
                finishFields(result, cursor, ids, definitions -> factory.create(singleResult(definitions))));
    }

    static <I, A> Payload<I> fields(Field<I, A> a, Factory1<I, A> factory) {
        return fieldsWithResults(a, (definitions, first) -> factory.create(singleResult(definitions), first));
    }

    static <I, A> Payload<I> fieldsWithResults(Field<I, A> a, BiFunction<List<HirDef>, A, I> factory) {
        return payload(a::write, (result, cursor, ids) -> {
            var column = cursor.peek().column();
            var first = a.codec().read(cursor, ids);
            return finishFields(result, cursor, ids, column, definitions -> factory.apply(definitions, first));
        });
    }

    static <I, A, B> Payload<I> fields(Field<I, A> a, Field<I, B> b, Factory2<I, A, B> factory) {
        return payload((instruction, line, ids) -> {
            a.write(instruction, line, ids);
            b.write(instruction, line, ids);
        }, (result, cursor, ids) -> {
            var first = a.codec().read(cursor, ids);
            var second = b.codec().read(cursor, ids);
            return finishFields(result, cursor, ids,
                    definitions -> factory.create(singleResult(definitions), first, second));
        });
    }

    static <I, A, B, C> Payload<I> fields(Field<I, A> a, Field<I, B> b, Field<I, C> c,
                                          Factory3<I, A, B, C> factory) {
        return fields(a, b, c, null, factory);
    }

    static <I, A, B, C> Payload<I> fields(Field<I, A> a, Field<I, B> b, Field<I, C> c,
                                          @Nullable BiConsumer<A, B> checkFirstTwo,
                                          Factory3<I, A, B, C> factory) {
        return fieldsWithResults(a, b, c, checkFirstTwo,
                (definitions, first, second, third) -> factory.create(singleResult(definitions), first, second, third));
    }

    static <I, A, B, C> Payload<I> fieldsWithResults(Field<I, A> a, Field<I, B> b, Field<I, C> c,
                                                     ResultsFactory3<I, A, B, C> factory) {
        return fieldsWithResults(a, b, c, null, factory);
    }

    private static <I, A, B, C> Payload<I> fieldsWithResults(Field<I, A> a, Field<I, B> b, Field<I, C> c,
                                                             @Nullable BiConsumer<A, B> checkFirstTwo,
                                                             ResultsFactory3<I, A, B, C> factory) {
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
            return finishFields(result, cursor, ids, definitions -> factory.create(definitions, first, second, third));
        });
    }

    static <I, A, B, C, D> Payload<I> fields(Field<I, A> a, Field<I, B> b, Field<I, C> c, Field<I, D> d,
                                             Factory4<I, A, B, C, D> factory) {
        return payload((instruction, line, ids) -> {
            a.write(instruction, line, ids);
            b.write(instruction, line, ids);
            c.write(instruction, line, ids);
            d.write(instruction, line, ids);
        }, (result, cursor, ids) -> {
            var first = a.codec().read(cursor, ids);
            var second = b.codec().read(cursor, ids);
            var third = c.codec().read(cursor, ids);
            var fourth = d.codec().read(cursor, ids);
            return finishFields(result, cursor, ids,
                    definitions -> factory.create(singleResult(definitions), first, second, third, fourth));
        });
    }

    private interface PayloadWriter<I> {
        void write(@NotNull I instruction, HirLineWriter line, IdProjection ids);
    }

    private interface PayloadReader<I> {
        I read(List<Token> results, HirLineCursor cursor, IdResolution ids);
    }

    private static <I> Payload<I> payload(PayloadWriter<I> writer, PayloadReader<I> reader) {
        return new Payload<>() {
            @Override
            public void write(@NotNull I instruction, HirLineWriter line, IdProjection ids) {
                writer.write(instruction, line, ids);
            }

            @Override
            public I read(List<Token> results, HirLineCursor cursor, IdResolution ids) {
                return reader.read(results, cursor, ids);
            }
        };
    }

    private static <I> I finishFields(List<Token> results, HirLineCursor cursor, IdResolution ids,
                                      ResultsFactory<I> factory) {
        return finishFields(results, cursor, ids, cursor.peek().column(), factory);
    }

    private static <I> I finishFields(List<Token> results, HirLineCursor cursor, IdResolution ids,
                                      int errorColumn, ResultsFactory<I> factory) {
        var semicolon = cursor.take();
        if (semicolon.kind() != Kind.SEMICOLON) {
            throw cursor.error(semicolon.column(), "Expected ';' after the instruction fields");
        }
        var end = cursor.peek();
        if (end.kind() != Kind.END) {
            throw cursor.error(end.column(), "Unexpected text after ';'");
        }
        var definitions = results.stream().map(result -> ids.requireResult(result.text(), result.column())).toList();
        try {
            return factory.create(definitions);
        } catch (IllegalArgumentException ex) {
            throw cursor.error(errorColumn, ex.getMessage());
        }
    }

    private static @Nullable HirDef singleResult(List<HirDef> definitions) {
        if (definitions.size() > 1) {
            throw new IllegalArgumentException("Expected at most one result");
        }
        return definitions.isEmpty() ? null : definitions.getFirst();
    }

    /// @param <I>        the concrete phase-qualified instruction
    /// @param opcode     canonical opcode identity
    /// @param resultRule presence of the SSA definition prefix
    /// @param narrow     checks the concrete instruction shape before projecting fields
    /// @param payload    fields in wire order, excluding the result
    record Row<I extends HirInstruction<Hir>>(
            Opcode opcode, ResultRule resultRule,
            Function<HirInstruction<Hir>, @Nullable I> narrow, Payload<I> payload
    ) {
        String writeLine(HirInstruction<Hir> instruction, IdProjection ids) {
            var mnemonic = opcode.opcodeName();
            var actual = narrow.apply(instruction);
            if (actual == null) {
                throw new IllegalArgumentException("Instruction does not match its HIR form '" + mnemonic + "'");
            }
            var line = new HirLineWriter();
            var results = actual.results();
            var resultError = resultRule.error(mnemonic, results.size());
            if (resultError != null) {
                throw new IllegalArgumentException(resultError);
            }
            line.results(results.stream().map(result -> ids.valueId(((HirDef) result).id())).toList());
            line.opcode(mnemonic);
            payload.write(actual, line, ids);
            return line.finish();
        }

        HirInstruction<Hir> readLine(List<Token> results, Token mnemonic,
                                     HirLineCursor cursor, IdResolution ids) {
            var resultError = resultRule.error(mnemonic.text(), results.size());
            if (resultError != null) {
                var column = results.size() > resultRule.maximum
                        ? results.get(resultRule.maximum).column()
                        : mnemonic.column();
                throw cursor.error(column, resultError);
            }
            return payload.read(results, cursor, ids);
        }
    }

    /// @param byOpcode   writer lookup by opcode identity
    /// @param byMnemonic reader lookup of the same rows by canonical wire name
    record Registry(Map<Opcode, Row<?>> byOpcode, Map<String, Row<?>> byMnemonic) {
    }

    static final class Builder {
        private final Map<Opcode, Row<?>> rows = new HashMap<>();
        private final Map<String, Row<?>> mnemonics = new HashMap<>();

        <I extends HirInstruction<Hir>> void add(
                Opcode opcode, ResultRule resultRule,
                Function<HirInstruction<Hir>, @Nullable I> narrow, Payload<I> payload) {
            if (rows.containsKey(opcode) || mnemonics.containsKey(opcode.opcodeName())) {
                throw new IllegalStateException("Duplicate HIR instruction form '" + opcode.opcodeName() + "'");
            }
            var row = new Row<>(opcode, resultRule, narrow, payload);
            rows.put(opcode, row);
            mnemonics.put(opcode.opcodeName(), row);
        }

        Registry build() {
            return new Registry(Map.copyOf(rows), Map.copyOf(mnemonics));
        }
    }
}
