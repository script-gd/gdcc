class_name AccessorAdapterDispatch
extends Node2D

class Base:
    var saved: int = 0
    var n: int: get = read_n, set = put
    var token: RefCounted = RefCounted.new()
    var sink: int: set = discard_value
    var checked: int: get = read_checked
    var item: Variant: set = discard_value
    var reads: int = 0
    var writes: int = 0

    func read_checked() -> Variant:
        return -1

    func read_n() -> float:
        return 0.0

    func put(v: float) -> void:
        saved = 1

    func discard_value(v: int) -> RefCounted:
        return token

    func references() -> int:
        return token.get_reference_count()

class Child extends Base:
    func read_checked() -> Variant:
        reads += 1
        if reads <= 2:
            return token
        return 11

    func read_n() -> float:
        return float(saved) + 0.7

    func put(v: float) -> void:
        saved = int(v) + 10

    func discard_value(v: int) -> RefCounted:
        writes += 1
        saved += v
        return token

var shown: bool: get = visible, set = NOTIFICATION_READY
var trace: String = ""

func visible() -> bool:
    trace += "g"
    return shown

func NOTIFICATION_READY(v: bool) -> void:
    trace += "s"
    shown = v

func internal_read(base: Base) -> int:
    var value: int = base.checked
    return value + 1

func internal_write(base: Base, value: Variant) -> int:
    base.item = value
    return 9

func run() -> Array:
    var base: Base = Child.new()
    base.n = 3
    var first: int = base.n
    base.set("n", 5)
    var second: Variant = base.get("n")
    var before: int = base.references()
    base.sink = 2
    base.set("sink", 3)
    set("shown", true)
    var actual: Variant = get("shown")
    var result: Array = [first, second, base.saved, base.references() - before, actual, trace]
    result.append([internal_read(base), base.get("checked"), internal_write(base, "bad")])
    base.set("item", "bad")
    result.append([base.reads, base.writes, base.saved, base.references() - before])
    result.append([internal_read(base), base.get("checked"), internal_write(base, 4)])
    base.set("item", 5)
    result.append([base.reads, base.writes, base.saved, base.references() - before])
    return result
