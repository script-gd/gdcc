extends Node

func _ready() -> void:
    var target = get_parent().get_node_or_null("__UNIT_TEST_TARGET_NODE_NAME__")
    if target == null:
        push_error("Target node missing.")
        return

    var result: Array = target.call("run")
    var expected: Array = [15, 15, 20, 0, "ggl", [4, 8, 27], "gglSpl"]
    if result == expected:
        print("__UNIT_TEST_PASS_MARKER__")
    else:
        push_error("static_initialization: expected %s, got %s" % [expected, result])
