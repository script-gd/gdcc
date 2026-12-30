extends Node

func _ready() -> void:
    var target = get_parent().get_node_or_null("__UNIT_TEST_TARGET_NODE_NAME__")
    if target == null:
        push_error("Target node missing.")
        return

    var result: Array = target.call("run")
    var expected: Array = [[5, 41, "sgsg"], ["ok", "sg"], [12, 34, 56, 78, "gsgsgsg"]]
    if result == expected:
        print("__UNIT_TEST_PASS_MARKER__")
    else:
        push_error("named_contract: expected %s, got %s" % [expected, result])
