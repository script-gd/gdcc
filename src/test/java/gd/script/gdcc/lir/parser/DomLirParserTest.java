package gd.script.gdcc.lir.parser;

import gd.script.gdcc.gdextension.ExtensionApiLoader;
import gd.script.gdcc.exception.LirInsnParsingException;
import gd.script.gdcc.insn.AwaitInsn;
import gd.script.gdcc.insn.LirSlot;
import gd.script.gdcc.type.GdArrayType;
import gd.script.gdcc.type.GdDictionaryType;
import gd.script.gdcc.type.GdccCoroStateType;
import gd.script.gdcc.type.GdccForArrayIterType;
import gd.script.gdcc.type.GdccForDictionaryIterType;
import gd.script.gdcc.type.GdccForFloatIterType;
import gd.script.gdcc.type.GdccForPackedArrayIterType;
import gd.script.gdcc.type.GdccForRangeIterType;
import gd.script.gdcc.type.GdccForStringIterType;
import gd.script.gdcc.type.GdccForVariantIterType;
import gd.script.gdcc.type.GdObjectType;
import gd.script.gdcc.type.GdStringType;
import gd.script.gdcc.lir.LirModule;
import gd.script.gdcc.scope.ClassRegistry;
import org.junit.jupiter.api.Test;

import java.io.StringReader;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import static org.junit.jupiter.api.Assertions.*;

public class DomLirParserTest {
    /// Class-level annotations must only come from direct children of `<class_def>`: property and
    /// function annotations nested deeper in the element must not pollute the class map.
    @Test
    public void parse_classAnnotationsOnlyReadDirectChildren() throws Exception {
        var xml = """
                <ir>
                  <class_def name="Tooly" super="Node" is_abstract="false" is_tool="true">
                    <annotation key="tool" value=""/>
                    <annotation key="icon" value="res://hero.svg"/>
                    <signals/>
                    <properties>
                      <property name="hp" type="int" is_static="false">
                        <annotation key="export" value=""/>
                        <annotation key="icon" value="res://property.svg"/>
                        <annotation key="export_range" value="0,20,0.5"/>
                      </property>
                    </properties>
                    <functions>
                      <function name="_init" is_static="false" is_abstract="false" is_lambda="false" is_vararg="false" is_hidden="false" is_coroutine="false">
                        <annotation key="rpc" value="authority"/>
                      </function>
                    </functions>
                  </class_def>
                </ir>
                """;

        var parser = new DomLirParser(new ClassRegistry(ExtensionApiLoader.loadDefault()));
        var mod = parser.parse(new StringReader(xml));
        var cls = mod.getClassDefs().getFirst();

        assertTrue(cls.isTool());
        assertEquals(Map.of("tool", "", "icon", "res://hero.svg"), cls.getAnnotations());

        var property = cls.getProperties().getFirst();
        assertEquals("", property.getAnnotations().get("export"));
        assertEquals("res://property.svg", property.getAnnotations().get("icon"));
        assertEquals("0,20,0.5", property.getAnnotations().get("export_range"));

        assertEquals("authority", cls.getFunctions().getFirst().getAnnotations().get("rpc"));
    }

    /// A `<meta>` with a blank `source_identity_key` carries no identity: parses as null meta so
    /// the backend's keyless-lambda fail-fast still fires downstream.
    @Test
    public void parse_metaElementWithBlankSourceIdentityKeyYieldsNullMeta() throws Exception {
        var xml = """
                <ir>
                  <class_def name="C" super="Object" is_abstract="false" is_tool="false">
                    <functions>
                      <function name="_lambda_0" is_static="true" is_abstract="false" is_lambda="true" is_vararg="false" is_hidden="true" is_coroutine="false">
                        <meta source_identity_key="  " call_site_context="return"/>
                      </function>
                    </functions>
                  </class_def>
                </ir>
                """;

        var parser = new DomLirParser(new ClassRegistry(ExtensionApiLoader.loadDefault()));
        var mod = parser.parse(new StringReader(xml));

        assertNull(mod.getClassDefs().getFirst().getFunctions().getFirst().getLambdaMeta());
    }

