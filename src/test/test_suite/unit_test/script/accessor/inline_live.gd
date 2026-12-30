class_name AccessorInlineLive
extends Node

class WriteOnly:
    var trace: String = ""
    var a: Array[int] = [1]:
        set(v):
            trace += "s"
            a = v
    func swap() -> int:
        trace += "r"
        a = [2]
        return 9
    func run() -> Array:
        var old: Array[int] = a
        a[0] = swap()
        return [trace, old, a]

class ReadWrite:
    var trace: String = ""
    var inside: bool = false
    var a: Array[int] = [1]:
        get:
            trace += "g"
            if inside:
                a[0] = swap()
            return a
        set(v):
            trace += "s"
            a = v
    func swap() -> int:
        trace += "r"
        a = [2]
        return 9
    func run(in_getter: bool) -> Array:
        var old: Array[int] = a
        trace = ""
        inside = in_getter
        if not inside:
            a[0] = swap()
        var current: Array[int] = a
        return [trace, old, current]

static var stat: Array[int] = [1]
var rows: Array[int] = [1]
var trace: String = ""
var data: Array[int] = [1]:
    get:
        trace += "g"
        var item: int = data[raw_key()]
        return [item]
    set(v):
        trace += "s"
        data = v

func raw_key() -> int:
    trace += "k"
    data = [2]
    return 0

func key() -> int:
    rows = [2]
    return 0

func swap_stat() -> int:
    stat = [2]
    return 9

func run() -> Array:
    var old: Array[int] = stat
    self.stat[0] = swap_stat()
    var current: int = self.rows[key()]
    var read: Array[int] = data
    return [WriteOnly.new().run(), ReadWrite.new().run(true), ReadWrite.new().run(false),
            old, stat, current, trace, read]
