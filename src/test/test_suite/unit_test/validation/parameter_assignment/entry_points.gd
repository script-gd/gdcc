extends Node

func _ready() -> void:
    var target := get_parent().get_node_or_null("__UNIT_TEST_TARGET_NODE_NAME__") as ParameterAssignmentEntries
    if target == null:
        push_error("ParameterAssignmentEntries node missing.")
        return

    var expected := [[[7, 8, 9, 8], 7], [[8, 7, 9], 7], [[10, 40, 9], 7]]
    for typed: bool in [true, false]:
        var actual := closure_calls(target, typed)
        if actual != expected:
            push_error("Wrong snapshot or shadowed value: typed=%s result=%s" % [typed, actual])
            return
    if target.internal_closures() != expected:
        push_error("Internal call lost a snapshot or changed the outer parameter.")
        return
    if not check_capture_counts(target):
        return
    for index: int in [0, 1]:
        if not check_last_owner(target, index):
            return
    if not check_defaults(target) or not check_entries(target) or not check_await(target):
        return

    var initial: int = target.frames
    for frame in range(3):
        await get_tree().process_frame
    if target.frames <= initial or target.last_delta != 0.0:
        push_error("The engine did not run _process or it failed to replace delta.")
        return
    print("__UNIT_TEST_PASS_MARKER__")

func check_capture_counts(target: ParameterAssignmentEntries) -> bool:
    var first: RefCounted = RefCounted.new()
    var second: RefCounted = RefCounted.new()
    var first_count := first.get_reference_count()
    var second_count := second.get_reference_count()
    for iteration in range(4):
        var pair: Array = target.capture_objects(first, second)
        var before: Callable = pair[0]
        var after: Callable = pair[1]
        pair.clear()
        for cycle in range(3):
            var left: RefCounted = before.call()
            var right: RefCounted = after.call()
            if left != first or right != second:
                push_error("Wrong object captured before or after rebinding.")
                return false
            left = null
            right = null
        before = Callable()
        after = Callable()
        if first.get_reference_count() != first_count or second.get_reference_count() != second_count:
            push_error("Callable release did not restore the reference counts at iteration %d." % iteration)
            return false
    return true

func check_last_owner(target: ParameterAssignmentEntries, index: int) -> bool:
    # Indexed arguments can leave a temporary strong reference alive past the release check.
    var first: RefCounted = RefCounted.new()
    var second: RefCounted = RefCounted.new()
    var id := first.get_instance_id() if index == 0 else second.get_instance_id()
    var weak: WeakRef = weakref(first) if index == 0 else weakref(second)
    var pair: Array = target.capture_objects(first, second)
    var only_owner: Callable = pair[index]
    pair.clear()
    first = null
    second = null
    if weak.get_ref() == null:
        push_error("Closure %d did not keep its captured object alive." % index)
        return false
    var result: RefCounted = only_owner.call()
    if result == null or result.get_instance_id() != id:
        push_error("Closure %d no longer returns the captured instance." % index)
        return false
    result = null
    only_owner = Callable()
    if weak.get_ref() != null:
        push_error("The object outlived closure %d." % index)
        return false
    return true

func check_defaults(target: ParameterAssignmentEntries) -> bool:
    var start: int = target.defaults
    var dynamic_result: int = target.call(&"f")
    if dynamic_result != 8 or target.defaults != start + 1:
        push_error("Dynamic default was not evaluated and incremented exactly once.")
        return false
    var internal_result: int = target.internal_default()
    if internal_result != 8 or target.defaults != start + 2:
        push_error("Internal default was not evaluated and incremented exactly once.")
        return false
    var explicit: int = 23
    var result: int = target.f(explicit)
    if result != 24 or explicit != 23 or target.defaults != start + 2:
        push_error("Explicit argument evaluated the default or changed the caller.")
        return false
    return true

func check_entries(target: ParameterAssignmentEntries) -> bool:
    var argument: int = 7
    var result: int = ParameterAssignmentEntries.increment(argument)
    if result != 8 or argument != 7:
        push_error("Static first parameter was not isolated.")
        return false
    var sent: int = 7
    if target.counted.connect(target.receive_count) != OK:
        push_error("Failed to connect counted.")
        return false
    target.counted.emit(sent)
    if target.received != 8 or sent != 7:
        push_error("Signal handler did not isolate its argument.")
        return false
    var value: int = 7
    target.store_value(value)
    if target.stored != 8 or value != 7 or target.store_calls != 1:
        push_error("Setter function did not isolate its argument.")
        return false
    target.stored = 0
    target.assigned = 7
    if target.stored != 8 or target.store_calls != 2:
        push_error("Property assignment did not invoke the named setter exactly once.")
        return false
    return true

func check_await(target: ParameterAssignmentEntries) -> bool:
    var argument: int = 7
    target.call(&"wait_function", argument)
    if target.function_before != 8 or target.function_after != -1 or argument != 7:
        push_error("Function did not suspend with the incremented argument.")
        return false
    target.resume_function.emit()
    if target.function_after != 9 or argument != 7:
        push_error("Function did not retain the argument across suspension.")
        return false
    var outer: int = 40
    var waiter: Callable = target.make_waiter(outer)
    if outer != 40 or target.waiter_outer != 42:
        push_error("The waiter factory did not isolate its two writes to the outer parameter.")
        return false
    var seed: int = 7
    waiter.call(seed)
    if target.lambda_before != 8 or target.lambda_after != -1 or seed != 7:
        push_error("Lambda did not suspend with the incremented argument.")
        return false
    if target.capture_before != 41 or target.capture_after != -1:
        push_error("Wrong construction-time capture before suspension.")
        return false
    target.resume_lambda.emit()
    if target.lambda_after != 9 or seed != 7:
        push_error("Lambda did not retain the argument across suspension.")
        return false
    if target.capture_after != 41:
        push_error("Wrong construction-time capture after resumption.")
        return false
    var immediate: int = 7
    var result: int = target.call(&"immediate", immediate)
    if result != 9 or immediate != 7:
        push_error("Awaiting a synchronous value did not finish immediately.")
        return false
    return true

func closure_calls(target: ParameterAssignmentEntries, typed: bool) -> Array:
    var outer: int = 7
    var outer_result: Array = target.snapshots(outer) if typed else target.call(&"snapshots", outer)
    var own: int = 7
    var own_result: Array = target.own_parameter(own) if typed else target.call(&"own_parameter", own)
    var later: int = 7
    var later_result: Array = target.later_local(later) if typed else target.call(&"later_local", later)
    return [[outer_result, outer], [own_result, own], [later_result, later]]