    /// Only DIRECT `<meta>` children of `<function>` carry identity: a `<meta>` nested deeper
    /// (malformed fixture) must not be misattributed as the function's lambda identity.
    @Test
    public void parse_nestedMetaElementInsideVariablesIsNotMisattributed() throws Exception {
        var xml = """
                <ir>
                  <class_def name="C" super="Object" is_abstract="false" is_tool="false">
                    <functions>
                      <function name="run" is_static="false" is_abstract="false" is_lambda="false" is_vararg="false" is_hidden="false" is_coroutine="false">
                        <variables>
                          <meta source_identity_key="C::run#0"/>
                        </variables>
                      </function>
                    </functions>
                  </class_def>
                </ir>
                """;

        var parser = new DomLirParser(new ClassRegistry(ExtensionApiLoader.loadDefault()));
        var mod = parser.parse(new StringReader(xml));

        assertNull(mod.getClassDefs().getFirst().getFunctions().getFirst().getLambdaMeta());
    }

    /// Duplicate `<meta>` children are ambiguous identity; fail fast instead of silently taking
    /// the first one.
    @Test
    public void parse_multipleMetaChildrenFailFast() throws Exception {
        var xml = """
                <ir>
                  <class_def name="C" super="Object" is_abstract="false" is_tool="false">
                    <functions>
                      <function name="_lambda_0" is_static="true" is_abstract="false" is_lambda="true" is_vararg="false" is_hidden="true" is_coroutine="false">
                        <meta source_identity_key="C::run#0"/>
                        <meta source_identity_key="C::run#1"/>
                      </function>
                    </functions>
                  </class_def>
                </ir>
                """;

        var parser = new DomLirParser(new ClassRegistry(ExtensionApiLoader.loadDefault()));
        var ex = assertThrows(IllegalArgumentException.class, () -> parser.parse(new StringReader(xml)));
        assertTrue(ex.getMessage().contains("multiple <meta>"), ex.getMessage());
    }

    @Test
    public void parse_basicBlockInstructionsFromXml() throws Exception {
        var xml = """
                <ir>
                  <class_def name="C" super="Object" is_abstract="false" is_tool="false">
                    <functions>
                      <function name="_init" is_static="false" is_abstract="false" is_lambda="false" is_vararg="false" is_hidden="false">
                        <parameters/>
                        <captures/>
                        <return_type type="void"/>
                        <variables>
                          <variable id="0" type="int"/>
                        </variables>
                        <basic_blocks entry="entry">
                          <basic_block id="entry">
                            $0 = literal_string "Hello";
                            call_global "print" $0;
                          </basic_block>
                        </basic_blocks>
                      </function>
                    </functions>
                  </class_def>
                </ir>
                """;

        var parser = new DomLirParser(new ClassRegistry(ExtensionApiLoader.loadDefault()));
        LirModule mod = parser.parse(new StringReader(xml));
        assertNotNull(mod);
        assertEquals(1, mod.getClassDefs().size());
        var cls = mod.getClassDefs().getFirst();
        assertEquals(1, cls.getFunctions().size());
        var fn = cls.getFunctions().getFirst();
        assertEquals(1, fn.getBasicBlockCount());
        var bb = fn.getBasicBlock("entry");
        System.out.println(bb);
        assertNotNull(bb);
        assertEquals(2, bb.getInstructionCount());
    }

    @Test
    public void parse_rejectsInstructionAfterTerminatorWithinBasicBlock() throws Exception {
        var xml = """
                <ir>
                  <class_def name="C" super="Object" is_abstract="false" is_tool="false">
                    <functions>
                      <function name="_init" is_static="false" is_abstract="false" is_lambda="false" is_vararg="false" is_hidden="false">
                        <parameters/>
                        <captures/>
                        <return_type type="void"/>
                        <variables>
                          <variable id="0" type="String"/>
                        </variables>
                        <basic_blocks entry="entry">
                          <basic_block id="entry">
                            return;
                            $0 = literal_string "unexpected";
                          </basic_block>
                        </basic_blocks>
                      </function>
                    </functions>
                  </class_def>
                </ir>
                """;

        var parser = new DomLirParser(new ClassRegistry(ExtensionApiLoader.loadDefault()));
        var exception = assertThrows(IllegalStateException.class, () -> parser.parse(new StringReader(xml)));

        assertTrue(exception.getMessage().contains("terminator"), exception.getMessage());
    }

