class_name AccessorCallFailures
extends Node

var value: Variant = "bad"
var number: int: get = read_number
var item: Variant: set = put
var gets: int = 0
var sets: int = 0
var after: int = 0
var saved: int = -1
var token: RefCounted = RefCounted.new()

func read_number():
    gets += 1
    return value

func put(v: int) -> RefCounted:
    sets += 1
    saved = v
    return token

func internal_read() -> int:
    var n: int = number
    after += 1
    return n + 9

func internal_write(v: Variant) -> int:
    item = v
    after += 1
    return 9

func engine_read() -> int:
    var n: int = get("number")
    after += 1
    return n + 9

func engine_write(v: Variant) -> int:
    set("item", v)
    after += 1
    return 9

func sample(status: int) -> Array:
    return [status, gets, sets, after, saved]

func run() -> Array:
    var result: Array = []
    result.append(sample(internal_read()))
    result.append(sample(internal_write("bad")))
    result.append(sample(engine_read()))
    result.append(sample(engine_write("bad")))
    value = token
    result.append(sample(internal_read()))
    result.append(sample(engine_read()))
    value = 5.9
    result.append(sample(internal_read()))
    result.append(sample(internal_write(-2.7)))
    result.append(sample(engine_read()))
    result.append(sample(engine_write(8)))
    return result
