class_name IndexReadLifetime
extends Node

var cached: Variant
var successful_reads: int = 0

func remember(node: Node) -> void:
    cached = node

func by_name() -> Variant:
    return cached.name

func by_key() -> Variant:
    return cached[&"name"]

func first(items: Array) -> PackedByteArray:
    var arr: Array[PackedByteArray] = items as Array[PackedByteArray]
    var v: PackedByteArray = arr[0]
    successful_reads += 1
    return v
