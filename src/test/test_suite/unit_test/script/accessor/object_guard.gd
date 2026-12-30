class_name AccessorObjectGuard
extends Node

class A:
    pass

class B extends A:
    pass

var point: A: get = fetch, set = put
var boxed: Variant: get = fetch, set = put
var checked: B: get = fetch_variant
var object_value: B = B.new()
var source: Variant
var trace: String = ""

func fetch() -> B:
    return object_value

func fetch_variant():
    return source

func put(v: B) -> void:
    if v == null:
        trace += "n"
    else:
        trace += "b"

func write(a: A) -> int:
    point = a
    return 9

func write_box(a: Variant) -> int:
    boxed = a
    return 9

func read_checked() -> int:
    var result: B = checked
    if result == null:
        return 5
    return 9

func read_box() -> bool:
    var raw: Variant = boxed
    var result: B = raw
    return result == object_value

func run() -> Array:
    var a: A = A.new()
    var b: B = B.new()
    var result: Array = [write(b), write(null), write(a), write(b), write_box(a), write_box(null), write_box(b)]
    set("point", a)
    set("point", b)
    result.append(trace)
    result.append(point == object_value)
    source = a
    result.append(read_checked())
    source = null
    result.append(read_checked())
    source = b
    result.append(read_checked())
    result.append(read_box())
    return result
