class_name AccessorStaticConversion
extends Node

class C:
    static var x: int: get = fraction, set = accept_float
    static var number: int: get = read_number
    static var item: Variant: set = put
    static var value: Variant
    static var token: RefCounted = RefCounted.new()
    static var gets: int
    static var sets: int
    static var after: int
    static var saved: int = -1
    static var real: float

    static func fraction() -> float:
        return -2.7

    static func accept_float(v: float) -> RefCounted:
        real = v
        return token

    static func read_number() -> Variant:
        gets += 1
        return value

    static func put(v: int) -> RefCounted:
        sets += 1
        saved = v
        return token

func token() -> RefCounted:
    return C.token

func probe_read() -> int:
    var number: int = C.number
    C.after += 1
    return number + 9

func probe_write(v: Variant) -> int:
    C.item = v
    C.after += 1
    return 9

func sample(status: int) -> Array:
    return [status, C.gets, C.sets, C.after, C.saved]

func read_bad() -> Array:
    C.value = C.token
    var result: Array = sample(probe_read())
    C.value = null
    return result

func write_bad() -> Array:
    return sample(probe_write(C.token))

func run() -> Array:
    C.x = 3
    C.value = 5.9
    var read: Array = sample(probe_read())
    var written: Array = sample(probe_write(-2.7))
    return [C.x, C.real, read, written]
