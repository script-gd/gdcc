package gd.script.gdcc.enums;

import gd.script.gdcc.gdextension.ExtensionHeader;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

public enum GodotVersion {
    V451("4.5.1", true, "4.5", false),
    V480("4.8.0", true, "4.8", true);

    public final @NotNull String version;
    public final boolean isStable;

    public final @NotNull String compatibilityMinimum;
    public final boolean uniqueClassMemberNames;

    GodotVersion(@NotNull String version, boolean isStable, @NotNull String compatibilityMinimum,
                 boolean uniqueClassMemberNames) {
        this.version = version;
        this.isStable = isStable;
        this.compatibilityMinimum = compatibilityMinimum;
        this.uniqueClassMemberNames = uniqueClassMemberNames;
    }

    /// The release named "4.8" by Godot has patch level zero in the API dump.
    public static @Nullable GodotVersion find(@Nullable String text) {
        if ("4.8".equals(text)) {
            return V480;
        }
        for (var target : values()) {
            if (target.version.equals(text)) {
                return target;
            }
        }
        return null;
    }

    public static @Nullable GodotVersion find(@Nullable ExtensionHeader header) {
        return header == null ? null
                : find(header.versionMajor() + "." + header.versionMinor() + "." + header.versionPatch());
    }

    public @NotNull String getShortVersion() {
        return version.replace(".", "");
    }
}
