# gdcc-test: output_not_contains=engine method call failed: Input.is_action_pressed
# gdcc-test: output_not_contains=engine method call failed: IP.RESOLVER_MAX_QUERIES
extends Node

func _ready() -> void:
	var target = get_parent().get_node_or_null("__UNIT_TEST_TARGET_NODE_NAME__")
	if target == null:
		push_error("Target node missing.")
		return

	if int(target.call("mixed_routes_in_one_body")) != 256:
		push_error("Dual-role mixed use-sites polluted each other in the same body.")
		return

	print("__UNIT_TEST_PASS_MARKER__")
