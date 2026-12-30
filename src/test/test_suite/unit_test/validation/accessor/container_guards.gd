# gdcc-test: output_contains=setter for property target
# gdcc-test: output_contains=getter for property packed
# gdcc-test: output_contains=getter for property numbers
# gdcc-test: output_contains=getter for property table
extends Node

func _ready() -> void:
    var target = get_parent().get_node_or_null("__UNIT_TEST_TARGET_NODE_NAME__")
    if target == null:
        push_error("Target node missing.")
        return

    var result: Array = target.call("run")
    var empty: Array[int] = []
    var mapping: Dictionary[String, int] = {}
    if not empty.is_same_typed(result[6]) or not mapping.is_same_typed(result[7]):
        push_error("Failed property reads lost container metadata")
        return
    var expected: Array = [0, 0, 9, 2, 0, PackedInt32Array(), [], {}, 10, [4], {"a": 5}, 7]
    if result == expected:
        print("__UNIT_TEST_PASS_MARKER__")
    else:
        push_error("container_guards: expected %s, got %s" % [expected, result])
