package gg.moonrise.engine.telemetry;

import java.util.Objects;

/**
 * State of the server at report time.
 *
 * @param platform         server software, such as {@code Paper}
 * @param minecraftVersion Minecraft version, such as {@code 1.21.8}
 * @param players          number of players online right now
 * @param onlineMode       whether the server authenticates players itself, or null when unknown
 */
public record PlatformSnapshot(String platform, String minecraftVersion, int players, Boolean onlineMode) {

    /**
     * Creates a snapshot.
     */
    public PlatformSnapshot {
        Objects.requireNonNull(platform, "platform");
        Objects.requireNonNull(minecraftVersion, "minecraftVersion");
    }
}
