extends Node

func _ready() -> void:
    var target := get_parent().get_node_or_null("__UNIT_TEST_TARGET_NODE_NAME__") as ParameterAssignmentShared
    if target == null:
        push_error("ParameterAssignmentShared node missing.")
        return

    # Compare the old container with grow on this same engine. The typed wrapper can detach it.
    var typed: PackedInt32Array = PackedInt32Array([7])
    var typed_result: int = target.grow(typed)
    if typed_result != 2 or typed not in [PackedInt32Array([7]), PackedInt32Array([9, 10])]:
        push_error("Typed grow returned the wrong length or corrupted its input.")
        return

    var dynamic: PackedInt32Array = PackedInt32Array([7])
    var dynamic_result: int = target.call(&"grow", dynamic)
    if dynamic_result != 2 or dynamic != PackedInt32Array([9, 10]):
        push_error("Dynamic grow did not share both mutations with the caller.")
        return

    var internal: Array = target.grow_internally()
    if internal != [2, PackedInt32Array([9, 10])]:
        push_error("Internal grow did not share both mutations with the caller.")
        return

    if not check_replacements("typed", replacement_calls(target, true), typed[0]):
        return
    if not check_replacements("dynamic", replacement_calls(target, false), 9):
        return
    if not check_replacements("internal", target.internal_replacements(), 9):
        return

    var expected := [[2, [7, 10], 0], [2, [7, 10], 1]]
    for typed_call: bool in [true, false]:
        var actual := append_calls(target, typed_call)
        if actual != expected:
            push_error("Incorrect append or argument count: typed=%s result=%s" % [typed_call, actual])
            return
        if not check_lifetime(target, typed_call):
            return
    if target.internal_appends() != expected:
        push_error("Internal append changed the wrong array or evaluated an argument twice.")
        return
    print("__UNIT_TEST_PASS_MARKER__")

func check_container(mode: String, kind: String, sample: Array, expected: Variant) -> bool:
    var caller: Variant = sample[1]
    var saved_alias: Variant = sample[2]
    if not is_same(saved_alias, caller):
        push_error("%s: %s lost the caller's container identity." % [mode, kind])
        return false
    if sample[0] != 2 or caller != expected:
        push_error("%s: %s returned %s and left %s, expected 2 and %s." % [mode, kind, sample[0], caller, expected])
        return false
    return true

func check_replacements(mode: String, calls: Array, old_element: int) -> bool:
    if not check_container(mode, "Array", calls[0], [9]):
        return false
    if not check_container(mode, "Dictionary", calls[1], {"key": 9}):
        return false
    if not check_container(mode, "Variant", calls[3], [9]):
        return false
    if not check_container(mode, "PackedInt32Array", calls[4], PackedInt32Array([old_element])):
        return false
    var replacement: Resource = calls[2][0]
    var original: Resource = calls[2][1]
    var saved_alias: Resource = calls[2][2]
    if not is_same(saved_alias, original):
        push_error(mode + ": Resource no longer matches the pre-call instance.")
        return false
    if replacement == null or replacement == original or replacement.resource_name != "two" or original.resource_name != "nine":
        push_error(mode + ": Resource identity or property mutation lost.")
        return false
    var initial := PackedInt32Array([7])
    if calls[5] != [initial, initial] or calls[6] != [[initial, PackedInt32Array([2])], initial]:
        push_error("%s: wrong Packed early return or overwrite: %s, %s" % [mode, calls[5], calls[6]])
        return false
    return true

func append_calls(target: ParameterAssignmentShared, typed: bool) -> Array:
    var direct: Variant = [7]
    var seed: int = 10
    var start: int = target.item_calls
    var first: int = target.append_direct(direct, seed) if typed else target.call(&"append_direct", direct, seed)
    var between: int = target.item_calls
    var computed: Variant = [7]
    var second: int = target.append_computed(computed, seed) if typed else target.call(&"append_computed", computed, seed)
    return [[first, direct, between - start], [second, computed, target.item_calls - between]]

func check_lifetime(target: ParameterAssignmentShared, typed: bool) -> bool:
    var first: RefCounted = RefCounted.new()
    var second: RefCounted = RefCounted.new()
    var boxed: Variant = first
    var first_id := first.get_instance_id()
    var second_id := second.get_instance_id()
    var first_count := first.get_reference_count()
    var second_count := second.get_reference_count()
    for repeat_index in range(4):
        for mode: int in range(4):
            var result: RefCounted = target.return_object(first, second, mode) if typed else target.call(&"return_object", first, second, mode)
            if first.get_instance_id() != first_id or second.get_instance_id() != second_id:
                push_error("Caller lost an object: typed=%s mode=%s" % [typed, mode])
                return false
            if (mode < 2 and result != first) or (mode == 2 and result != second) or (mode == 3 and result != null):
                push_error("Wrong object returned: typed=%s mode=%s" % [typed, mode])
                return false
            # A live return value would itself raise the count by one.
            result = null
            if first.get_reference_count() != first_count or second.get_reference_count() != second_count:
                push_error("Unbalanced object return: typed=%s mode=%s iteration=%s" % [typed, mode, repeat_index])
                return false
        var cleared: Variant = target.clear_box(boxed) if typed else target.call(&"clear_box", boxed)
        if cleared != null or boxed != first or boxed.get_instance_id() != first_id:
            push_error("Clearing a Variant parameter changed the caller or returned a non-null value.")
            return false
        cleared = null
        if first.get_reference_count() != first_count:
            push_error("Clearing the Variant unbalanced its RefCounted payload.")
            return false
    return true

func replacement_calls(target: ParameterAssignmentShared, typed: bool) -> Array:
    var items: Array = [7]
    var items_alias: Array = items
    var items_result: int = target.replace_array(items) if typed else target.call(&"replace_array", items)
    var mapping: Dictionary = {"key": 7}
    var mapping_alias: Dictionary = mapping
    var mapping_result: int = target.replace_dictionary(mapping) if typed else target.call(&"replace_dictionary", mapping)
    var resource: Resource = Resource.new()
    resource.resource_name = "seven"
    var resource_alias: Resource = resource
    var resource_result: Resource = target.replace_resource(resource) if typed else target.call(&"replace_resource", resource)
    var boxed: Variant = [7]
    var boxed_alias: Variant = boxed
    var boxed_result: int = target.replace_boxed_array(boxed) if typed else target.call(&"replace_boxed_array", boxed)
    var packed: PackedInt32Array = PackedInt32Array([7])
    var packed_alias: PackedInt32Array = packed
    var packed_result: int = target.replace_packed(packed) if typed else target.call(&"replace_packed", packed)
    var early: PackedInt32Array = PackedInt32Array([7])
    var early_result: Variant = target.overwrite_packed(early, true) if typed else target.call(&"overwrite_packed", early, true)
    var late: PackedInt32Array = PackedInt32Array([7])
    var late_result: Variant = target.overwrite_packed(late, false) if typed else target.call(&"overwrite_packed", late, false)
    return [
        [items_result, items, items_alias],
        [mapping_result, mapping, mapping_alias],
        [resource_result, resource, resource_alias],
        [boxed_result, boxed, boxed_alias],
        [packed_result, packed, packed_alias],
        [early_result, early],
        [late_result, late]
    ]
