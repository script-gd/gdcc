package gd.script.gdcc.exception;

/// Reports a function that fails HIR validation.
public final class InvalidHirFunctionException extends GdccException {
    public InvalidHirFunctionException(String message) {
        super(message);
    }
}
