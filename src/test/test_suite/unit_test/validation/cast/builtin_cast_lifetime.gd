# gdcc-test: output_contains=godot_variant_construct failed for builtin_cast to 'String'
# gdcc-test: output_not_contains=ObjectDB
extends Node

func _ready() -> void:
	var target = get_parent().get_node_or_null("__UNIT_TEST_TARGET_NODE_NAME__")
	if target == null:
		push_error("Target node missing.")
		return

	var item := RefCounted.new()
	var before := item.get_reference_count()
	var rejected := _cast(target, "rejected_cast", item)
	var after_failure := item.get_reference_count()
	var size := _cast(target, "typed_size", item)
	var after_success := item.get_reference_count()
	if rejected != 0 or size != 1 or after_failure != before or after_success != before:
		push_error("Cast results: %s, reference counts: %s" % [[rejected, size], [before, after_failure, after_success]])
		return
	print("__UNIT_TEST_PASS_MARKER__")

# Drop the caller's array before checking whether the extension still retains its element.
func _cast(target: Node, method: StringName, item: RefCounted) -> int:
	var values: Array[RefCounted] = [item]
	return target.call(method, values)
