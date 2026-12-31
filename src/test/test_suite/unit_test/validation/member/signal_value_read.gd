extends Node

func _ready() -> void:
    var target = get_parent().get_node_or_null("__UNIT_TEST_TARGET_NODE_NAME__")
    if target == null:
        push_error("Target node missing.")
        return

    var bare = target.call("copy_bare")
    var from_self = target.call("copy_self")
    var other = ClassDB.instantiate(target.get_class())
    add_child(other)
    var from_other = target.call("copy_other", other)
    var runtime_class = String(target.get_class())
    if typeof(bare) == TYPE_SIGNAL \
            and typeof(from_self) == TYPE_SIGNAL \
            and typeof(from_other) == TYPE_SIGNAL \
            and bare.get_object() == target and bare.get_name() == &"pinged" \
            and from_self.get_object() == target and from_self.get_name() == &"pinged" \
            and from_other.get_object() == other and from_other.get_name() == &"pinged" \
            and runtime_class == "SignalValueReadSmoke":
        print("__UNIT_TEST_PASS_MARKER__")
    else:
        push_error("SignalValueReadSmoke validation failed: bare=%s, self=%s, other=%s, class=%s" % [
            typeof(bare),
            typeof(from_self),
            typeof(from_other),
            runtime_class
        ])
