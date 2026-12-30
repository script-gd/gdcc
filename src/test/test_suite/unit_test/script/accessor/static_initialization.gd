class_name AccessorStaticInitialization
extends Node

class Base:
    static var trace: String = ""
    static var seed: int = 5:
        get:
            trace += "g"
            return seed + 10
        set(v):
            trace += "s"
            seed = v
    static var same: int = seed

class Child extends Base:
    static var own: int = Base.seed:
        set(v):
            trace += "S"
            own = v
    static var early: int = read_later()
    static var later: int = 6:
        get:
            trace += "l"
            return later + 20
    static var plain: int:
        set(v):
            trace += "p"
            plain = v

    static func read_later() -> int:
        return later

func run() -> Array:
    var result: Array = [Base.same, Child.own, Child.early, Child.plain, Base.trace]
    Child.own = 4
    Child.plain = 8
    Child.later = 7
    result.append([Child.own, Child.plain, Child.later])
    result.append(Base.trace)
    return result
