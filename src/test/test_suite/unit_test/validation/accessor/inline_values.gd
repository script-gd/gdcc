extends Node

func _ready() -> void:
    var target = get_parent().get_node_or_null("__UNIT_TEST_TARGET_NODE_NAME__")
    if target == null:
        push_error("Target node missing.")
        return

    var result: Array = target.call("run")
    var expected: Array = [
        ["gsg", Vector2(3, 2), [4]], "sgssgs",
        ["gsgsggggg", Vector2(4, 9), [7, 3, 4], 2, 8, Vector2(3, 2)],
        ["gsgg", Vector2(5, 9), [9, 3, 4, 5]],
        ["gs", Vector2(5, 4)], ["g", [8]], ["gs", [7], [9]]
    ]
    if result == expected:
        print("__UNIT_TEST_PASS_MARKER__")
    else:
        push_error("inline_values: expected %s, got %s" % [expected, result])
