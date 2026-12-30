# gdcc-test: output_contains=getter for property number
# gdcc-test: output_contains=setter for property item
# gdcc-test: output_not_contains=ObjectDB
extends Node

func _ready() -> void:
    var target = get_parent().get_node_or_null("__UNIT_TEST_TARGET_NODE_NAME__")
    if target == null:
        push_error("Target node missing.")
        return

    # Sample after each caller returns so its packing temporaries no longer hold the token.
    var token: RefCounted = target.call("token")
    var before: int = token.get_reference_count()
    var result: Array = []
    for method in ["read_bad", "write_bad", "run"]:
        result.append(target.call(method))
        result.append(token.get_reference_count() - before)
    var expected: Array = [[0, 1, 0, 0, -1], 0, [0, 1, 0, 0, -1], 0,
        [-2, 3.0, [14, 2, 0, 1, -1], [9, 2, 1, 2, -2]], 0]
    if result == expected:
        print("__UNIT_TEST_PASS_MARKER__")
    else:
        push_error("static_conversion: expected %s, got %s" % [expected, result])
