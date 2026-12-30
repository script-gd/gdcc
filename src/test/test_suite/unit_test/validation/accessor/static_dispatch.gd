extends Node

func _ready() -> void:
    var target = get_parent().get_node_or_null("__UNIT_TEST_TARGET_NODE_NAME__")
    if target == null:
        push_error("Target node missing.")
        return

    var result: Array = target.call("run")
    var expected: Array = [10, 10, 10, "sgsgsggg", 11, 21, "gsgsg", 9, 19, "sgsg", 14, "sssggg",
        [9, 9, 41], [9, 9, 41], [9, 9, 41]]
    if result == expected:
        print("__UNIT_TEST_PASS_MARKER__")
    else:
        push_error("static_dispatch: expected %s, got %s" % [expected, result])
