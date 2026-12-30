class_name AccessorStaticOrder
extends Node

class C:
    static var trace: String = ""
    static var plain: Array[int] = [1]
    static var data: Array[int] = [1]:
        get:
            trace += "G"
            return data

    static var n: int = 1:
        get:
            trace += "g"
            return n
        set(v):
            trace += "s"
            n = v

    static var p: Vector2 = Vector2(3, 4):
        get:
            trace += "p"
            if in_get:
                p.x += 2.0
            return p
        set(v):
            trace += "P"
            if in_set:
                p.x = v.x
            else:
                p = v
    static var in_get: bool = false
    static var in_set: bool = false

    static var items: Variant = []:
        get:
            trace += "i"
            return items
        set(v):
            trace += "I"
            items = v

    static var numbers: Array[int] = [1]:
        get:
            trace += "a"
            return numbers
        set(v):
            trace += "A"
            numbers = v

    static func key() -> int:
        trace += "K"
        plain = [2]
        data = [2]
        return 0

    static func reset() -> void:
        plain = [1]
        data = [1]
        trace = ""

    func snapshots(h: C) -> Array:
        var values: Array = []
        reset()
        values.append([plain[key()], trace])
        reset()
        values.append([C.plain[C.key()], trace])
        reset()
        values.append([self.plain[C.key()], trace])
        reset()
        values.append([h.plain[C.key()], trace])
        reset()
        values.append([data[key()], trace])
        reset()
        values.append([C.data[C.key()], trace])
        reset()
        values.append([self.data[C.key()], trace])
        reset()
        values.append([h.data[C.key()], trace])
        return values

    static func rhs() -> int:
        trace += "r"
        return 2

    static func step() -> float:
        trace += "r"
        return 2.0

    static func owner() -> C:
        trace += "o"
        return C.new()

    static func exercise() -> Array:
        var values: Array = []
        trace = ""
        n += rhs()
        C.n += C.rhs()
        C.owner().n += C.rhs()
        values.append(trace)
        values.append(n)
        trace = ""
        C.p.x += 2.0
        values.append(trace)
        values.append(p)
        trace = ""
        C.p.x += C.step()
        values.append(trace)
        values.append(p)
        trace = ""
        in_get = true
        values.append(p)
        in_get = false
        values.append(trace)
        trace = ""
        in_set = true
        p = Vector2(1, 8)
        in_set = false
        values.append(trace)
        values.append(p)
        trace = ""
        items.append(7)
        C.items.append(9)
        values.append(trace)
        values.append(items)
        trace = ""
        numbers[key()] += rhs()
        values.append(trace)
        values.append(numbers)
        return values

func run() -> Array:
    var h: C = C.new()
    return [h.snapshots(h), C.exercise()]
