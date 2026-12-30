class_name AccessorInlinePacked
extends Node

var trace: String = ""
var data: PackedInt32Array = PackedInt32Array([1]):
    get:
        trace += "g"
        return data
    set(v):
        trace += "s"
        data = v

func run() -> Array:
    data[0] = 3
    var direct: String = trace
    trace = ""
    self.data[0] += 7
    var compound: String = trace
    trace = ""
    data.append(8)
    var method: String = trace
    return [direct, compound, method, data]
