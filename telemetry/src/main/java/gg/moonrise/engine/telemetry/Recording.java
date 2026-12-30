package gg.moonrise.engine.telemetry;

/**
 * Whether metrics accept data. On until the server owner's choice is known to be no.
 */
final class Recording {

    volatile boolean on = true;
}
