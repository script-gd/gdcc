class_name CollisionChild
extends CollisionBase

static func _static_init() -> void:
    CollisionBase.last_init = 2

static func direct_init() -> int:
    CollisionChild._static_init()
    return CollisionBase.last_init

static func last_initializer() -> int:
    return CollisionBase.last_init

func get_index() -> int:
    return 11

func draw_ellipse() -> int:
    return 12

func position() -> int:
    return 13

func ready() -> int:
    return 14

func NOTIFICATION_READY() -> int:
    return 15

func ProcessMode() -> int:
    return 16

func PROCESS_MODE_INHERIT() -> int:
    return 17

func direct() -> Array:
    return [self.get_index(), self.draw_ellipse(), self.position(), self.ready(),
            self.NOTIFICATION_READY(), self.ProcessMode(), self.PROCESS_MODE_INHERIT()]

func by_name(method: StringName) -> Variant:
    return self.call(method)
