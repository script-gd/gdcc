class_name SignalNullReceiverSmoke
extends Node

signal pinged

func copy_from_null() -> Signal:
    var other: SignalNullReceiverSmoke = null
    var result := other.pinged
    print("null receiver continued")
    return result

func copy_from_freed() -> Signal:
    var other := Node.new()
    other.free()
    var result := other.ready
    print("freed receiver continued")
    return result
