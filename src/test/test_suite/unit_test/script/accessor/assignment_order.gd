class_name AccessorAssignmentOrder
extends Node

signal pulse(index: int)

var trace: String = ""
var n: int
var items: Array[int] = [3]

static var shared: int
var x: int

func change_field() -> int:
    x = 7
    shared = 7
    return 0

func direct_rhs(pick: bool) -> Array:
    var a: Array[int] = [0]
    var h: AccessorAssignmentOrder = self
    x = 3
    a[change_field()] = x
    var bare: int = a[0]
    x = 3
    a[change_field()] = self.x
    var explicit_self: int = a[0]
    x = 3
    a[change_field()] += x
    var compound: int = a[0]
    x = 3
    a[change_field()] += self.x
    var explicit_compound: int = a[0]
    x = 3
    a[change_field()] = h.x
    var peer: int = a[0]
    x = 3
    a[change_field()] = x + 0
    var expression: int = a[0]
    x = 3
    a[change_field()] = x if pick else 0
    var ternary: int = a[0]
    shared = 3
    a[change_field()] = shared
    return [bare, explicit_self, compound, explicit_compound, peer, expression, ternary, a[0]]

func wait_for_keys(a: Array[int]) -> void:
    a[await pulse] = x
    a[await pulse] += self.x

func suspended_rhs() -> Array:
    var a: Array[int] = [0]
    x = 3
    wait_for_keys(a)
    var before: int = a[0]
    x = 7
    pulse.emit(0)
    var first: int = a[0]
    x = 13
    pulse.emit(0)
    return [before, first, a[0]]

func obj() -> AccessorAssignmentOrder:
    trace += "o"
    return self

func rhs() -> int:
    trace += "r"
    n = 10
    return 2

func key() -> int:
    trace += "k"
    return 0

func inner_key() -> int:
    trace += "i"
    return 0

func run() -> Array:
    trace = ""
    n = 1
    obj().n += rhs()
    var after_n: int = n
    obj().items[key()] += rhs()
    var after_items: int = items[0]
    self.items[key()] = rhs()
    items[key()] = rhs()
    var local: Array[int] = [1]
    local[key()] += rhs()
    var nested: Array = [[0]]
    nested[inner_key()][key()] = rhs()
    return [trace, after_n, after_items, items[0], local[0], nested[0][0], direct_rhs(true), suspended_rhs()]
