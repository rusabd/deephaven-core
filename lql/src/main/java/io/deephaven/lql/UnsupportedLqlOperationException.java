//
// Copyright (c) 2016-2026 Deephaven Data Labs and Patent Pending
//
package io.deephaven.lql;

/**
 * Thrown when a valid LQL construct is not supported by the Deephaven LQL compiler.
 */
public class UnsupportedLqlOperationException extends UnsupportedOperationException {
    public UnsupportedLqlOperationException(String message) {
        super(message);
    }

    public UnsupportedLqlOperationException(String message, Throwable cause) {
        super(message, cause);
    }
}
