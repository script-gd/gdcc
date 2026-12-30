extends Node

func _ready() -> void:
    var target = get_parent().get_node_or_null("__UNIT_TEST_TARGET_NODE_NAME__")
    if target == null:
        push_error("Target node missing.")
        return

    var result: Array = target.call("run")
    var expected: Array = [["ggsggr", 5.0, 5.0, 10.0, 1.0, Vector2(0, 1)], "cefe"]
    if result == expected:
        print("__UNIT_TEST_PASS_MARKER__")
    else:
        push_error("method_receivers: expected %s, got %s" % [expected, result])
