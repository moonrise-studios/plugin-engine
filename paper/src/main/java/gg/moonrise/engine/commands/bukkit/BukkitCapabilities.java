//
// MIT License
//
// Copyright (c) 2024 Incendo
//
// Permission is hereby granted, free of charge, to any person obtaining a copy
// of this software and associated documentation files (the "Software"), to deal
// in the Software without restriction, including without limitation the rights
// to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
// copies of the Software, and to permit persons to whom the Software is
// furnished to do so, subject to the following conditions:
//
// The above copyright notice and this permission notice shall be included in all
// copies or substantial portions of the Software.
//
// THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
// IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
// FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
// AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
// LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
// OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
// SOFTWARE.
//
package gg.moonrise.engine.commands.bukkit;

import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;
import org.checkerframework.checker.nullness.qual.NonNull;
import org.incendo.cloud.CloudCapability;

/**
 * Capabilities for the Bukkit module
 */
public enum BukkitCapabilities implements CloudCapability {
    /**
     * Whether Brigadier is present. Always available on supported Paper versions.
     */
    BRIGADIER(true),

    /**
     * Whether native Brigadier command registration is available through the Paper API. Always available on supported
     * Paper versions.
     */
    NATIVE_BRIGADIER(true),

    /**
     * Whether Brigadier command registration is available through Commodore. Never available, as Paper registers
     * Brigadier commands natively. Kept so that existing capability checks compile.
     */
    COMMODORE_BRIGADIER(false),

    /**
     * Whether asynchronous command completions are supported through the Paper API. Always available on supported
     * Paper versions.
     */
    ASYNCHRONOUS_COMPLETION(true);

    /**
     * The available capabilities.
     */
    public static final Set<BukkitCapabilities> CAPABLE = Arrays.stream(values())
            .filter(BukkitCapabilities::capable)
            .collect(Collectors.toSet());

    private final boolean capable;

    BukkitCapabilities(final boolean capable) {
        this.capable = capable;
    }

    boolean capable() {
        return this.capable;
    }

    @Override
    public @NonNull String toString() {
        return name();
    }
}
