class_name EngineNodeCallExactVarargDiscardReturnSmoke
extends Node

func name_after_discarded_exact_call() -> StringName:
    var probe: Node = Node.new()
    probe.call(&"set_name", &"Tagged")
    var result := probe.get_name()
    probe.free()
    return result
