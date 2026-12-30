package gg.moonrise.engine.telemetry;

/**
 * What happens until the server owner decides in {@code telemetry/config.properties}. The owner's choice always wins.
 */
public enum TelemetryConsent {

    /** Report only after the server owner sets {@code enabled=true}. This is the default. */
    OPT_IN,

    /** Report unless the server owner sets {@code enabled=false}. */
    OPT_OUT
}
