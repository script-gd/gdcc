class_name AccessorContainerGuards
extends Node

var source: Variant
var numbers: Array[int]: get = fetch
var table: Dictionary[String, int]: get = fetch
var packed: PackedInt32Array: get = fetch
var target: Variant: set = put
var plain: Variant: set = put_plain
var received: int = 0
var calls: int = 0

func fetch():
    calls += 1
    return source

func put(v: Array[int]) -> void:
    received += v.size()

func put_plain(v: Array) -> void:
    received += v.size()

func write(v: Variant) -> int:
    target = v
    return 9

func read_packed() -> int:
    var result: PackedInt32Array = packed
    return result.size() + 9

func run() -> Array:
    var values: Array[int] = [4]
    var other: Array[float] = [2.0]
    var data: Dictionary[String, int] = {"a": 5}
    var wrong: Dictionary[String, float] = {"a": 5.0}
    var list: Array = [3]
    var result: Array = [write(list), write(other), write(values)]
    plain = values
    result.append(received)
    source = list
    result.append(read_packed())
    result.append(get("packed"))
    result.append(get("numbers"))
    source = wrong
    result.append(get("table"))
    source = PackedInt32Array([6])
    result.append(read_packed())
    source = values
    result.append(numbers)
    source = data
    result.append(table)
    result.append(calls)
    return result