    @Test
    public void parse_preservesContainerShapeForUnknownLeafObjectTypes() throws Exception {
        var xml = """
                <ir>
                  <class_def name="C" super="Object" is_abstract="false" is_tool="false">
                    <functions>
                      <function name="_init" is_static="false" is_abstract="false" is_lambda="false" is_vararg="false" is_hidden="false">
                        <parameters/>
                        <captures/>
                        <return_type type="void"/>
                        <variables>
                          <variable id="0" type="Array[FutureItem]"/>
                          <variable id="1" type="Dictionary[String, FutureItem]"/>
                        </variables>
                        <basic_blocks entry="entry">
                          <basic_block id="entry">
                          </basic_block>
                        </basic_blocks>
                      </function>
                    </functions>
                  </class_def>
                </ir>
                """;

        var parser = new DomLirParser(new ClassRegistry(ExtensionApiLoader.loadDefault()));
        var mod = parser.parse(new StringReader(xml));
        var fn = mod.getClassDefs().getFirst().getFunctions().getFirst();

        var arrayType = assertInstanceOf(GdArrayType.class, fn.getVariableById("0").type());
        assertEquals(new GdObjectType("FutureItem"), arrayType.getValueType());

        var dictionaryType = assertInstanceOf(GdDictionaryType.class, fn.getVariableById("1").type());
        assertEquals(GdStringType.STRING, dictionaryType.getKeyType());
        assertEquals(new GdObjectType("FutureItem"), dictionaryType.getValueType());
    }

    @Test
    public void parse_preservesBareUnknownObjectTypesThroughRegistryCompatibilityLookup() throws Exception {
        var xml = """
                <ir>
                  <class_def name="C" super="Object" is_abstract="false" is_tool="false">
                    <functions>
                      <function name="_init" is_static="false" is_abstract="false" is_lambda="false" is_vararg="false" is_hidden="false">
                        <parameters/>
                        <captures/>
                        <return_type type="void"/>
                        <variables>
                          <variable id="0" type="FutureEnemy"/>
                        </variables>
                        <basic_blocks entry="entry">
                          <basic_block id="entry">
                          </basic_block>
                        </basic_blocks>
                      </function>
                    </functions>
                  </class_def>
                </ir>
                """;

        var parser = new DomLirParser(new ClassRegistry(ExtensionApiLoader.loadDefault()));
        var mod = parser.parse(new StringReader(xml));
        var fn = mod.getClassDefs().getFirst().getFunctions().getFirst();

        assertEquals(new GdObjectType("FutureEnemy"), fn.getVariableById("0").type());
    }

    @Test
    public void parse_rejectsInvalidContainerLeafIdentifierInsteadOfGuessingWholeType() throws Exception {
        var xml = """
                <ir>
                  <class_def name="C" super="Object" is_abstract="false" is_tool="false">
                    <functions>
                      <function name="_init" is_static="false" is_abstract="false" is_lambda="false" is_vararg="false" is_hidden="false">
                        <parameters/>
                        <captures/>
                        <return_type type="void"/>
                        <variables>
                          <variable id="0" type="Array[bad-name]"/>
                        </variables>
                        <basic_blocks entry="entry">
                          <basic_block id="entry">
                          </basic_block>
                        </basic_blocks>
                      </function>
                    </functions>
                  </class_def>
                </ir>
                """;

        var parser = new DomLirParser(new ClassRegistry(ExtensionApiLoader.loadDefault()));
        var ex = assertThrows(IllegalArgumentException.class, () -> parser.parse(new StringReader(xml)));

        assertTrue(ex.getMessage().contains("Array[bad-name]"), ex.getMessage());
    }

