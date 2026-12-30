# gdcc-test: output_contains=setter for property point
# gdcc-test: output_contains=setter for property boxed
# gdcc-test: output_contains=getter for property checked
# gdcc-test: output_not_contains=ObjectDB
extends Node

func _ready() -> void:
    var target = get_parent().get_node_or_null("__UNIT_TEST_TARGET_NODE_NAME__")
    if target == null:
        push_error("Target node missing.")
        return

    var observed: RefCounted = target.get("object_value")
    var before: int = observed.get_reference_count()
    var result: Array = target.call("run")
    result.append(observed.get_reference_count() - before)
    var expected: Array = [9, 9, 0, 9, 0, 9, 9, "bnbnbb", true, 0, 5, 9, true, 0]
    if result == expected:
        print("__UNIT_TEST_PASS_MARKER__")
    else:
        push_error("object_guard: expected %s, got %s" % [expected, result])
