package org.example.gtfsynq.ui.data;

/// Raised when the console cannot reach or query its backend.
///
/// The client translates gRPC failures into this, so callers upstream of it never name a status code.
public class DataAccessException extends RuntimeException {

    public DataAccessException(String message, Throwable cause) {
        super(message, cause);
    }
}
