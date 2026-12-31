extends Node

func _ready() -> void:
    var target = get_parent().get_node_or_null("__UNIT_TEST_TARGET_NODE_NAME__")
    if target == null:
        push_error("Target node missing.")
        return

    var initial = target.get("initial_ratio")
    var result = target.call("assign_from_int")
    var assigned = target.get("assigned_ratio")
    if typeof(initial) == TYPE_FLOAT and initial == 1.0 \
            and typeof(assigned) == TYPE_FLOAT and assigned == 2.0 \
            and typeof(result) == TYPE_FLOAT and result == 3.0:
        print("__UNIT_TEST_PASS_MARKER__")
    else:
        push_error("Property int-to-float boundary validation failed: result=%s" % result)
