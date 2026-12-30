class_name AccessorLiveAndSnapshot
extends Node2D

var a: Array[int] = [1]
var rows: Array = [[1]]
var v: Vector2

class Holder:
    var p: Vector2 = Vector2(1, 2)

var t: Transform3D
var r: Rect2
var points: Array[Vector2]
var holder: Holder
static var rect: Rect2

func change_transform() -> float:
    t = Transform3D(Basis(Vector3(2, 0, 0), Vector3(0, 2, 0), Vector3(0, 0, 2)), Vector3(8, 9, 10))
    return 2.0

func change_rect() -> float:
    r.size = Vector2(9, 9)
    rect.size = Vector2(9, 9)
    return 2.0

func swap_points() -> float:
    points = [Vector2(7, 8)]
    return 2.0

func swap_holder() -> float:
    holder = Holder.new()
    holder.p = Vector2(7, 8)
    return 2.0

func deep_targets() -> Array:
    var initial: Transform3D = Transform3D(Basis(), Vector3(1, 2, 3))
    t = initial
    t.origin.x += change_transform()
    var compound: Transform3D = t
    t = initial
    t.origin.x = change_transform()
    var plain: Transform3D = t
    t = initial
    self.t.origin.x += change_transform()
    r = Rect2(1, 2, 3, 4)
    r.position.x += change_rect()
    rect = Rect2(1, 2, 3, 4)
    rect.position.x += change_rect()
    points = [Vector2(1, 2)]
    var old: Array[Vector2] = points
    points[0].x += swap_points()
    var current: Vector2 = points[0]
    points = [Vector2(1, 2)]
    var outer: Array[Vector2] = points
    self.points[0].x += swap_points()
    holder = Holder.new()
    var first_holder: Holder = holder
    holder.p.x += swap_holder()
    return [compound.basis.x, compound.origin, plain.basis.x, plain.origin, t.basis.x, t.origin,
            r, rect, old[0], current, outer[0], points[0], first_holder.p, holder.p]

func replace() -> int:
    a = [2]
    return 9

func key() -> int:
    a = [2]
    return 0

func row_key() -> int:
    rows = [[2]]
    return 0

func move() -> float:
    v = Vector2(7, 8)
    position = Vector2(7, 8)
    return 2.0

func run() -> Array:
    var first: Array[int] = a
    a[0] = replace()
    var live: Array[int] = a
    a = [1]
    var second: Array[int] = a
    self.a[0] = replace()
    var frozen: Array[int] = a
    a = [1]
    var third: Array[int] = a
    a[key()] += 7
    var late: Array[int] = a
    a = [1]
    var fourth: Array[int] = a
    self.a[key()] += 7
    var early: Array[int] = a
    a = [1]
    var read: int = a[key()]
    var h: AccessorLiveAndSnapshot = self
    a = [1]
    var fifth: Array[int] = a
    h.a[0] = replace()
    var bound: Array[int] = a
    var d: Variant = self
    a = [1]
    var sixth: Array[int] = a
    d.a[0] = replace()
    var dynamic_result: Array[int] = a
    var old_rows: Array = rows
    rows[row_key()].append(7)
    var new_rows: Array = rows
    rows = [[1]]
    var self_rows: Array = rows
    self.rows[row_key()].append(7)
    v = Vector2(3, 4)
    v.x += move()
    var live_v: Vector2 = v
    v = Vector2(3, 4)
    self.v.x += move()
    var frozen_v: Vector2 = v
    position = Vector2(3, 4)
    position.x += move()
    return [first, live, second, frozen, third, late, fourth, early, read,
            fifth, bound, sixth, dynamic_result, old_rows, new_rows, self_rows, rows, live_v, frozen_v, position, deep_targets()]