    @Test
    public void parse_preservesCanonicalSuperclassAttribute() throws Exception {
        var xml = """
                <ir>
                  <class_def name="Outer__sub__Leaf" super="Outer__sub__Shared" is_abstract="false" is_tool="false">
                    <functions/>
                  </class_def>
                </ir>
                """;

        var parser = new DomLirParser(new ClassRegistry(ExtensionApiLoader.loadDefault()));
        var mod = parser.parse(new StringReader(xml));
        var cls = mod.getClassDefs().getFirst();

        // Parser should round-trip canonical inner names as opaque class identity, not normalize them back to legacy '$'.
        assertEquals("Outer__sub__Leaf", cls.getName());
        assertEquals("Outer__sub__Shared", cls.getSuperName());
    }

    @Test
    public void parse_preservesMappedTopLevelCanonicalClassIdentity() throws Exception {
        var xml = """
                <ir>
                  <class_def name="RuntimeOuter" super="RuntimeBase" is_abstract="false" is_tool="false">
                    <functions/>
                  </class_def>
                </ir>
                """;

        var parser = new DomLirParser(new ClassRegistry(ExtensionApiLoader.loadDefault()));
        var mod = parser.parse(new StringReader(xml));
        var cls = mod.getClassDefs().getFirst();

        assertEquals("RuntimeOuter", cls.getName());
        assertEquals("RuntimeBase", cls.getSuperName());
        assertNotEquals("MappedOuter", cls.getName());
        assertNotEquals("BaseBySource", cls.getSuperName());
    }

    @Test
    public void parse_allowsCompilerOnlyTypeOnlyOnFunctionVariables() throws Exception {
        var xml = """
                <ir>
                  <class_def name="C" super="Object" is_abstract="false" is_tool="false">
                    <functions>
                      <function name="_init" is_static="false" is_abstract="false" is_lambda="false" is_vararg="false" is_hidden="false">
                        <parameters/>
                        <captures/>
                        <return_type type="void"/>
                          <variables>
                            <variable id="range_iter" type="compiler::GdccForRangeIter"/>
                            <variable id="string_iter" type="compiler::GdccForStringIter"/>
                            <variable id="array_iter" type="compiler::GdccForArrayIter"/>
                            <variable id="dictionary_iter" type="compiler::GdccForDictionaryIter"/>
                            <variable id="variant_iter" type="compiler::GdccForVariantIter"/>
                            <variable id="packed_array_iter" type="compiler::GdccForPackedInt32ArrayIter"/>
                            <variable id="float_iter" type="compiler::GdccForFloatIter"/>
                          </variables>
                        <basic_blocks entry="entry">
                          <basic_block id="entry">
                            return;
                          </basic_block>
                        </basic_blocks>
                      </function>
                    </functions>
                  </class_def>
                </ir>
                """;

        var parser = new DomLirParser(new ClassRegistry(ExtensionApiLoader.loadDefault()));
        var mod = parser.parse(new StringReader(xml));
        var fn = mod.getClassDefs().getFirst().getFunctions().getFirst();

        assertAll(
                () -> assertEquals(GdccForRangeIterType.FOR_RANGE_ITER,
                        Objects.requireNonNull(fn.getVariableById("range_iter")).type()),
                () -> assertEquals(GdccForStringIterType.FOR_STRING_ITER,
                        Objects.requireNonNull(fn.getVariableById("string_iter")).type()),
                () -> assertEquals(GdccForArrayIterType.FOR_ARRAY_ITER,
                        Objects.requireNonNull(fn.getVariableById("array_iter")).type()),
                () -> assertEquals(GdccForDictionaryIterType.FOR_DICTIONARY_ITER,
                        Objects.requireNonNull(fn.getVariableById("dictionary_iter")).type()),
                () -> assertEquals(GdccForVariantIterType.FOR_VARIANT_ITER,
                        Objects.requireNonNull(fn.getVariableById("variant_iter")).type()),
                () -> assertEquals(GdccForPackedArrayIterType.FOR_PACKED_INT32_ARRAY_ITER,
                        Objects.requireNonNull(fn.getVariableById("packed_array_iter")).type()),
                () -> assertEquals(GdccForFloatIterType.FOR_FLOAT_ITER,
                        Objects.requireNonNull(fn.getVariableById("float_iter")).type())
        );
    }

