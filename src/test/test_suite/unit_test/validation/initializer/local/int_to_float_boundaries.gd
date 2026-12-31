extends Node

func _ready() -> void:
    var target = get_parent().get_node_or_null("__UNIT_TEST_TARGET_NODE_NAME__")
    if target == null:
        push_error("Target node missing.")
        return

    var result = target.call("run")
    if result == [1.0, 2.0, 3.0, 4.0] and result.all(func(v): return typeof(v) == TYPE_FLOAT):
        print("__UNIT_TEST_PASS_MARKER__")
    else:
        push_error("Int-to-float boundary validation failed: result=%s" % [result])
