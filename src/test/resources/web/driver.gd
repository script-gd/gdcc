extends Label

const TESTS = __CASES__


func _ready() -> void:
    var version := Engine.get_version_info()
    var engine := "%d.%d.%d" % [version.major, version.minor, version.patch]
    print("GDCC_ENGINE " + engine)
    print("GDCC_MODE " + ("debug" if OS.is_debug_build() else "release"))
    if not ClassDB.class_exists("WebCheck"):
        print("GDCC_NO_LIBRARY")
        return
    if not _check_sync():
        push_error("GDCC_WEB_FAIL synchronous calls or object lifetime")
        return
    for name in TESTS:
        print("GDCC_BEGIN " + name)
        if not await _validate(name):
            push_error("GDCC_WEB_FAIL " + name)
            return
        print("GDCC_END " + name)
    text = "GDCC Web   /   PASS\n\nGodot %s   •   %s\n%s\n\nClassDB   •   bindings   •   lifetime\n%d coroutine checks passed" % [
        engine, "Debug" if OS.is_debug_build() else "Release",
        ProjectSettings.get_setting("application/config/name"), TESTS.size()]
    await RenderingServer.frame_post_draw
    print("GDCC_WEB_PASS")


func _check_sync() -> bool:
    var target: Node = ClassDB.instantiate("WebCheck")
    add_child(target)
    var ref: WeakRef = weakref(target.get("token"))
    target.set("offset", 4294967301)
    var packed := PackedInt64Array([7, -5, 9223372036854775806])
    var result: Dictionary = target.call("combine", "跳跃", packed)
    var valid: bool = target.get("entered") and target.get("offset") == 4294967301 \
        and target.get_script() == null and ref.get_ref() != null \
        and result["跳跃✓"] == [4294967308, 4294967296] \
        and result["packed"] == PackedInt64Array([-5, 7, 9223372036854775806]) \
        and _check_integer_sums(target)
    target.free()
    return valid and not is_instance_valid(target) and ref.get_ref() == null


func _check_integer_sums(target: Node) -> bool:
    for sample in [[-1, 0, 0], [0, 0, 0], [10, 45, 285], [100000, 4999950000, 333328333350000]]:
        var n: int = sample[0]
        var actual := [target.call("triangle", n), target.call("triangle_range", n), target.call("squares", n)]
        if actual != [sample[1], sample[1], sample[2]]:
            push_error("GDCC_WEB_FAIL integer sums for %d: %s" % [n, str(actual)])
            return false
    return true


func _validate(name: String) -> bool:
    var host := Node.new()
    add_child(host)
    if not ClassDB.can_instantiate(TESTS[name]):
        host.free()
        return false
    var target: Node = ClassDB.instantiate(TESTS[name])
    target.name = "Target"
    host.add_child(target)
    var validation := Node.new()
    validation.set_script(load("res://" + name + ".gd"))
    host.add_child(validation)
    for n in range(5):
        if validation.has_meta("passed"):
            break
        await get_tree().process_frame
    var passed := validation.has_meta("passed")
    host.free()
    return passed
