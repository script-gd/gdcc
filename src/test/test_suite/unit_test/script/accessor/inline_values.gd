class_name AccessorInlineValues
extends Node

class Box:
    var value: int = 1

var trace: String = ""
var p: Vector2 = Vector2(1, 2):
    get:
        trace += "g"
        return p
    set(v):
        trace += "s"
        p = v
var a: Array = [1]:
    get:
        trace += "g"
        return a
    set(v):
        trace += "s"
        a = v
var mapping: Dictionary[String, int] = {"x": 1}:
    get:
        trace += "g"
        return mapping
    set(v):
        trace += "s"
        mapping = v
var box: Box = Box.new():
    get:
        trace += "g"
        return box
    set(v):
        trace += "s"
        box = v
var points: Array[Vector2] = [Vector2(1, 2)]:
    get:
        trace += "g"
        return points
    set(v):
        trace += "s"
        points = v
var item: Variant:
    get:
        trace += "g"
        return item
    set(v):
        trace += "s"
        item = v

func swap() -> int:
    a = [9]
    return 7

func run() -> Array:
    var dynamic: Variant = self
    dynamic["p"].x += 2
    dynamic["a"][0] += 3
    # Snapshot before the inspection reads below add their own getter calls.
    var calls: String = trace
    var indexed: Array = [calls, p, a]
    trace = ""
    p = Vector2(2, 3)
    p += Vector2(1, 2)
    a = [2]
    a += [3]
    var direct: String = trace

    trace = ""
    p.x += 1.0
    dynamic.p[1] = 9.0
    a[0] = 7
    a.append(4)
    mapping["x"] += 1
    box.value = 8
    points[0].x += 2.0
    calls = trace
    var typed: Array = [calls, p, a.duplicate(), mapping["x"], box.value, points[0]]

    trace = ""
    dynamic.p.x += 1
    dynamic.a[0] = 9
    dynamic.a.append(5)
    calls = trace
    var named: Array = [calls, p, a]
    item = Vector2(3, 4)
    trace = ""
    item.x += 2
    calls = trace
    var vector: Array = [calls, item]
    item = [1]
    trace = ""
    item[0] = 8
    calls = trace
    var shared: Array = [calls, item]

    a = [1]
    var old: Array = a
    trace = ""
    self.a[0] = swap()
    calls = trace
    return [indexed, direct, typed, named, vector, shared, [calls, old, a]]
