class_name AccessorInlineInitialization
extends Node

class HpNode extends Node:
    var trace: String = ""
    var hp: int = 7:
        get:
            trace += "g"
            return hp + 30

class Host extends Node:
    var trace: String = ""
    var automatic: int:
        set(v):
            trace += "a"
            automatic = v
    @export var initial: int = 4:
        set(v):
            trace += "i"
            initial = v
    @onready var observed: int = ($Child as HpNode).hp:
        set(v):
            trace += "o"
            observed = v

    func values() -> Array:
        return [trace, automatic, initial, observed]

func run() -> Array:
    var host: Host = Host.new()
    var child: HpNode = HpNode.new()
    child.name = "Child"
    host.add_child(child)
    add_child(host)
    var before: Array = [host.values(), child.trace]
    host.set("initial", 6)
    host.observed = 9
    host.automatic = 11
    var after: Array = [host.values(), child.trace]
    host.free()
    return [before, after]
