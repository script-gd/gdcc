class_name AccessorPackedWriteback
extends Node

var payloads: Dictionary[float, PackedInt32Array] = {}
var points: Array[Vector2] = [Vector2(1, 2)]

func replace_attachment(s: RDPipelineColorBlendState, replacement: RDPipelineColorBlendStateAttachment) -> bool:
    s.attachments = [replacement]
    return true

func exact_receiver() -> bool:
    var s: RDPipelineColorBlendState = RDPipelineColorBlendState.new()
    var original: RDPipelineColorBlendStateAttachment = RDPipelineColorBlendStateAttachment.new()
    var replacement: RDPipelineColorBlendStateAttachment = RDPipelineColorBlendStateAttachment.new()
    s.attachments = [original]
    s.attachments[0].set_enable_blend(replace_attachment(s, replacement))
    var current: RDPipelineColorBlendStateAttachment = s.attachments[0]
    return current == replacement

func run() -> Array:
    var key: int = 2
    var original: PackedInt32Array = PackedInt32Array()
    original.push_back(3)
    payloads[key] = original
    var alias: PackedInt32Array = payloads[key]
    payloads[key].push_back(7)
    payloads[key][0] = 9
    var other: Array[Vector2] = points
    self.points[0].x += 2.0
    var poly: Polygon2D = Polygon2D.new()
    var initial: PackedVector2Array = PackedVector2Array()
    initial.push_back(Vector2(1, 2))
    poly.polygon = initial
    poly.polygon[0] = Vector2(3, 4)
    var typed: Vector2 = poly.polygon[0]
    var d: Variant = poly
    d.polygon[0] = Vector2(5, 6)
    var dynamic_value: Vector2 = poly.polygon[0]
    poly.free()
    return [original, alias, payloads[key], other[0], points[0], typed, dynamic_value, exact_receiver()]
