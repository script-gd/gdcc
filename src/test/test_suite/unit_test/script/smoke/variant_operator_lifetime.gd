class_name VariantOperatorLifetimeSmoke
extends Node

func same(raw: Variant, obj: RefCounted) -> bool:
    return raw == obj

func reverse_same(raw: Variant, obj: RefCounted) -> bool:
    return obj == raw

func subtract(raw: Variant, obj: RefCounted) -> int:
    var _invalid: Variant = raw - obj
    return 99

func merged_size(items: Array, raw: Variant) -> int:
    var merged: Variant = items + raw
    return len(merged)

func concat(text: String, raw: Variant) -> Variant:
    return text + raw