    @Test
    public void parse_rejectsCompilerOnlyTypeOnPublicAbiAndLambdaCaptureSurfaces() throws Exception {
        var surfaces = Map.of(
                "signal parameter", """
                        <ir>
                          <class_def name="C" super="Object" is_abstract="false" is_tool="false">
                            <signals>
                              <signal name="changed">
                                <parameter name="iter" type="compiler::GdccForRangeIter"/>
                              </signal>
                            </signals>
                            <functions/>
                          </class_def>
                        </ir>
                        """,
                "property", """
                        <ir>
                          <class_def name="C" super="Object" is_abstract="false" is_tool="false">
                            <properties>
                              <property name="iter" type="compiler::GdccForRangeIter" is_static="false"/>
                            </properties>
                            <functions/>
                          </class_def>
                        </ir>
                        """,
                "function parameter", """
                        <ir>
                          <class_def name="C" super="Object" is_abstract="false" is_tool="false">
                            <functions>
                              <function name="step" is_static="false" is_abstract="false" is_lambda="false" is_vararg="false" is_hidden="false">
                                <parameters>
                                  <parameter name="iter" type="compiler::GdccForRangeIter"/>
                                </parameters>
                                <captures/>
                                <return_type type="void"/>
                                <variables/>
                                <basic_blocks entry="entry"><basic_block id="entry">return;</basic_block></basic_blocks>
                              </function>
                            </functions>
                          </class_def>
                        </ir>
                        """,
                "function return", """
                        <ir>
                          <class_def name="C" super="Object" is_abstract="false" is_tool="false">
                            <functions>
                              <function name="step" is_static="false" is_abstract="false" is_lambda="false" is_vararg="false" is_hidden="true">
                                <parameters/>
                                <captures/>
                                <return_type type="compiler::GdccForRangeIter"/>
                                <variables/>
                                <basic_blocks entry="entry"><basic_block id="entry">return;</basic_block></basic_blocks>
                              </function>
                            </functions>
                          </class_def>
                        </ir>
                        """,
                "function capture", """
                        <ir>
                          <class_def name="C" super="Object" is_abstract="false" is_tool="false">
                            <functions>
                              <function name="lambda0" is_static="false" is_abstract="false" is_lambda="true" is_vararg="false" is_hidden="false">
                                <parameters/>
                                <captures>
                                  <capture name="iter" type="compiler::GdccForRangeIter"/>
                                </captures>
                                <return_type type="void"/>
                                <variables/>
                                <basic_blocks entry="entry"><basic_block id="entry">return;</basic_block></basic_blocks>
                              </function>
                            </functions>
                          </class_def>
                        </ir>
                        """
        );

        for (var entry : surfaces.entrySet()) {
            var parser = new DomLirParser(new ClassRegistry(ExtensionApiLoader.loadDefault()));
            var exception = assertThrows(IllegalArgumentException.class, () -> parser.parse(new StringReader(entry.getValue())), entry.getKey());

            assertTrue(exception.getMessage().contains("compiler-only type leaked into " + entry.getKey()), exception.getMessage());
        }
    }

    @Test
    public void parse_rejectsUnknownCompilerOnlyGrammarWithoutGuessingObjectType() throws Exception {
        var xml = """
                <ir>
                  <class_def name="C" super="Object" is_abstract="false" is_tool="false">
                    <functions>
                      <function name="_init" is_static="false" is_abstract="false" is_lambda="false" is_vararg="false" is_hidden="false">
                        <parameters/>
                        <captures/>
                        <return_type type="void"/>
                        <variables>
                          <variable id="iter" type="compiler::UnknownIter"/>
                        </variables>
                        <basic_blocks entry="entry"><basic_block id="entry">return;</basic_block></basic_blocks>
                      </function>
                    </functions>
                  </class_def>
                </ir>
                """;

        var parser = new DomLirParser(new ClassRegistry(ExtensionApiLoader.loadDefault()));
        var exception = assertThrows(IllegalArgumentException.class, () -> parser.parse(new StringReader(xml)));

        assertTrue(exception.getMessage().contains("Unknown compiler-only type text: compiler::UnknownIter"), exception.getMessage());
        assertFalse(exception.getMessage().contains("GdObjectType"), exception.getMessage());
    }

