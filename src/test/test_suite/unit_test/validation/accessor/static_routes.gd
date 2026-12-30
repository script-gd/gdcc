extends Node

func _ready() -> void:
    var target = get_parent().get_node_or_null("__UNIT_TEST_TARGET_NODE_NAME__")
    if target == null:
        push_error("Target node missing.")
        return

    var result: Array = target.call("run")
    var expected: Array = [Vector2(5, 4), [7, 9], [9], [2], [9], [2], Vector2(4, 6), 1, true]
    if result == expected:
        print("__UNIT_TEST_PASS_MARKER__")
    else:
        push_error("static_routes: expected %s, got %s" % [expected, result])
