package io.github.xiaotong6666.meowscope.scriptapi;

public final class LookupException extends Exception {
    public enum Code {
        NOT_FOUND,
        AMBIGUOUS,
        UNSUPPORTED_TARGET,
        SESSION_STOPPED,
        NATIVE_LOAD_FAILED,
        SOURCE_UNAVAILABLE,
        SOURCE_CHANGED,
        RESULT_LIMIT,
        QUERY_FAILED,
        RESOLUTION_FAILED
    }

    private final Code code;

    public LookupException(Code code, String message) {
        super(message);
        this.code = java.util.Objects.requireNonNull(code);
    }

    public LookupException(Code code, String message, Throwable cause) {
        super(message, cause);
        this.code = java.util.Objects.requireNonNull(code);
    }

    public Code code() {
        return code;
    }
}