    @Test
    public void parse_legacyXmlWithoutCoroutineAttributeReadsAsFalse() throws Exception {
        // Backward compatibility: `is_coroutine` is optional and defaults to false, so LIR text
        // written before the attribute existed must keep parsing as a plain sync function.
        var xml = """
                <ir>
                  <class_def name="C" super="Object" is_abstract="false" is_tool="false">
                    <functions>
                      <function name="_init" is_static="false" is_abstract="false" is_lambda="false" is_vararg="false" is_hidden="false">
                        <parameters/>
                        <captures/>
                        <return_type type="void"/>
                        <variables/>
                        <basic_blocks entry="entry"><basic_block id="entry">return;</basic_block></basic_blocks>
                      </function>
                    </functions>
                  </class_def>
                </ir>
                """;

        var parser = new DomLirParser(new ClassRegistry(ExtensionApiLoader.loadDefault()));
        var mod = parser.parse(new StringReader(xml));
        var fn = mod.getClassDefs().getFirst().getFunctions().getFirst();

        assertFalse(fn.isCoroutine());
    }

    @Test
    public void parse_allowsCoroStateTypeOnFunctionVariables() throws Exception {
        // The erased coroutine-state type is legal exactly where every compiler-only type is:
        // on function-local variables.
        var xml = """
                <ir>
                  <class_def name="C" super="Object" is_abstract="false" is_tool="false">
                    <functions>
                      <function name="step" is_static="false" is_abstract="false" is_lambda="false" is_vararg="false" is_hidden="false" is_coroutine="true">
                        <parameters/>
                        <captures/>
                        <return_type type="void"/>
                        <variables>
                          <variable id="coro_state" type="compiler::GdccCoroState"/>
                        </variables>
                        <basic_blocks entry="entry"><basic_block id="entry">return;</basic_block></basic_blocks>
                      </function>
                    </functions>
                  </class_def>
                </ir>
                """;

        var parser = new DomLirParser(new ClassRegistry(ExtensionApiLoader.loadDefault()));
        var mod = parser.parse(new StringReader(xml));
        var fn = mod.getClassDefs().getFirst().getFunctions().getFirst();

        assertAll(
                () -> assertTrue(fn.isCoroutine()),
                () -> assertEquals(GdccCoroStateType.CORO_STATE,
                        Objects.requireNonNull(fn.getVariableById("coro_state")).type())
        );
    }

    @Test
    public void parse_rejectsCoroStateTypeOnPublicAbiSurfaces() throws Exception {
        // Same leak guard as every compiler-only type: the coroutine state type must never
        // appear on public ABI surfaces.
        var surfaces = Map.of(
                "function parameter", """
                        <ir>
                          <class_def name="C" super="Object" is_abstract="false" is_tool="false">
                            <functions>
                              <function name="step" is_static="false" is_abstract="false" is_lambda="false" is_vararg="false" is_hidden="false">
                                <parameters>
                                  <parameter name="state" type="compiler::GdccCoroState"/>
                                </parameters>
                                <captures/>
                                <return_type type="void"/>
                                <variables/>
                                <basic_blocks entry="entry"><basic_block id="entry">return;</basic_block></basic_blocks>
                              </function>
                            </functions>
                          </class_def>
                        </ir>
                        """,
                "function return", """
                        <ir>
                          <class_def name="C" super="Object" is_abstract="false" is_tool="false">
                            <functions>
                              <function name="step" is_static="false" is_abstract="false" is_lambda="false" is_vararg="false" is_hidden="true">
                                <parameters/>
                                <captures/>
                                <return_type type="compiler::GdccCoroState"/>
                                <variables/>
                                <basic_blocks entry="entry"><basic_block id="entry">return;</basic_block></basic_blocks>
                              </function>
                            </functions>
                          </class_def>
                        </ir>
                        """
        );

        for (var entry : surfaces.entrySet()) {
            var parser = new DomLirParser(new ClassRegistry(ExtensionApiLoader.loadDefault()));
            var exception = assertThrows(IllegalArgumentException.class, () -> parser.parse(new StringReader(entry.getValue())), entry.getKey());

            assertTrue(exception.getMessage().contains("compiler-only type leaked into " + entry.getKey()), exception.getMessage());
        }
    }

