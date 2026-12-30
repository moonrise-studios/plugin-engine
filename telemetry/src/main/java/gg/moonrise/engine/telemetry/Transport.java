package gg.moonrise.engine.telemetry;

import java.io.IOException;

/**
 * Sends one report body and waits for the response.
 */
@FunctionalInterface
interface Transport {

    Response send(byte[] body) throws IOException;

    /**
     * @param status     HTTP status
     * @param retryAfter raw {@code Retry-After} header, or null
     * @param message    start of the error body on one line, or empty
     */
    record Response(int status, String retryAfter, String message) {
    }
}
