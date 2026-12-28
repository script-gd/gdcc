package gd.script.gdcc.backend.c.build;

import java.io.IOException;
import java.util.List;

/// Generates separate scalar locals, not an array whose elements already reside on the heap.
final class WebCoroutineCases {
    private WebCoroutineCases() {
    }

    static void addLocals(WebExportProject game, int count) throws IOException {
        var source = new StringBuilder("""
                class_name Live%d
                extends Node
                signal resume_values
                var status: int = 0

                func run(values: PackedInt64Array, expected: PackedInt64Array) -> void:
                """.formatted(count));
        for (var i = 0; i < count; i++) {
            source.append("    var n%d: int = values[%d]\n".formatted(i, i));
        }
        source.append("""
                    values.fill(0)
                    status = 1
                    await resume_values
                """);
        for (var i = 0; i < count; i++) {
            source.append("    if n%d != expected[%d]:\n        status = -%d\n        return\n".formatted(i, i, i + 1));
        }
        source.append("    status = 2\n");
        game.addCase("locals_" + count, source.toString(), """
                extends Node
                func _ready() -> void:
                    var target := get_parent().get_node("Target")
                    var values := PackedInt64Array()
                    for index in range(%d):
                        values.append((Time.get_ticks_usec() << 20) + index)
                    target.call("run", values, values.duplicate())
                    if target.get("status") != 1:
                        push_error("locals did not suspend")
                        return
                    target.emit_signal("resume_values")
                    if target.get("status") != 2:
                        push_error("wrong local after resume: " + str(target.get("status")))
                        return
                """.formatted(count));
    }

    static void addStress(WebExportProject game) throws IOException {
        for (var count : List.of(8, 128)) {
            addLocals(game, count);
        }
        for (var operation : List.of("json", "duplicate", "regex", "recursive")) {
            var source = WebExportProject.resource("web/" + operation + ".gd3");
            game.addCase("engine_" + operation, source + """

                    signal resume_call
                    var status: int = 0

                    func exercise(driver: Node) -> void:
                        if not check(driver):
                            status = -1
                            return
                        status = 1
                        await resume_call
                        if check(driver):
                            status = 2
                    """, """
                    extends Node
                    func descend(depth: int) -> int:
                        if depth == 1:
                            return 1
                        return depth + descend(depth - 1)

                    func _ready() -> void:
                        var target := get_parent().get_node("Target")
                        target.call("exercise", self)
                        if target.get("status") != 1:
                            push_error("engine call failed before await")
                            return
                        target.emit_signal("resume_call")
                        if target.get("status") != 2:
                            push_error("engine call failed after await")
                            return
                    """);
        }
    }
}
