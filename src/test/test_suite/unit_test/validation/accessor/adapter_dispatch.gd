# gdcc-test: output_not_contains=ObjectDB
# gdcc-test: output_contains=getter for property checked
# gdcc-test: output_contains=setter for property item
extends Node

func _ready() -> void:
    var target = get_parent().get_node_or_null("__UNIT_TEST_TARGET_NODE_NAME__")
    if target == null:
        push_error("Target node missing.")
        return

    var result: Array = target.call("run")
    var expected: Array = [13, 15, 20, 0, true, "sg",
        [0, 0, 0], [2, 2, 20, 0], [12, 11, 9], [4, 4, 29, 0]]
    if result == expected:
        print("__UNIT_TEST_PASS_MARKER__")
    else:
        push_error("adapter_dispatch: expected %s, got %s" % [expected, result])
