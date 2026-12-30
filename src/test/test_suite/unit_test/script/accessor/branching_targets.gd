class_name AccessorBranchingTargets
extends Node

var flags: Dictionary[bool, bool] = {}
var log_text: String = ""
var v: Vector2

func tick(tag: String, result: bool) -> bool:
    log_text += tag
    return result

func reset_vector() -> float:
    v = Vector2(7, 8)
    return 2.0

func run() -> Array:
    var i: int = 0
    v = Vector2(3, 4)
    while i < 2:
        var second: bool = i == 1
        self.flags[second and tick("k", true)] = second or tick("r", false)
        self.v.x += reset_vector() if second else 3.0
        i += 1
    var before: Array = [flags[false], flags[true]]
    self.flags[tick("t", true) if i == 2 else tick("f", false)] = tick("v", false) if i > 0 else tick("x", true)
    return [log_text, before, flags[true], v]
