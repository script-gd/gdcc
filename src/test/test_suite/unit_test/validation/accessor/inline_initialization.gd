extends Node

func _ready() -> void:
    var target = get_parent().get_node_or_null("__UNIT_TEST_TARGET_NODE_NAME__")
    if target == null:
        push_error("Target node missing.")
        return

    var result: Array = target.call("run")
    var expected: Array = [[["", 0, 4, 37], "g"], [["ioa", 11, 6, 9], "g"]]
    if result == expected:
        print("__UNIT_TEST_PASS_MARKER__")
    else:
        push_error("inline_initialization: expected %s, got %s" % [expected, result])
