class_name AccessorMethodReceivers
extends Node

signal pulse

var trace: String = ""
var inspect_write: bool = false
var p: Variant = Vector2(3, 4):
    get:
        trace += "g"
        return p
    set(v):
        trace += "s"
        if inspect_write:
            inspect_write = false
            self.p.length()
        p = v

var plain: Variant = Vector2(1, 0)
var cb: Callable:
    get:
        trace += "c"
        return on_pulse
    set(v):
        trace += "C"
        cb = v
var sig: Signal:
    get:
        trace += "e"
        return pulse
    set(v):
        trace += "E"
        sig = v

func on_pulse() -> void:
    trace += "f"

func replace() -> Vector2:
    trace += "r"
    plain = Vector2(0, 1)
    return Vector2(1, 1)

func run() -> Array:
    var d: Variant = self
    var first: float = p.length()
    var second: float = d.p.length()
    inspect_write = true
    p = Rect2(6, 8, 1, 2)
    var third: float = p.position.length()
    var dot: float = plain.dot(replace())
    var methods: Array = [trace, first, second, third, dot, plain]

    trace = ""
    var bound: Callable = cb.bindv([])
    sig.connect(bound)
    pulse.emit()
    sig.disconnect(bound)
    pulse.emit()
    return [methods, trace]
