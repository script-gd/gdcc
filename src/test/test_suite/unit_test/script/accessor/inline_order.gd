class_name AccessorInlineOrder
extends Node

var trace: String = ""
var n: int = 1:
    get:
        trace += "g"
        return n
    set(v):
        trace += "s"
        n = v
var point: Vector2 = Vector2(1, 2):
    get:
        trace += "g"
        return point
    set(v):
        trace += "s"
        point = v
var items: Array[int] = [1]:
    get:
        trace += "g"
        return items
    set(v):
        trace += "s"
        items = v
var rows: Array = [[1]]:
    get:
        trace += "g"
        return rows

func obj() -> AccessorInlineOrder:
    trace += "o"
    return self

func rhs() -> int:
    trace += "r"
    return 2

func key() -> int:
    trace += "k"
    return 0

func take_trace() -> String:
    var result: String = trace
    trace = ""
    return result

func run() -> Array:
    obj().n += rhs()
    var entries: Array = [take_trace()]
    obj().point.x += float(rhs())
    entries.append(take_trace())
    obj().items[key()] += rhs()
    entries.append(take_trace())
    self.items[key()] = rhs()
    entries.append(take_trace())
    items[key()] = rhs()
    entries.append(take_trace())
    var bare: int = items[key()]
    entries.append(take_trace())
    var explicit: int = self.items[key()]
    entries.append(take_trace())
    self.rows[key()].append(7)
    entries.append(take_trace())
    return [entries, n, point, bare, explicit, rows]