    @Test
    public void parse_explicitCoroutineFalseAttributeReadsAsFalse() throws Exception {
        var xml = """
                <ir>
                  <class_def name="C" super="Object" is_abstract="false" is_tool="false">
                    <functions>
                      <function name="_init" is_static="false" is_abstract="false" is_lambda="false" is_vararg="false" is_hidden="false" is_coroutine="false">
                        <parameters/>
                        <captures/>
                        <return_type type="void"/>
                        <variables/>
                        <basic_blocks entry="entry"><basic_block id="entry">return;</basic_block></basic_blocks>
                      </function>
                    </functions>
                  </class_def>
                </ir>
                """;

        var parser = new DomLirParser(new ClassRegistry(ExtensionApiLoader.loadDefault()));
        var mod = parser.parse(new StringReader(xml));

        assertFalse(mod.getClassDefs().getFirst().getFunctions().getFirst().isCoroutine());
    }

    @Test
    public void parse_wronglyNamedCoroutineAttributeDoesNotEnableMarker() throws Exception {
        // Anchors the exact snake_case attribute name and the lenient boolean convention
        // shared by all LIR XML boolean attributes: only is_coroutine="true" enables the
        // marker; a camelCase lookalike attribute is ignored and parses as false.
        var xml = """
                <ir>
                  <class_def name="C" super="Object" is_abstract="false" is_tool="false">
                    <functions>
                      <function name="_init" is_static="false" is_abstract="false" is_lambda="false" is_vararg="false" is_hidden="false" isCoroutine="true">
                        <parameters/>
                        <captures/>
                        <return_type type="void"/>
                        <variables/>
                        <basic_blocks entry="entry"><basic_block id="entry">return;</basic_block></basic_blocks>
                      </function>
                    </functions>
                  </class_def>
                </ir>
                """;

        var parser = new DomLirParser(new ClassRegistry(ExtensionApiLoader.loadDefault()));
        var mod = parser.parse(new StringReader(xml));

        assertFalse(mod.getClassDefs().getFirst().getFunctions().getFirst().isCoroutine());
    }

    @Test
    public void parse_awaitInsnFromXml() throws Exception {
        var xml = """
                                <ir>
                                  <class_def name="C" super="Object" is_abstract="false" is_tool="false">
                                    <functions>
                                      <function name="step" is_static="false" is_abstract="false" is_lambda="false" is_vararg="false" is_hidden="false" is_coroutine="true">
                                        <parameters/>
                                        <captures/>
                                        <return_type type="void"/>
                                        <variables>
                                          <variable id="target" type="Variant"/>
                                          <variable id="0" type="Variant"/>
                                        </variables>
                                        <basic_blocks entry="entry"><basic_block id="entry">$0 = await $target;
                return;</basic_block></basic_blocks>
                                      </function>
                                    </functions>
                                  </class_def>
                                </ir>
                """;

        var parser = new DomLirParser(new ClassRegistry(ExtensionApiLoader.loadDefault()));
        var mod = parser.parse(new StringReader(xml));
        var fn = mod.getClassDefs().getFirst().getFunctions().getFirst();
        var awaitInsn = assertInstanceOf(AwaitInsn.class,
                fn.getBasicBlock("entry").getNonTerminatorInstructions().getFirst());

        assertAll(
                () -> assertEquals("0", LirSlot.defId(awaitInsn.result())),
                () -> assertEquals("target", LirSlot.useId(awaitInsn.operand()))
        );
    }

