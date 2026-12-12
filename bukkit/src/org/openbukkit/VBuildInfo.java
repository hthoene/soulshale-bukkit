// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import io.papermc.paper.ServerBuildInfo;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Optional;
import java.util.OptionalInt;
import net.kyori.adventure.key.Key;

/** What the server reports about its build (found through {@link java.util.ServiceLoader}). */
public final class VBuildInfo implements ServerBuildInfo {
    private static final Key BRAND = Key.key("soulshale", "soulshale");
    private static final Instant BUILT = Instant.now();
    /** The layer version of package/plugin.toml, written into the jar by scripts/build.sh. */
    static final String LAYER_VERSION = resource("layer-version");

    /** The Minecraft version NMS mode is built for ({@code nms/minecraft.txt}); "unknown" without the build's file. */
    static final String NMS_MINECRAFT = resource("nms-minecraft");

    /** Whether the server runs another Minecraft version than the one the layer is made for (an older one). */
    public static boolean otherMinecraft() {
        return !NMS_MINECRAFT.equals("unknown") && !NMS_MINECRAFT.equals(VServer.MINECRAFT);
    }

    /** The first line of a build file next to this class, "unknown" without it. */
    private static String resource(String name) {
        try (InputStream in = VBuildInfo.class.getResourceAsStream(name)) {
            if (in != null) {
                String version = new String(in.readAllBytes(), StandardCharsets.UTF_8).strip();
                if (!version.isEmpty()) {
                    return version;
                }
            }
        } catch (IOException ignored) {
            // falls through to "unknown"
        }
        return "unknown";
    }

    public VBuildInfo() {}

    @Override
    public Key brandId() {
        return BRAND;
    }

    @Override
    public boolean isBrandCompatible(Key brand) {
        // The layer implements the Paper API: plugins that check for Paper see a compatible brand.
        return brand.equals(BRAND) || brand.equals(BRAND_PAPER_ID);
    }

    @Override
    public String brandName() {
        return VServer.NAME;
    }

    @Override
    public String minecraftVersionId() {
        return ServerGame.get().minecraft();
    }

    @Override
    public String minecraftVersionName() {
        return ServerGame.get().minecraft();
    }

    @Override
    public OptionalInt buildNumber() {
        return OptionalInt.empty();
    }

    @Override
    public Instant buildTime() {
        return BUILT;
    }

    @Override
    public Optional<String> gitBranch() {
        return Optional.empty();
    }

    @Override
    public Optional<String> gitCommit() {
        return Optional.empty();
    }

    @Override
    public String asString(StringRepresentation representation) {
        return representation == StringRepresentation.VERSION_SIMPLE
                ? ServerGame.get().minecraft()
                : ServerGame.get().minecraft() + " (Open Bukkit Layer " + LAYER_VERSION + ")";
    }
}
