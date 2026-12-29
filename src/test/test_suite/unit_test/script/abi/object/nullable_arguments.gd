class_name NullableObjectArguments
extends Node

signal resume_check

static var static_result: int
var stored: Resource
var phase: int = 0

func resource_is_null(value: Resource) -> bool:
    return value == null

func object_is_null(value: Object) -> bool:
    return value == null

func node_is_null(value: Node) -> bool:
    return value == null

func ref_is_null(value: RefCounted) -> bool:
    return value == null

func peer_is_null(value: NullableObjectArguments) -> bool:
    return value == null

func check_second(number: int, value: Resource) -> bool:
    return number == 71 and value == null

static func static_is_null(value: Resource) -> bool:
    return value == null

static func record_second(number: int, value: Resource = Resource.new()) -> void:
    static_result = number if value == null else -number

func read_static_result() -> int:
    return static_result

func default_is_null(value: Resource = Resource.new()) -> bool:
    return value == null

func echo(value: Resource) -> Resource:
    return value

func store(value: Resource) -> void:
    stored = value

func wait_for_signal(value: Resource) -> void:
    phase = 1
    await resume_check
    phase = 2 if value == null else 3
