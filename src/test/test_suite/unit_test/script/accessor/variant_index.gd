class_name AccessorVariantIndex
extends Node

var p: Variant = Vector2.ZERO: set = reject
var axes: Variant = Basis(): set = reject
var point: Variant = Vector2.ZERO: get = fetch, set = save
var gets: int = 0
var sets: int = 0
var keys: int = 0

func reject(v: int) -> void:
    sets += 100

func fetch() -> Vector2:
    gets += 1
    return point

func save(v: Vector2) -> void:
    sets += 1
    point = v

func key() -> int:
    keys += 1
    return 0

func leaf() -> int:
    self.p[key()] = 3.0
    return 9

func nested() -> int:
    self.axes[0].x = 3.0
    return 9

func dynamic_receiver() -> int:
    var alias: Variant = self
    alias.p[key()] = 3.0
    return 9

func run() -> Array:
    var result: Array = [leaf(), nested(), dynamic_receiver()]
    self.point[key()] += 3.0
    result.append(gets)
    result.append(sets)
    result.append(keys)
    result.append(point)
    return result
