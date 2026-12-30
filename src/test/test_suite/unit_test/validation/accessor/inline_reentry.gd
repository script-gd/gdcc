extends Node

func _ready() -> void:
    var target = get_parent().get_node_or_null("__UNIT_TEST_TARGET_NODE_NAME__")
    if target == null:
        push_error("Target node missing.")
        return

    var result: Array = target.call("run")
    var expected: Array = [
        ["ggs", 2], ["gs", 5], ["gs", 6], ["sgg", 12], ["ggs", 7],
        ["ggs", 9], ["ggs", 10], ["ggs", 11], ["g", 1], ["gsg", 8],
        ["gs", Vector2(1, 4)], ["sgsg", Vector2(0, 2)], ["baa", [4, 4]], ["aa", [9]]
    ]
    if result == expected:
        print("__UNIT_TEST_PASS_MARKER__")
    else:
        push_error("inline_reentry: expected %s, got %s" % [expected, result])
