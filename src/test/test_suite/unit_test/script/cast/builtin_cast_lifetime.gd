class_name BuiltinCastLifetime
extends Node

func typed_size(values: Array) -> int:
	var casted: Array[RefCounted] = values as Array[RefCounted]
	return casted.size()

func rejected_cast(values: Array) -> int:
	# The static conversion is allowed, but String has no Array constructor.
	var _text: String = values as String
	return 99
