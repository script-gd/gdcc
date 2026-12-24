extends SceneTree

const NAMES := ["get_index", "draw_ellipse", "position", "ready", "NOTIFICATION_READY", "ProcessMode", "PROCESS_MODE_INHERIT"]
const EXTENSION := "res://HotReloadTest.gdextension"

func _initialize() -> void:
    for i in 5:
        await process_frame
    var version := Engine.get_version_info()
    var unique: bool = version.major > 4 or (version.major == 4 and version.minor >= 8)
    print("UNIQUE=", unique)
    for round_index in 21:
        if round_index > 0:
            if GDExtensionManager.reload_extension(EXTENSION) != OK:
                print("HR_FAIL reload ", round_index)
                quit(1)
                return
            await process_frame
        var target: Object = ClassDB.instantiate("CollisionChild")
        if not _check(target, unique, round_index == 0):
            print("HR_FAIL registration or dispatch at ", round_index)
            quit(1)
            return
        target.free()
    print("HR_PHASE1_OK")
    quit()

func _check(target: Object, unique: bool, probe_errors: bool) -> bool:
    if target.call("direct") != [11, 12, 13, 14, 15, 16, 17]:
        return false
    if ClassDB.class_call_static("CollisionChild", "direct_init") != 2:
        return false
    ClassDB.class_call_static("CollisionChild", "_static_init")
    if ClassDB.class_call_static("CollisionChild", "last_initializer") != (1 if unique else 2):
        return false
    for name in NAMES + ["_static_init"]:
        if ClassDB.class_has_method("CollisionChild", name, true) == unique:
            return false
    for i in NAMES.size():
        var name: String = NAMES[i]
        if ClassDB.class_has_method("CollisionChild", name) != (not unique or i < 2):
            return false
        if unique and i > 0 and not probe_errors:
            continue
        var expected: Variant = 11 + i
        if unique:
            expected = -1 if i == 0 else null
        var results := [_by_call(target, name), _by_callable(target, name), _by_variant(target, i), target.call("by_name", name)]
        if results != [expected, expected, expected, expected]:
            print("HR_FAIL ", name, " got ", results)
            return false
    return true

# Godot aborts the current function on a missing method. Keep each failing
# lookup in its own frame so subsequent paths and reloads still execute.
func _by_call(target: Object, name: String) -> Variant:
    return target.call(name)

func _by_callable(target: Object, name: String) -> Variant:
    return Callable(target, name).call()

func _by_variant(target: Variant, index: int) -> Variant:
    match index:
        0: return target.get_index()
        1: return target.draw_ellipse()
        2: return target.position()
        3: return target.ready()
        4: return target.NOTIFICATION_READY()
        5: return target.ProcessMode()
        6: return target.PROCESS_MODE_INHERIT()
    return null
