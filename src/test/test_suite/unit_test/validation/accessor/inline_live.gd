extends Node

func _ready() -> void:
    var target = get_parent().get_node_or_null("__UNIT_TEST_TARGET_NODE_NAME__")
    if target == null:
        push_error("Target node missing.")
        return

    var result: Array = target.call("run")
    var expected: Array = [
        ["rs", [1], [9]], ["grs", [1], [9]], ["grsg", [9], [2]],
        [9], [2], 2, "gks", [2]
    ]
    if result == expected:
        print("__UNIT_TEST_PASS_MARKER__")
    else:
        push_error("inline_live: expected %s, got %s" % [expected, result])
