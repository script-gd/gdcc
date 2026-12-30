class_name AccessorInlineReentry
extends Node

class Counter:
    var trace: String = ""
    var operation: String = ""
    var peer: Counter
    var x: int = 1:
        get:
            trace += "g"
            # Consume the operation before a nested access calls this getter again.
            var action: String = operation
            operation = ""
            if action == "compound":
                self.x += 1
            elif action == "assign":
                self.x = 5
            elif action == "bare":
                x = 6
            elif action == "peer":
                peer.x = peer.x + 7
            elif action == "alias":
                var me: Counter = self
                me.x = me.x + 6
            elif action == "closure":
                var increment := func() -> void:
                    x = x + 8
                increment.call()
            elif action == "engine":
                set("x", get("x") + 9)
            elif action == "helper":
                increment_helper()
            return x
        set(v):
            trace += "s"
            if operation == "read":
                x = x + v
            else:
                x = v

    func increment_helper() -> void:
        x = x + 10

    func measure(action: String) -> Array:
        operation = action
        if action == "read":
            x = 11
        var result: int = x
        return [trace, result]

var trace: String = ""
var point: Vector2 = Vector2(1, 2):
    get:
        trace += "g"
        point.y = 4
        return point
    set(v):
        trace += "s"
        point = v
var pos: Vector2 = Vector2(1, 2):
    get:
        trace += "g"
        return pos
    set(v):
        trace += "s"
        if v.x > 0.0:
            self.pos.x = 0.0
        else:
            pos = v
var nested: bool = false
var arr: Array[int] = [3]:
    get:
        trace += "a"
        if arr.size() == 1:
            arr.append(arr[0] + 1)
        return arr
    set(v):
        trace += "b"
        self.arr[0] += 1
var other: Array[int] = [1]:
    get:
        trace += "a"
        if not nested:
            nested = true
            self.other[0] = 9
        return other

func run() -> Array:
    var result: Array = []
    for action in ["compound", "assign", "bare", "read", "alias", "closure", "engine", "helper"]:
        result.append(Counter.new().measure(action))
    var current: Counter = Counter.new()
    current.peer = Counter.new()
    result.append(current.measure("peer"))
    result.append(current.peer.measure(""))
    var point_value: Vector2 = point
    result.append([trace, point_value])
    trace = ""
    pos = Vector2(2, 3)
    var position_value: Vector2 = pos
    result.append([trace, position_value])
    trace = ""
    arr = [9]
    var first: Array[int] = arr
    result.append([trace, first])
    trace = ""
    var second: Array[int] = other
    result.append([trace, second])
    return result
