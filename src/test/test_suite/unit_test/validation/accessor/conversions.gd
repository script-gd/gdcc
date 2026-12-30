extends Node

func _ready() -> void:
    var target = get_parent().get_node_or_null("__UNIT_TEST_TARGET_NODE_NAME__")
    if target == null:
        push_error("Target node missing.")
        return

    var result: Array = target.call("run")
    var read: Array = result[0]
    var written: Array = result[1]
    var expected: Array = [[-2, -2, 4.0, -2, 4, Vector2(2, 3), "label", &"key", 2],
        [3.0, -2, 2, 7, 0, -2, Vector3(4, 5, 6), &"ok", "hello"], [5, 6]]
    for pair in [[read, expected[0]], [written, expected[1]]]:
        if pair[0].size() != pair[1].size():
            push_error("Unexpected conversion count: %s" % str(result))
            return
        for i in pair[1].size():
            if typeof(pair[0][i]) != typeof(pair[1][i]):
                push_error("Conversion type at %d: %s" % [i, type_string(typeof(pair[0][i]))])
                return
    if result == expected:
        print("__UNIT_TEST_PASS_MARKER__")
    else:
        push_error("conversions: expected %s, got %s" % [expected, result])
