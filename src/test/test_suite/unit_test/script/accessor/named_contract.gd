class_name AccessorNamedContract
extends Node

class WithDefault:
    var trace: String = ""
    var x: int: set = put, get = read_x

    func put(v: int = 41) -> void:
        trace += "s"
        x = v

    func read_x() -> int:
        trace += "g"
        return x

class Untyped:
    var trace: String = ""
    var item: Variant: get = fetch, set = put

    func fetch():
        trace += "g"
        return item

    func put(value) -> void:
        trace += "s"
        item = value

class Shared:
    var trace: String = ""
    var x: int = 1: get = fetch, set = put
    var y: int = 2: get = fetch, set = put

    func fetch() -> int:
        trace += "g"
        return 10 * x + y

    func put(value: int) -> void:
        trace += "s"
        x = value
        y = value + 1

func run() -> Array:
    var target: WithDefault = WithDefault.new()
    target.x = 5
    var written: int = target.x
    target.put()
    var fallback: int = target.read_x()
    var dynamic: Untyped = Untyped.new()
    dynamic.item = "ok"
    var item: Variant = dynamic.item
    var pair: Shared = Shared.new()
    var values: Array = [pair.x]
    pair.y = 3
    values.append(pair.x)
    pair.x = 5
    values.append(pair.y)
    pair.put(7)
    values.append(pair.fetch())
    values.append(pair.trace)
    return [[written, fallback, target.trace], [item, dynamic.trace], values]
