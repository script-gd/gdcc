# gdcc-test: output_contains=setter for property p
# gdcc-test: output_contains=setter for property axes
extends Node

func _ready() -> void:
    var target = get_parent().get_node_or_null("__UNIT_TEST_TARGET_NODE_NAME__")
    if target == null:
        push_error("Target node missing.")
        return

    var result: Array = target.call("run")
    var expected: Array = [0, 0, 9, 1, 1, 3, Vector2(3, 0)]
    if result == expected:
        print("__UNIT_TEST_PASS_MARKER__")
    else:
        push_error("variant_index: expected %s, got %s" % [expected, result])
