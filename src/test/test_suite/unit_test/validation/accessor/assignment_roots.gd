extends Node

func _ready() -> void:
    var target = get_parent().get_node_or_null("__UNIT_TEST_TARGET_NODE_NAME__")
    if target == null:
        push_error("Target node missing.")
        return

    var result: Array = target.call("run")
    var expected: Array = [
        ["rssrbbra", Vector2(5, 4), Vector2(5, 4), [5, 4], [7, 8]],
        ["grttrnn", Vector3(1, 0, 0), Vector3(3, 2, 3), Vector3(1, 0, 0), Vector3(3, 2, 3)],
        "ks", Vector2(7, 8), ["ssgab", Vector2(9, 8), Vector2(9, 8), Vector2(3, 2)]
    ]
    if result == expected:
        print("__UNIT_TEST_PASS_MARKER__")
    else:
        push_error("assignment_roots: expected %s, got %s" % [expected, result])
