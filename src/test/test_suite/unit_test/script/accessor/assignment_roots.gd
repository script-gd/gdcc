class_name AccessorAssignmentRoots
extends Node

class LiveFields:
    var trace: String = ""
    var once: bool = true
    var write_only: Vector2 = Vector2(3, 4):
        set(v):
            trace += "s"
            if once:
                once = false
                write_only.x += replace_write_only()
            else:
                write_only = v
    var read_only: Vector2 = Vector2(3, 4):
        get:
            trace += "g"
            read_only.x += replace_read_only()
            return read_only
    var points: Array[Vector2] = [Vector2(1, 2)]:
        get:
            trace += "a"
            points[0].x += replace_points()
            return points
        set(v):
            trace += "b"
            points = v

    func replace_write_only() -> float:
        write_only = Vector2(7, 8)
        return 2.0

    func replace_read_only() -> float:
        read_only = Vector2(7, 8)
        return 2.0

    func replace_points() -> float:
        points = [Vector2(7, 8)]
        return 2.0

    func run() -> Array:
        write_only = Vector2()
        var value: Vector2 = read_only
        var changed: Array[Vector2] = points
        return [trace, write_only, value, changed[0]]

var trace: String = ""
var point: Vector2 = Vector2(3, 4):
    set(v):
        trace += "s"
        point = v
var boxed: Variant = Vector2(3, 4):
    set(v):
        trace += "b"
        boxed = v
var items: Variant = [3, 4]:
    set(v):
        trace += "a"
        items = v
var t: Transform3D = Transform3D(Basis(), Vector3(1, 2, 3)):
    get:
        trace += "g"
        t.origin.x += replace_transform()
        return t
    set(v):
        trace += "t"
        t = v
var named: Transform3D = Transform3D(Basis(), Vector3(1, 2, 3)): set = put

func put(v: Transform3D) -> void:
    trace += "n"
    named = v

func replace_transform() -> float:
    trace += "r"
    t = Transform3D(Basis(Vector3(2, 0, 0), Vector3(0, 2, 0), Vector3(0, 0, 2)), Vector3(8, 9, 10))
    return 2.0

func replace_named() -> float:
    trace += "r"
    named = Transform3D(Basis(Vector3(2, 0, 0), Vector3(0, 2, 0), Vector3(0, 0, 2)), Vector3(8, 9, 10))
    return 2.0

func replace_point() -> float:
    trace += "r"
    point = Vector2(7, 8)
    return 2.0

func replace_boxed() -> float:
    trace += "r"
    boxed = Vector2(7, 8)
    return 2.0

func replace_items() -> int:
    trace += "r"
    items = [7, 8]
    return 2

func key() -> int:
    trace += "k"
    point = Vector2(7, 8)
    return 0

func run() -> Array:
    point.x += replace_point()
    boxed.x += replace_boxed()
    var old: Variant = items
    items[0] += replace_items()
    var shallow: Array = [trace, point, boxed, old, items]

    trace = ""
    var current: Transform3D = t
    named.origin.x += replace_named()
    var deep: Array = [trace, current.basis.x, current.origin, named.basis.x, named.origin]

    trace = ""
    var dest: Array[Vector2] = [Vector2()]
    dest[key()] = point
    return [shallow, deep, trace, dest[0], LiveFields.new().run()]
