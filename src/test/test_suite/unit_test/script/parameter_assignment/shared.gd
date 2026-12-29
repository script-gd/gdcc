class_name ParameterAssignmentShared
extends Node

var item_calls: int = 0

func grow(p: PackedInt32Array) -> int:
    p[0] = 9
    p.append(10)
    return p.size()

func grow_internally() -> Array:
    var p: PackedInt32Array = PackedInt32Array([7])
    var result: int = grow(p)
    return [result, p]

func replace_array(p: Array) -> int:
    p[0] = 9
    p = [1]
    p[0] = 2
    return p[0]

func replace_dictionary(p: Dictionary) -> int:
    p["key"] = 9
    p = {}
    p["key"] = 2
    return p["key"]

func replace_resource(p: Resource) -> Resource:
    p.resource_name = "nine"
    p = Resource.new()
    p.resource_name = "two"
    return p

func replace_boxed_array(p: Variant) -> int:
    p[0] = 9
    p = [1]
    p[0] = 2
    return p[0]

func replace_packed(p: PackedInt32Array) -> int:
    p[0] = 9
    p = PackedInt32Array([1])
    p[0] = 2
    return p[0]

func overwrite_packed(value: PackedInt32Array, early: bool) -> Variant:
    if early:
        return value
    value = value
    var before: PackedInt32Array = value
    value = PackedInt32Array([2])
    return [before, value]

func next_item(seed: int) -> int:
    item_calls += 1
    return seed

func append_direct(p: Variant, seed: int) -> int:
    p.append(seed)
    return p.size()

func append_computed(p: Variant, seed: int) -> int:
    p.append(next_item(seed))
    return p.size()

func internal_appends() -> Array:
    var direct: Variant = [7]
    var seed: int = 10
    var start: int = item_calls
    var first: int = append_direct(direct, seed)
    var between: int = item_calls
    var computed: Variant = [7]
    var second: int = append_computed(computed, seed)
    return [[first, direct, between - start], [second, computed, item_calls - between]]

func return_object(value: RefCounted, other: RefCounted, mode: int) -> RefCounted:
    if mode == 0:
        return value
    value = value
    if mode == 1:
        return value
    value = other
    if mode == 2:
        return value
    value = null
    return value

func clear_box(value: Variant) -> Variant:
    value = null
    return value

func internal_replacements() -> Array:
    var items: Array = [7]
    var items_alias: Array = items
    var items_result: int = replace_array(items)
    var mapping: Dictionary = {"key": 7}
    var mapping_alias: Dictionary = mapping
    var mapping_result: int = replace_dictionary(mapping)
    var resource: Resource = Resource.new()
    resource.resource_name = "seven"
    var resource_alias: Resource = resource
    var resource_result: Resource = replace_resource(resource)
    var boxed: Variant = [7]
    var boxed_alias: Variant = boxed
    var boxed_result: int = replace_boxed_array(boxed)
    var packed: PackedInt32Array = PackedInt32Array([7])
    var packed_alias: PackedInt32Array = packed
    var packed_result: int = replace_packed(packed)
    var early: PackedInt32Array = PackedInt32Array([7])
    var early_result: Variant = overwrite_packed(early, true)
    var late: PackedInt32Array = PackedInt32Array([7])
    var late_result: Variant = overwrite_packed(late, false)
    return [
        [items_result, items, items_alias],
        [mapping_result, mapping, mapping_alias],
        [resource_result, resource, resource_alias],
        [boxed_result, boxed, boxed_alias],
        [packed_result, packed, packed_alias],
        [early_result, early],
        [late_result, late]
    ]
