class_name AccessorStaticRoutes
extends Node

class C:
    static var holder: C
    static var point: Vector2
    static var seen: int

    static func get_holder() -> C:
        seen += 1
        return holder

    static var p: Vector2 = Vector2(3, 4)
    static var v: Variant
    static var a: Array[int] = [1]

    static func append_bare() -> void:
        v.append(9)

    static func swap() -> int:
        a = [2]
        return 9

    static func write_bare() -> void:
        a[0] = swap()

func run() -> Array:
    C.holder = C.new()
    C.get_holder().point = Vector2(1, 2)
    C.holder.point += Vector2(3, 4)
    var point: Vector2 = C.point
    var intact: bool = C.holder != null
    C.holder = null
    C.p.x += 2.0
    C.v = []
    C.v.append(7)
    C.append_bare()
    var first: Array[int] = C.a
    C.write_bare()
    var after_bare: Array[int] = C.a
    C.a = [1]
    var second: Array[int] = C.a
    C.a[0] = C.swap()
    return [C.p, C.v, first, after_bare, second, C.a, point, C.seen, intact]
