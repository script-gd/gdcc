package gd.script.gdcc.backend.c.gen;

import gd.script.gdcc.exception.InvalidInsnException;
import gd.script.gdcc.scope.ClassDef;
import gd.script.gdcc.scope.EngineMemberKind;
import gd.script.gdcc.scope.PropertyDef;
import gd.script.gdcc.type.GdType;
import gd.script.gdcc.type.GdVoidType;
import org.jetbrains.annotations.NotNull;

/// The same method can serve properties with different types, so the registration decision
/// belongs to one end of a property, not to the method.
///
/// @param name user or default method used by property instructions
/// @param valueType getter result or setter parameter, before adapting to the property ABI
/// @param returnType real result, including non-void setter results
/// @param registrationName ClassDB property binding only; never a dispatch target in LIR
public record CPropertyAccessor(@NotNull String name, @NotNull GdType valueType,
                                @NotNull GdType returnType, @NotNull String registrationName) {
    public enum Kind { GETTER, SETTER }

    public boolean needsAdapter() {
        return !name.equals(registrationName);
    }

    static @NotNull CPropertyAccessor resolve(@NotNull CGenHelper helper, @NotNull ClassDef owner,
                                             @NotNull PropertyDef property, @NotNull Kind kind) {
        var getter = kind == Kind.GETTER;
        var name = getter ? property.getGetterFunc() : property.getSetterFunc();
        var path = owner.getName() + "." + property.getName();
        if (name == null || name.isEmpty()) {
            throw new InvalidInsnException("Missing property accessor for " + path);
        }
        var matches = helper.functionsNamed(owner, name);
        var reserved = name.startsWith(getter ? "_field_getter_" : "_field_setter_");
        if (matches.isEmpty()) {
            // Standalone instruction generation may precede default method synthesis.
            if (!property.isStatic() && reserved) {
                return new CPropertyAccessor(name, property.getType(),
                        getter ? property.getType() : GdVoidType.VOID, name);
            }
            throw new InvalidInsnException("Missing accessor function '" + name + "' for " + path);
        }
        if (matches.size() != 1) {
            throw new InvalidInsnException("Ambiguous accessor '" + name + "' for " + path);
        }
        var method = matches.getFirst();
        var parameters = method.getParameters();
        var offset = !method.isStatic() && !parameters.isEmpty() && parameters.getFirst().getName().equals("self") ? 1 : 0;
        if (method.isStatic() != property.isStatic() || method.isVararg()
                || parameters.size() != offset + (getter ? 0 : 1)
                || getter && method.getReturnType() instanceof GdVoidType) {
            throw new InvalidInsnException("Invalid accessor signature '" + name + "' for " + path);
        }
        var type = getter ? method.getReturnType() : parameters.get(offset).getType();
        var adapt = !property.isStatic() && (!type.equals(property.getType())
                || !getter && !(method.getReturnType() instanceof GdVoidType)
                || !reserved && EngineMemberKind.hasNonMethodAncestor(helper.context().classRegistry(), owner, name));
        var registration = adapt ? (getter ? "_gdcc_prop_get_" : "_gdcc_prop_set_") + property.getName() : name;
        return new CPropertyAccessor(name, type, method.getReturnType(), registration);
    }
}
