# gdcc-test: output_contains=Too few arguments for "score()"
# gdcc-test: output_not_contains=already has member
# gdcc-test: output_not_contains=skipping registration
extends Node

func _ready() -> void:
    var leaf := DispatchFromScript__sub__Leaf.new()
    var base: DispatchFromScript__sub__Base = leaf
    var dynamic: Variant = leaf
    add_child(leaf)
    assert(leaf.initialized == 1 and leaf.stamp == 7 and leaf.ready_total == 10)
    assert(not ClassDB.class_has_method(base.get_class(), "_init"))
    for method in ["score", "work"]:
        assert(ClassDB.class_has_method("DispatchFromScript__sub__Base", method, true))
        assert(ClassDB.class_has_method(leaf.get_class(), method))
        assert(not ClassDB.class_has_method(leaf.get_class(), method, true))
        assert(not ClassDB.class_has_method("DispatchFromScript__sub__Mid", method, true))

    assert([base.score(3), leaf.score(3), dynamic.score(3), leaf.call("score", 3),
            Callable(leaf, "score").call(3)] == [103, 103, 103, 103, 103])
    assert([dynamic.score(), leaf.call("score"), Callable(leaf, "score").call()] == [130, 130, 130])
    assert([base.work(3), leaf.work(3), dynamic.work(3), leaf.call("work", 3),
            Callable(leaf, "work").call(3)] == [203, 203, 203, 203, 203])
    assert([dynamic.work(), leaf.call("work"), Callable(leaf, "work").call()] == [240, 240, 240])
    var sibling := DispatchFromScript__sub__Sibling.new()
    assert(sibling.score(3) == 4 and sibling.other() == 8 and leaf.own() == 42)
    sibling.free()

    leaf.stamp = 9
    base._ready()
    base._process(0.5)
    assert(leaf.ready_total == 20 and leaf.stamp == 9 and leaf.frames == 100)
    var state: Variant = base.work(-1)
    assert(await state.completed == 199)
    await get_tree().process_frame
    assert(leaf.frames >= 200 and leaf.frames % 100 == 0)

    # A static call is checked against ClassDB, which has no gdcc default arguments.
    var invalid := GDScript.new()
    invalid.source_code = "extends Node\nfunc probe(x: DispatchFromScript__sub__Base):\n    return x.score()\n"
    assert(invalid.reload() == ERR_PARSE_ERROR)
    print("__UNIT_TEST_PASS_MARKER__")
