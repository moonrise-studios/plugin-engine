package gg.moonrise.engine.telemetry;

import java.util.Objects;
import java.util.UUID;

/**
 * Outcome of the latest attempt to report.
 *
 * @param status     what happened
 * @param reportId   the affected report, or null when none was built
 * @param httpStatus HTTP status of the collector, or 0 without a response
 * @param detail     explanation for logs, never contains the write key
 */
public record ReportResult(Status status, UUID reportId, int httpStatus, String detail) {

    /**
     * Creates a result.
     */
    public ReportResult {
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(detail, "detail");
    }

    static ReportResult withoutReport(Status status, String detail) {
        return new ReportResult(status, null, 0, detail);
    }

    /**
     * Kinds of outcome.
     */
    public enum Status {
        /** The collector stored the report. */
        DELIVERED,
        /** The attempt failed. The same report is sent again later, nothing is lost. */
        RETRYING,
        /** The collector refused the report for good. It was dropped, including its counts. */
        REJECTED,
        /** No report could be built. Counts are kept for the next one. */
        FAILED,
        /** Reporting is turned off on this server. */
        DISABLED,
        /** The client was closed first. */
        CLOSED
    }
}
