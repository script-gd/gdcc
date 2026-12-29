class_name ParameterAssignmentValues
extends Node

func replace_number(n: int) -> int:
    n = 1
    return n

func increment(n: int) -> int:
    n += 1
    return n

func increment_three_times(n: int) -> int:
    for i in range(3):
        n += 1
    return n

func increment_unless_early(n: int, early: bool) -> int:
    if early:
        return n
    n += 1
    return n

func replace_string(value: String) -> String:
    value = "new"
    return value

func increment_variant(n: Variant) -> Variant:
    n += 1
    return n

func increment_untyped(n):
    n += 1
    return n

func overwrite_string(value: String, early: bool) -> Variant:
    if early:
        return value
    value = value
    var before: String = value
    value = "new"
    return [before, value]

func overwrite_variant(value: Variant, early: bool) -> Variant:
    if early:
        return value
    value = value
    var before: Variant = value
    value = 42
    return [before, value]

func change_x(v: Vector2) -> float:
    v.x = 1.0
    return v.x

func add_x(v: Vector2) -> float:
    v.x += 1.0
    return v.x

func change_origin(t: Transform2D) -> float:
    t.origin.x = 1.0
    return t.origin.x

func change_basis(b: Basis) -> float:
    b.x.x = 2.0
    return b.x.x

func change_dynamic_field(p: Variant) -> float:
    p.x = 1.0
    return p.x

func change_dynamic_index(p: Variant) -> float:
    p[0] = 1.0
    return p[0]

func change_dynamic_origin(p: Variant) -> float:
    p.origin.x = 1.0
    return p.origin.x

func internal_numbers() -> Array:
    var assigned: int = 7
    var assigned_result: int = replace_number(assigned)
    var added: int = 7
    var added_result: int = increment(added)
    var looped: int = 7
    var looped_result: int = increment_three_times(looped)
    var early: int = 7
    var early_result: int = increment_unless_early(early, true)
    var late: int = 7
    var late_result: int = increment_unless_early(late, false)
    var boxed: Variant = 7
    var boxed_result: Variant = increment_variant(boxed)
    var untyped: Variant = 7
    var untyped_result: Variant = increment_untyped(untyped)
    return [
        [assigned_result, assigned],
        [added_result, added],
        [looped_result, looped],
        [early_result, early],
        [late_result, late],
        [boxed_result, boxed],
        [untyped_result, untyped]
    ]

func internal_replacements() -> Array:
    var text: String = "old"
    var text_result: String = replace_string(text)
    var early: String = "old"
    var early_result: Variant = overwrite_string(early, true)
    var late: String = "old"
    var late_result: Variant = overwrite_string(late, false)
    var boxed_early: Variant = "old"
    var boxed_early_result: Variant = overwrite_variant(boxed_early, true)
    var boxed_late: Variant = "old"
    var boxed_late_result: Variant = overwrite_variant(boxed_late, false)
    return [
        [text_result, text],
        [early_result, early],
        [late_result, late],
        [boxed_early_result, boxed_early],
        [boxed_late_result, boxed_late]
    ]

func internal_fields() -> Array:
    var v: Vector2 = Vector2(7, 3)
    var v_result: float = change_x(v)
    var added: Vector2 = Vector2(7, 3)
    var added_result: float = add_x(added)
    var t: Transform2D = Transform2D(0.0, Vector2(7, 3))
    var t_result: float = change_origin(t)
    var b: Basis = Basis.IDENTITY
    var b_result: float = change_basis(b)
    var field: Variant = Vector2(7, 3)
    var field_result: float = change_dynamic_field(field)
    var index: Variant = Vector2(7, 3)
    var index_result: float = change_dynamic_index(index)
    var origin: Variant = Transform2D(0.0, Vector2(7, 3))
    var origin_result: float = change_dynamic_origin(origin)
    return [
        [v_result, v],
        [added_result, added],
        [t_result, t],
        [b_result, b],
        [field_result, field],
        [index_result, index],
        [origin_result, origin]
    ]
