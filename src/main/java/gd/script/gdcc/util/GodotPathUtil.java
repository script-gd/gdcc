package gd.script.gdcc.util;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.regex.Pattern;

/// Godot paths use virtual schemes and platform-independent roots, not host filesystem semantics.
public final class GodotPathUtil {
    private static final Pattern SCHEME = Pattern.compile("[a-zA-Z0-9]+://");

    private GodotPathUtil() {
    }

    public static boolean isAbsolute(@NotNull String path) {
        return path.startsWith("/") || path.startsWith("\\") || path.contains(":/") || path.contains(":\\");
    }

    /// A class annotation travels as an XML 1.0 attribute and then a NUL-terminated UTF-8 string.
    /// Iterate code points so a valid surrogate pair survives but a lone surrogate does not.
    public static boolean isTransportable(@Nullable String path) {
        return path != null && !path.isEmpty() && path.codePoints().allMatch(c ->
                c == '\t' || c == '\n' || c == '\r' || (c >= 0x20 && c <= 0xd7ff)
                        || (c >= 0xe000 && c <= 0xfffd) || c >= 0x10000);
    }

    /// Only a `res://` label naming a file within the project yields a script directory;
    /// logical VFS paths can contain synthetic directories and never qualify.
    public static @Nullable String scriptDirectory(@Nullable String label) {
        if (label == null || !label.startsWith("res://") || !isTransportable(label)) {
            return null;
        }
        var path = label.replace('\\', '/');
        var file = path.substring(path.lastIndexOf('/') + 1);
        if (file.isEmpty() || file.equals(".") || file.equals("..")) {
            return null;
        }
        var normalized = simplify(path);
        return normalized.startsWith("res://../") ? null : normalized.substring(0, normalized.lastIndexOf('/') + 1);
    }

    public static @NotNull String simplify(@NotNull String path) {
        var prefixLength = rootLength(path);
        var parts = new ArrayList<String>();
        for (var part : path.substring(prefixLength).replace('\\', '/').split("/")) {
            if (part.isEmpty() || part.equals(".")) {
                continue;
            }
            if (part.equals("..") && !parts.isEmpty() && !parts.getLast().equals("..")) {
                parts.removeLast();
            } else {
                parts.add(part);
            }
        }
        return path.substring(0, prefixLength) + String.join("/", parts);
    }

    /// Godot's String::simplify_path extracts the original drive *before* converting separators.
    private static int rootLength(String path) {
        var scheme = SCHEME.matcher(path);
        if (scheme.lookingAt()) {
            return scheme.end();
        }
        if (path.startsWith("//") || path.startsWith("\\\\")) {
            return 2;
        }
        if (path.startsWith("/") || path.startsWith("\\")) {
            return 1;
        }
        var drive = path.indexOf(":/");
        if (drive < 0) {
            drive = path.indexOf(":\\");
        }
        return drive >= 0 && drive < path.indexOf('/') ? drive + 2 : 0;
    }
}
