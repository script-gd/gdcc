class_name AccessorInlineEntry
extends Node

class Player:
    var trace: String = ""
    @export var hp: int = 1:
        get:
            trace += "g"
            return hp + 10
        set(v):
            trace += "s"
            v += 1
            hp = v

    func via_self() -> int:
        self.hp = 2
        return self.hp

class Child extends Player:
    func via_bare_name() -> int:
        hp = 3
        return hp

var held_trace: String = ""
var held: RefCounted:
    get:
        held_trace += "g"
        return held
    set(v):
        held_trace += "s"
        held = v

func run() -> Array:
    var child: Child = Child.new()
    var player: Player = child
    var result: Array = [player.via_self(), child.via_bare_name()]
    player.hp = 4
    result.append(player.hp)
    var dynamic: Variant = player
    dynamic.hp = 5
    result.append(dynamic.hp)
    dynamic["hp"] = 6
    result.append(dynamic["hp"])
    player.set("hp", 7)
    result.append(player.get("hp"))
    result.append(player.trace)
    result.append(player)
    return result
