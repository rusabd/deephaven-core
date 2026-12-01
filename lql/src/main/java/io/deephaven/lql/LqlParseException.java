//
// Copyright (c) 2016-2026 Deephaven Data Labs and Patent Pending
//
package io.deephaven.lql;

/**
 * Thrown when an OCI Logging Query Language (LQL) query fails lexing, parsing, or semantic validation.
 */
public class LqlParseException extends RuntimeException {
    private final int line;
    private final int column;

    public LqlParseException(String message) {
        super(message);
        this.line = -1;
        this.column = -1;
    }

    public LqlParseException(String message, int line, int column) {
        super(String.format("%s (at line %d, column %d)", message, line, column));
        this.line = line;
        this.column = column;
    }

    public LqlParseException(String message, Throwable cause) {
        super(message, cause);
        this.line = -1;
        this.column = -1;
    }

    public int line() {
        return line;
    }

    public int column() {
        return column;
    }
}
