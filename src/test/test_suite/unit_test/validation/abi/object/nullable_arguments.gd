extends Node

var uninitialized: Resource

func _ready() -> void:
    var target := get_parent().get_node_or_null("__UNIT_TEST_TARGET_NODE_NAME__") as NullableObjectArguments
    if target == null:
        push_error("NullableObjectArguments node missing.")
        return

    # Exact types select the validated call. A literal null or call() would bypass ptrcall.
    var resource: Resource = null
    var obj: Object = null
    var node: Node = null
    var ref: RefCounted = null
    var peer: NullableObjectArguments = null
    if not target.resource_is_null(resource) or not target.resource_is_null(uninitialized):
        push_error("Expected null Resource arguments from both a local and an uninitialized member.")
        return
    if not target.object_is_null(obj) or not target.node_is_null(node) or not target.ref_is_null(ref):
        push_error("Expected null Object, Node and RefCounted arguments.")
        return
    if not target.peer_is_null(peer) or target.peer_is_null(target):
        push_error("The compiled class argument lost its null or live identity.")
        return
    if not target.check_second(71, resource) or not NullableObjectArguments.static_is_null(resource):
        push_error("A later or static object argument was not decoded correctly.")
        return
    if not target.default_is_null(resource):
        push_error("An explicit null must not be replaced by the default.")
        return

    var returned: Resource = target.echo(resource)
    if returned != null or not target.resource_is_null(returned):
        push_error("A null Resource did not round-trip.")
        return
    # A native OBJECT(null) supplies a real slot containing a null pointer, unlike NIL.
    var missing: Node = get_node_or_null(^"MissingNode")
    if typeof(missing) != TYPE_OBJECT or not target.node_is_null(missing):
        push_error("Expected an object slot containing a null Node.")
        return

    var live := Resource.new()
    if target.check_second(71, live):
        push_error("A live second argument was decoded as null.")
        return
    NullableObjectArguments.record_second(71, resource)
    if target.read_static_result() != 71:
        push_error("The static void method did not receive the supplied null.")
        return
    NullableObjectArguments.record_second(71, live)
    if target.read_static_result() != -71:
        push_error("The static void method did not receive the live argument.")
        return

    var count := live.get_reference_count()
    returned = target.echo(live)
    if returned != live or live.get_reference_count() != count + 1:
        push_error("A live object must be returned by identity with one new reference.")
        return
    returned = null
    if live.get_reference_count() != count:
        push_error("The wrapper retained a borrowed object argument.")
        return

    target.stored = live
    target.store(resource)
    if target.stored != null:
        push_error("The void method did not receive null.")
        return
    # Property assignment uses call_func; calling the generated setter directly exercises ptrcall.
    target.stored = live
    target._field_setter_stored(resource)
    if target.stored != null:
        push_error("The direct setter did not receive null.")
        return

    target.wait_for_signal(resource)
    if target.phase != 1:
        push_error("The coroutine did not suspend.")
        return
    target.resume_check.emit()
    if target.phase != 2:
        push_error("The coroutine did not preserve null across suspension.")
        return
    target.wait_for_signal(live)
    if target.phase != 1:
        push_error("The coroutine did not suspend with a live argument.")
        return
    target.resume_check.emit()
    if target.phase != 3:
        push_error("The coroutine lost its live argument across suspension.")
        return

    print("__UNIT_TEST_PASS_MARKER__")
