extends Node

func _ready() -> void:
    var target = get_parent().get_node_or_null("__UNIT_TEST_TARGET_NODE_NAME__")
    if target == null:
        push_error("Target node missing.")
        return

    var result: Array = target.call("run")
    var player: RefCounted = result.pop_back()
    var expected := [13, 14, 15, 16, 17, 18, "sgsgsgsgsgsg"]
    if result != expected:
        push_error("inline_entry: expected %s, got %s" % [expected, result])
        return
    var exported := false
    for info in player.get_property_list():
        if info.name == "hp" and info.type == TYPE_INT and (info.usage & PROPERTY_USAGE_EDITOR):
            exported = true
    if not exported:
        push_error("The custom hp property was not exported as an int.")
        return

    var value := RefCounted.new()
    var id := value.get_instance_id()
    var weak: WeakRef = weakref(value)
    target.held = value
    value = null
    var retained := weak.get_ref() != null
    var loaded: RefCounted = target.get("held")
    var same := loaded != null and loaded.get_instance_id() == id
    loaded = null
    target.set("held", null)
    if not retained or not same or weak.get_ref() != null or target.held_trace != "sgs":
        push_error("The RefCounted property did not retain, return and release the same instance once.")
        return
    print("__UNIT_TEST_PASS_MARKER__")
