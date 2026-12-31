# gdcc-test: output_contains=assert_object_live failed: object
# gdcc-test: output_not_contains=null receiver continued
# gdcc-test: output_not_contains=freed receiver continued
extends Node

func _ready() -> void:
    var target = get_parent().get_node_or_null("__UNIT_TEST_TARGET_NODE_NAME__")
    if target == null:
        push_error("Target node missing.")
        return

    # assert_object_live failure prints and returns from the compiled function; it does not abort Godot.
    var from_null = target.call("copy_from_null")
    var from_freed = target.call("copy_from_freed")
    if typeof(from_null) != TYPE_SIGNAL or not from_null.is_null():
        push_error("Expected an empty signal from null")
        return
    if typeof(from_freed) != TYPE_SIGNAL or not from_freed.is_null():
        push_error("Expected an empty signal from a freed receiver")
        return
    print("__UNIT_TEST_PASS_MARKER__")
