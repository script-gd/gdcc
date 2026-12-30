class_name ParameterAssignmentEntries
extends Node

signal counted(value: int)
signal resume_function
signal resume_lambda

var assigned: int: set = store_value
var stored: int = -1
var store_calls: int = 0
var received: int = -1
var defaults: int = 0
var frames: int = 0
var last_delta: float = -1.0
var function_before: int = -1
var function_after: int = -1
var lambda_before: int = -1
var lambda_after: int = -1
var capture_before: int = -1
var capture_after: int = -1
var waiter_outer: int = -1

func snapshots(seed: int) -> Array:
    var before := func() -> int:
        return seed
    seed += 1
    var after := func() -> int:
        return seed
    var middle := func() -> Callable:
        return func() -> int:
            return seed
    seed += 1
    var inner: Callable = middle.call()
    return [before.call(), after.call(), seed, inner.call()]

func own_parameter(seed: int) -> Array:
    var cb := func(seed: int) -> int:
        seed += 1
        return seed
    var result: int = cb.call(seed)
    var unchanged: int = seed
    seed += 2
    return [result, unchanged, seed]

func later_local(seed: int) -> Array:
    seed += 1
    var cb := func() -> int:
        var offset: int = 2
        return seed + offset
    var offset: int = 40
    seed += 1
    return [cb.call(), offset, seed]

func capture_objects(value: RefCounted, other: RefCounted) -> Array:
    var before := func() -> RefCounted:
        return value
    value = other
    var after := func() -> RefCounted:
        return value
    return [before, after]

func next_default() -> int:
    defaults += 1
    return 7

func f(n: int = next_default()) -> int:
    n += 1
    return n

func internal_default() -> int:
    return f()

static func increment(n: int) -> int:
    n += 1
    return n

func receive_count(value: int) -> void:
    value += 1
    received = value

func store_value(value: int) -> void:
    store_calls += 1
    value += 1
    stored = value

func _process(delta: float) -> void:
    frames += 1
    delta = 0.0
    last_delta = delta

func wait_function(value: int) -> void:
    value += 1
    function_before = value
    await resume_function
    value += 1
    function_after = value

func make_waiter(snapshot: int) -> Callable:
    snapshot += 1
    var waiter := func(value: int) -> void:
        value += 1
        lambda_before = value
        capture_before = snapshot
        await resume_lambda
        value += 1
        lambda_after = value
        capture_after = snapshot
    snapshot += 1
    waiter_outer = snapshot
    return waiter

func synchronous() -> int:
    return 1

func immediate(value: int) -> int:
    value += 1
    var increment_by: int = await synchronous()
    value += increment_by
    return value

func internal_closures() -> Array:
    var outer: int = 7
    var outer_result: Array = snapshots(outer)
    var own: int = 7
    var own_result: Array = own_parameter(own)
    var later: int = 7
    var later_result: Array = later_local(later)
    return [[outer_result, outer], [own_result, own], [later_result, later]]
