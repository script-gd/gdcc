# gdcc-test: output_contains=godot_variant_evaluate failed for operator 'SUBTRACT'
# gdcc-test: output_contains=godot_variant_evaluate failed for operator 'ADD'
# gdcc-test: output_not_contains=ObjectDB
extends Node

func _ready() -> void:
    var target = get_parent().get_node_or_null("__UNIT_TEST_TARGET_NODE_NAME__")
    if target == null:
        push_error("Target node missing.")
        return

    var obj := RefCounted.new()
    var before := obj.get_reference_count()
    var right = target.call("same", obj, obj)
    var after_right := obj.get_reference_count()
    var left = target.call("reverse_same", obj, obj)
    var after_left := obj.get_reference_count()
    var failed = target.call("subtract", 1, obj)
    var after_failure := obj.get_reference_count()

    # A leaked copy of an Array keeps its elements alive even after the last caller releases it.
    var size_ok := _merge(target, obj, [1])
    var after_merge := obj.get_reference_count()
    var size_error := _merge(target, obj, 1)
    var counts := [before, after_right, after_left, after_failure, after_merge, obj.get_reference_count()]
    var results := [right, left, failed, size_ok, size_error, target.call("concat", "a", "b"), target.call("concat", "a", 1)]
    if results != [true, true, 0, 2, 0, "ab", null] or counts.count(before) != counts.size():
        push_error("Mixed Variant results: %s, reference counts: %s" % [results, counts])
        return
    print("__UNIT_TEST_PASS_MARKER__")

func _merge(target: Node, obj: RefCounted, raw: Variant) -> int:
    return target.call("merged_size", [obj], raw)
