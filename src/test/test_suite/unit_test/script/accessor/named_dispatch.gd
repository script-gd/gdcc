class_name AccessorNamedDispatch
extends Node

class Base:
    var trace: String = ""
    var x: int: get = get_x, set = set_x

    func get_x() -> int:
        trace += "b"
        return x + 100

    func set_x(v: int) -> void:
        trace += "s"
        x = v + 1

    func via_bare_name(v: int) -> int:
        x = v
        return x

class Derived extends Base:
    func get_x() -> int:
        trace += "d"
        return x + 10

    func set_x(v: int) -> void:
        trace += "p"
        if v < 10:
            x = v + 2
        else:
            super.set_x(v)

class Leaf extends Derived:
    pass

func exercise(child: Derived) -> Array:
    var base: Base = child
    base.x = 2
    var values: Array = [base.x, child.x, base.get("x")]
    base.set("x", 3)
    values.append(base.x)
    values.append(base.via_bare_name(11))
    child.set_x(7)
    values.append(child.get_x())
    values.append(base.trace)
    return values

func run() -> Array:
    var derived: Array = exercise(Derived.new())
    var leaf: Leaf = Leaf.new()
    var inherited: Array = exercise(leaf)
    leaf.x = 8
    var final_value: int = leaf.x
    return [derived, inherited, final_value, leaf.trace]
