# gdcc-test: output_not_contains=engine method call failed: Object.call
extends Node

func _ready() -> void:
    var target = get_parent().get_node_or_null("__UNIT_TEST_TARGET_NODE_NAME__")
    if target == null:
        push_error("Target node missing.")
        return

    var observed = target.call("name_after_discarded_exact_call")
    if observed == &"Tagged":
        print("__UNIT_TEST_PASS_MARKER__")
    else:
        push_error("Engine Node exact vararg discard-return validation failed: %s" % [observed])
