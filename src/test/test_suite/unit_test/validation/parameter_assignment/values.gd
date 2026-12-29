extends Node

func _ready() -> void:
    var target := get_parent().get_node_or_null("__UNIT_TEST_TARGET_NODE_NAME__") as ParameterAssignmentValues
    if target == null:
        push_error("ParameterAssignmentValues node missing.")
        return

    var numbers := [[1, 7], [8, 7], [10, 7], [7, 7], [8, 7], [8, 7], [8, 7]]
    var replacements := [
        ["new", "old"], ["old", "old"], [["old", "new"], "old"],
        ["old", "old"], [["old", 42], "old"]
    ]
    var v := Vector2(7, 3)
    var t := Transform2D(0.0, v)
    var fields := [
        [1.0, v], [8.0, v], [1.0, t], [2.0, Basis.IDENTITY],
        [1.0, v], [1.0, v], [1.0, t]
    ]
    for typed: bool in [true, false]:
        var mode := "typed" if typed else "dynamic"
        if not check(mode + " numbers", number_calls(target, typed), numbers):
            return
        if not check(mode + " replacements", replacement_calls(target, typed), replacements):
            return
        if not check(mode + " fields", field_calls(target, typed), fields):
            return

    if not check("internal numbers", target.internal_numbers(), numbers):
        return
    if not check("internal replacements", target.internal_replacements(), replacements):
        return
    if not check("internal fields", target.internal_fields(), fields):
        return
    print("__UNIT_TEST_PASS_MARKER__")

func check(label: String, actual: Array, expected: Array) -> bool:
    if actual == expected:
        return true
    push_error("%s: got %s, expected %s" % [label, actual, expected])
    return false

# Direct calls like change_x use ptrcall with exact types. Variant and untyped parameters still use call.
func number_calls(target: ParameterAssignmentValues, typed: bool) -> Array:
    var assigned: int = 7
    var assigned_result: int = target.replace_number(assigned) if typed else target.call(&"replace_number", assigned)
    var added: int = 7
    var added_result: int = target.increment(added) if typed else target.call(&"increment", added)
    var looped: int = 7
    var looped_result: int = target.increment_three_times(looped) if typed else target.call(&"increment_three_times", looped)
    var early: int = 7
    var early_result: int = target.increment_unless_early(early, true) if typed else target.call(&"increment_unless_early", early, true)
    var late: int = 7
    var late_result: int = target.increment_unless_early(late, false) if typed else target.call(&"increment_unless_early", late, false)
    var boxed: Variant = 7
    var boxed_result: Variant = target.increment_variant(boxed) if typed else target.call(&"increment_variant", boxed)
    var untyped: Variant = 7
    var untyped_result: Variant = target.increment_untyped(untyped) if typed else target.call(&"increment_untyped", untyped)
    return [
        [assigned_result, assigned],
        [added_result, added],
        [looped_result, looped],
        [early_result, early],
        [late_result, late],
        [boxed_result, boxed],
        [untyped_result, untyped]
    ]

func replacement_calls(target: ParameterAssignmentValues, typed: bool) -> Array:
    var text: String = "old"
    var text_result: String = target.replace_string(text) if typed else target.call(&"replace_string", text)
    var early: String = "old"
    var early_result: Variant = target.overwrite_string(early, true) if typed else target.call(&"overwrite_string", early, true)
    var late: String = "old"
    var late_result: Variant = target.overwrite_string(late, false) if typed else target.call(&"overwrite_string", late, false)
    var boxed_early: Variant = "old"
    var boxed_early_result: Variant = target.overwrite_variant(boxed_early, true) if typed else target.call(&"overwrite_variant", boxed_early, true)
    var boxed_late: Variant = "old"
    var boxed_late_result: Variant = target.overwrite_variant(boxed_late, false) if typed else target.call(&"overwrite_variant", boxed_late, false)
    return [
        [text_result, text],
        [early_result, early],
        [late_result, late],
        [boxed_early_result, boxed_early],
        [boxed_late_result, boxed_late]
    ]

func field_calls(target: ParameterAssignmentValues, typed: bool) -> Array:
    var v: Vector2 = Vector2(7, 3)
    var v_result: float = target.change_x(v) if typed else target.call(&"change_x", v)
    var added: Vector2 = Vector2(7, 3)
    var added_result: float = target.add_x(added) if typed else target.call(&"add_x", added)
    var t: Transform2D = Transform2D(0.0, Vector2(7, 3))
    var t_result: float = target.change_origin(t) if typed else target.call(&"change_origin", t)
    var b: Basis = Basis.IDENTITY
    var b_result: float = target.change_basis(b) if typed else target.call(&"change_basis", b)
    var field: Variant = Vector2(7, 3)
    var field_result: float = target.change_dynamic_field(field) if typed else target.call(&"change_dynamic_field", field)
    var index: Variant = Vector2(7, 3)
    var index_result: float = target.change_dynamic_index(index) if typed else target.call(&"change_dynamic_index", index)
    var origin: Variant = Transform2D(0.0, Vector2(7, 3))
    var origin_result: float = target.change_dynamic_origin(origin) if typed else target.call(&"change_dynamic_origin", origin)
    return [
        [v_result, v],
        [added_result, added],
        [t_result, t],
        [b_result, b],
        [field_result, field],
        [index_result, index],
        [origin_result, origin]
    ]
