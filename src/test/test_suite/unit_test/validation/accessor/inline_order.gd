extends Node

func _ready() -> void:
    var target = get_parent().get_node_or_null("__UNIT_TEST_TARGET_NODE_NAME__")
    if target == null:
        push_error("Target node missing.")
        return

    var result: Array = target.call("run")
    var expected: Array = [
        ["orgs", "ogrs", "ogrk", "grk", "grk", "gk", "gk", "gk"],
        3, Vector2(3, 2), 2, 2, [[1, 7]]
    ]
    if result == expected:
        print("__UNIT_TEST_PASS_MARKER__")
    else:
        push_error("inline_order: expected %s, got %s" % [expected, result])
