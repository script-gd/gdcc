extends Node

func _ready() -> void:
    var target = get_parent().get_node_or_null("__UNIT_TEST_TARGET_NODE_NAME__")
    if target == null:
        push_error("Target node missing.")
        return

    var result: Array = target.call("run")
    var expected: Array = [[1], [9], [9], [2], [1], [9], [8], [2], 2,
            [9], [2], [9], [2], [[1]], [[2, 7]], [[1]], [[2, 7]],
            Vector2(9, 8), Vector2(5, 4), Vector2(5, 4),
            [Vector3(2, 0, 0), Vector3(3, 2, 3), Vector3(2, 0, 0), Vector3(2, 2, 3),
            Vector3(1, 0, 0), Vector3(3, 2, 3), Rect2(3, 2, 9, 9), Rect2(3, 2, 3, 4),
            Vector2(1, 2), Vector2(3, 2), Vector2(3, 2), Vector2(7, 8), Vector2(1, 2), Vector2(3, 2)]]
    if result == expected:
        print("__UNIT_TEST_PASS_MARKER__")
    else:
        push_error("live_and_snapshot: expected %s, got %s" % [expected, result])