    @Test
    public void parse_lambdaCoroutineCombinationFromXml() throws Exception {
        // Lambda+coroutine combination, parse direction pinned independently of the serializer:
        // `is_lambda="true"` + `is_coroutine="true"` on one shell with ordered captures and an
        // await body must both survive.
        var xml = """
                                <ir>
                                  <class_def name="C" super="Object" is_abstract="false" is_tool="false">
                                    <functions>
                                      <function name="_lambda_0" is_static="true" is_abstract="false" is_lambda="true" is_vararg="false" is_hidden="true" is_coroutine="true">
                                        <parameters/>
                                        <captures>
                                          <capture name="seed" type="float"/>
                                        </captures>
                                        <return_type type="Variant"/>
                                        <variables>
                                          <variable id="target" type="Variant"/>
                                          <variable id="0" type="Variant"/>
                                        </variables>
                                        <basic_blocks entry="entry"><basic_block id="entry">$0 = await $target;
                return;</basic_block></basic_blocks>
                                      </function>
                                    </functions>
                                  </class_def>
                                </ir>
                """;

        var parser = new DomLirParser(new ClassRegistry(ExtensionApiLoader.loadDefault()));
        var mod = parser.parse(new StringReader(xml));
        var fn = mod.getClassDefs().getFirst().getFunctions().getFirst();
        var awaitInsn = assertInstanceOf(AwaitInsn.class,
                fn.getBasicBlock("entry").getNonTerminatorInstructions().getFirst());

        assertAll(
                () -> assertTrue(fn.isLambda()),
                () -> assertTrue(fn.isCoroutine()),
                () -> assertEquals(1, fn.getCaptureCount()),
                () -> assertEquals("seed", fn.getCaptureList().getFirst().getName()),
                () -> assertEquals("0", LirSlot.defId(awaitInsn.result())),
                () -> assertEquals("target", LirSlot.useId(awaitInsn.operand()))
        );
    }

    @Test
    public void parse_awaitWithoutResultFailsFast() throws Exception {
        // XML-level negative: the textual form `await $target;` has no result target and must
        // fail at parse time (result is REQUIRED by the LIR contract).
        var xml = """
                                <ir>
                                  <class_def name="C" super="Object" is_abstract="false" is_tool="false">
                                    <functions>
                                      <function name="step" is_static="false" is_abstract="false" is_lambda="false" is_vararg="false" is_hidden="false" is_coroutine="true">
                                        <parameters/>
                                        <captures/>
                                        <return_type type="void"/>
                                        <variables>
                                          <variable id="target" type="Variant"/>
                                        </variables>
                                        <basic_blocks entry="entry"><basic_block id="entry">await $target;
                return;</basic_block></basic_blocks>
                                      </function>
                                    </functions>
                                  </class_def>
                                </ir>
                """;

        var parser = new DomLirParser(new ClassRegistry(ExtensionApiLoader.loadDefault()));
        assertThrows(LirInsnParsingException.class, () -> parser.parse(new StringReader(xml)));
    }

    @Test
    public void parse_rejectsMalformedCompilerOnlyGrammarWithoutGuessingObjectType() throws Exception {
        var malformedTypeTexts = List.of("compiler::", "compiler:OnlyOneColon", "compiler ::GdccForRangeIter");

        for (var typeText : malformedTypeTexts) {
            var xml = """
                    <ir>
                      <class_def name="C" super="Object" is_abstract="false" is_tool="false">
                        <functions>
                          <function name="_init" is_static="false" is_abstract="false" is_lambda="false" is_vararg="false" is_hidden="false">
                            <parameters/>
                            <captures/>
                            <return_type type="void"/>
                            <variables>
                              <variable id="iter" type="%s"/>
                            </variables>
                            <basic_blocks entry="entry"><basic_block id="entry">return;</basic_block></basic_blocks>
                          </function>
                        </functions>
                      </class_def>
                    </ir>
                    """.formatted(typeText);

            var parser = new DomLirParser(new ClassRegistry(ExtensionApiLoader.loadDefault()));
            var exception = assertThrows(IllegalArgumentException.class, () -> parser.parse(new StringReader(xml)), typeText);

            assertFalse(exception.getMessage().contains("GdObjectType"), exception.getMessage());
            assertTrue(
                    exception.getMessage().contains("compiler") || exception.getMessage().contains("Cannot parse type"),
                    exception.getMessage()
            );
        }
    }
}
