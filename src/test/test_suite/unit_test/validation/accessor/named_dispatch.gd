extends Node

func _ready() -> void:
    var target = get_parent().get_node_or_null("__UNIT_TEST_TARGET_NODE_NAME__")
    if target == null:
        push_error("Target node missing.")
        return

    var result: Array = target.call("run")
    var expected: Array = [
        [14, 14, 14, 15, 22, 19, "pdddpdpsdpd"],
        [14, 14, 14, 15, 22, 19, "pdddpdpsdpd"],
        20, "pdddpdpsdpdpd"
    ]
    if result == expected:
        print("__UNIT_TEST_PASS_MARKER__")
    else:
        push_error("named_dispatch: expected %s, got %s" % [expected, result])
