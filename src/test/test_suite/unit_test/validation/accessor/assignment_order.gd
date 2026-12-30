extends Node

func _ready() -> void:
    var target = get_parent().get_node_or_null("__UNIT_TEST_TARGET_NODE_NAME__")
    if target == null:
        push_error("Target node missing.")
        return

    var result: Array = target.call("run")
    var expected: Array = ["ororkrkrkrkirk", 12, 5, 2, 3, 2, [7, 7, 14, 21, 3, 3, 3, 3], [0, 7, 20]]
    if result == expected:
        print("__UNIT_TEST_PASS_MARKER__")
    else:
        push_error("assignment_order: expected %s, got %s" % [expected, result])
