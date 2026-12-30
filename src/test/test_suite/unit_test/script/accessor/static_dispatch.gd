class_name AccessorStaticDispatch
extends Node

class Base:
    static var trace: String = ""
    static var n: int = 3:
        get:
            trace += "g"
            return n
        set(v):
            trace += "s"
            n = v

    func bump() -> int:
        self.n += 1
        return self.n

class Sub extends Base:
    static func replace() -> int:
        n = 21
        return n

class Parent:
    static var x: int = 41:
        set(v): x = v
    static var y: int = 41:
        get: return y
    static var z: int = 41:
        get: return z
        set(v): z = v

class Child extends Parent:
    var x: int = 7
    var y: int = 7
    var z: int = 7

class Shared:
    static var trace: String = ""
    static var x: int: get = fetch, set = save
    static var y: int: get = fetch, set = save

    static func fetch() -> int:
        trace += "g"
        return x + y

    static func save(v: int = 9) -> void:
        trace += "s"
        x = v
        y = v + 1

class Reentry:
    static var trace: String = ""
    static var nested: bool = false
    static var x: int:
        get:
            trace += "g"
            if nested:
                return x
            nested = true
            var read := func() -> int:
                return x
            var value: int = Reentry.x + int(read.call())
            nested = false
            return value
        set(v):
            trace += "s"
            if nested:
                x = v
            else:
                nested = true
                Reentry.x = v + 1
                var write := func() -> void:
                    x = 7
                write.call()
                nested = false

func run() -> Array:
    var ref: Sub = Sub.new()
    Base.n = 8
    Sub.n += 1
    ref.n += 1
    var values: Array = [Base.n, Sub.n, ref.n]
    values.append(Base.trace)
    Base.trace = ""
    values.append(ref.bump())
    values.append(Sub.replace())
    values.append(Base.trace)
    Shared.x = 4
    values.append(Shared.y)
    Shared.save()
    values.append(Shared.fetch())
    values.append(Shared.trace)
    Reentry.x = 4
    values.append(Reentry.x)
    values.append(Reentry.trace)
    var child: Child = Child.new()
    child.set("x", 9)
    child.set("y", 9)
    child.set("z", 9)
    values.append([child.x, child.get("x"), Parent.x])
    values.append([child.y, child.get("y"), Parent.y])
    values.append([child.z, child.get("z"), Parent.z])
    return values
