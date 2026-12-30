# gdcc-test: output_contains=variant_get_named failed
# gdcc-test: output_contains=Cannot assign Variant of incompatible payload type to PackedByteArray (index load result target)
# gdcc-test: output_not_contains=ObjectDB
extends Node

func _ready() -> void:
    var target = get_parent().get_node_or_null("__UNIT_TEST_TARGET_NODE_NAME__")
    if target == null or OS.get_static_memory_usage() <= 0:
        push_error("Target node or static memory accounting missing.")
        return

    var node := Node.new()
    node.name = &"visible"
    target.call("remember", node)
    var live := [target.call("by_name"), target.call("by_key")]
    var control := _growth(target)
    node.free()
    var stale := [target.call("by_name"), target.call("by_key")]
    var failed := _growth(target)

    var token := RefCounted.new()
    var before := token.get_reference_count()
    var bytes := PackedByteArray([3, 7])
    var ok := true
    for i in 10:
        # Let each caller-side Array expire so that retaining either the source or its element is visible.
        var valid = target.call("first", [bytes, token])
        var after_valid = target.get("successful_reads")
        var invalid = target.call("first", [token])
        var after_invalid = target.get("successful_reads")
        if after_valid != i + 1 or after_invalid != after_valid:
            push_error("Expected %d successful reads, got %s after success and %s after rejection." % [i + 1, after_valid, after_invalid])
            return
        ok = ok and valid == bytes and invalid == PackedByteArray()
    var after := token.get_reference_count()
    if live != [&"visible", &"visible"] or stale != [null, null] or control.max() > 0 or failed.max() > 0 or not ok or before != after:
        push_error("Index reads: %s, memory (live/freed): %s, packed: %s, references: %s" % [[live, stale], [control, failed], ok, [before, after]])
        return
    print("__UNIT_TEST_PASS_MARKER__")

func _growth(target: Node) -> Array:
    var previous := Engine.print_error_messages
    Engine.print_error_messages = false
    var deltas := []
    for method in [&"by_name", &"by_key"]:
        for round_index in 4:
            var start := OS.get_static_memory_usage()
            for _i in 32:
                target.call(method)
            var delta := OS.get_static_memory_usage() - start
            if round_index > 0:
                deltas.append(delta)
    Engine.print_error_messages = previous
    return deltas
