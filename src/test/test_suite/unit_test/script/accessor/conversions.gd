class_name AccessorConversions
extends Node

var fraction: float = -2.7
var rounded: int: get = read_fraction, set = put_float
var wide: float: get = read_int, set = put_int
var loose: int: get = fetch, set = save
var payload: Variant: get = read_int, set = put_int
var point: Vector2: get = read_point
var vector: Vector3i: set = put_vector
var label: String: get = read_label, set = put_label
var key: StringName: get = read_key, set = put_key
var values: Array[int]: set = put_values
var trace: Array = []
var loose_value: Variant = -2.7

func read_fraction() -> float:
    return fraction

func put_float(v: float) -> void:
    trace.append(v)

func read_int() -> int:
    return 4

func put_int(v: int) -> void:
    trace.append(v)

func fetch():
    return loose_value

func save(v):
    trace.append(v)
    return "discarded"

func read_point() -> Vector2i:
    return Vector2i(2, 3)

func put_vector(v: Vector3) -> void:
    trace.append(v)

func read_label() -> StringName:
    return &"label"

func put_label(v: StringName) -> String:
    trace.append(v)
    return "discarded"

func read_key() -> String:
    return "key"

func put_key(v: String) -> void:
    trace.append(v)

func put_values(v: Array) -> void:
    v.append(6)

func run() -> Array:
    var result: Array = [rounded, get("rounded"), wide, loose, payload, point, label, key]
    fraction = 2.7
    result.append(rounded)
    rounded = 3
    wide = -2.7
    set("wide", 2.7)
    loose = 7
    var bad: Variant = "bad"
    loose = bad
    payload = -2.7
    vector = Vector3i(4, 5, 6)
    label = "ok"
    key = &"hello"
    var shared: Array[int] = [5]
    values = shared
    return [result, trace, shared]
