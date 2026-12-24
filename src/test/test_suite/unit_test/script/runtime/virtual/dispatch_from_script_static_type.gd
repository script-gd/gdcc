class_name DispatchFromScript
extends Node

class Base extends Node:
    var ready_total: int = 0
    var frames: int = 0
    var initialized: int = 0

    func _init() -> void:
        initialized = 1

    func score(value: int = 10) -> int:
        return value + 1

    func work(value: int = 10) -> Variant:
        if value < 0:
            await get_tree().process_frame
        return value + 2

    func _ready() -> void:
        ready_total += 1

    func _process(_delta: float) -> void:
        frames += 1

class Mid extends Base:
    func score(value: int = 20) -> int:
        return value + 20

    func _ready() -> void:
        ready_total += 10

class Leaf extends Mid:
    @onready var stamp: int = 7

    func score(value: int = 30) -> int:
        return value + 100

    func work(value: int = 40) -> Variant:
        if value < 0:
            await get_tree().process_frame
        return value + 200

    func _process(_delta: float) -> void:
        frames += 100

    func own() -> int:
        return 42

class Sibling extends Base:
    func other() -> int:
        return 8
