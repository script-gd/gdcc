extends Node

func _ready() -> void:
    var target = get_parent().get_node_or_null("__UNIT_TEST_TARGET_NODE_NAME__")
    if target == null:
        push_error("Target node missing.")
        return

    var result: Array = target.call("run")
    # Only a statically known engine Packed property keeps the element store.
    var expected: Array = [PackedInt32Array([9, 7]), PackedInt32Array([9, 7]),
            PackedInt32Array([9, 7]), Vector2(3, 2), Vector2(3, 2), Vector2(3, 4), Vector2(3, 4), true]
    if result == expected:
        print("__UNIT_TEST_PASS_MARKER__")
    else:
        push_error("packed_writeback: expected %s, got %s" % [expected, result])
