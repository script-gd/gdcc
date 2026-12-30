# gdcc-test: output_contains=getter for property number
# gdcc-test: output_contains=setter for property item
# gdcc-test: output_not_contains=ObjectDB
extends Node

func _ready() -> void:
    var target = get_parent().get_node_or_null("__UNIT_TEST_TARGET_NODE_NAME__")
    if target == null:
        push_error("Target node missing.")
        return

    # The compiled function keeps argument and packing temporaries until it returns.
    var token: RefCounted = target.get("token")
    var before: int = token.get_reference_count()
    var samples: Array = target.call("run")
    var result: Array = [samples, token.get_reference_count() - before]
    var expected: Array = [[[0, 1, 0, 0, -1], [0, 1, 0, 0, -1], [9, 2, 0, 1, -1], [9, 2, 0, 2, -1],
        [0, 3, 0, 2, -1], [9, 4, 0, 3, -1], [14, 5, 0, 4, -1], [9, 5, 1, 5, -2],
        [14, 6, 1, 6, -2], [9, 6, 2, 7, 8]], 0]
    if result == expected:
        print("__UNIT_TEST_PASS_MARKER__")
    else:
        push_error("call_failures: expected %s, got %s" % [expected, result])
