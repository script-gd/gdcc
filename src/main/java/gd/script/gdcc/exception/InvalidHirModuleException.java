package gd.script.gdcc.exception;

/// Reports a module that fails HIR publication checks.
public final class InvalidHirModuleException extends GdccException {
    public InvalidHirModuleException(String message) {
        super(message);
    }

    public InvalidHirModuleException(String message, Throwable cause) {
        super(message, cause);
    }
}
