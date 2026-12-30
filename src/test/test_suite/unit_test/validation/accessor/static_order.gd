extends Node

func _ready() -> void:
    var target = get_parent().get_node_or_null("__UNIT_TEST_TARGET_NODE_NAME__")
    if target == null:
        push_error("Target node missing.")
        return

    var result: Array = target.call("run")
    var expected: Array = [[[1, "K"], [1, "K"], [1, "K"], [1, "K"],
        [1, "GK"], [1, "GK"], [1, "GK"], [1, "GK"]],
        ["rgsrgsorgs", 7, "pP", Vector2(5, 4), "prP", Vector2(7, 4),
        Vector2(9, 4), "pP", "Pp", Vector2(1, 4), "ii", [7, 9], "arK", [3]]]
    if result == expected:
        print("__UNIT_TEST_PASS_MARKER__")
    else:
        push_error("static_order: expected %s, got %s" % [expected, result])
