class_name CollisionBase
extends Node2D

static var last_init: int = 0

static func _static_init() -> void:
    last_init = 1
