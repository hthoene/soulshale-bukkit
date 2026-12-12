// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.bukkit.plugin.PluginDescriptionFile;

/**
 * Unofficial compatibility for plugins that refuse a Minecraft version newer than the ones they
 * know, although what they use still works on it: such a plugin is told an older version by
 * {@code Server.getVersion()}, {@code getBukkitVersion()} and {@code getMinecraftVersion()} (and
 * the same calls on {@code Bukkit}); every other plugin and the layer get the real one.
 *
 * <p>Known plugins are listed in {@link #KNOWN} by their name and the start of their version, so
 * that a later release which supports the current version gets the truth. {@code
 * bukkit.pretend-versions} in {@code plugins/openbukkit/config.toml} adds or replaces entries
 * ({@code "Name=26.2, Other=off"}). A known entry applies only on a server newer than the version it
 * tells; on an older server the plugin gets the real version.
 */
final class PretendVersions {
    private PretendVersions() {}

    /** A known plugin: its name, the start of the versions concerned and the version it is told. */
    private record Known(String plugin, String version, String pretend) {}

    private static final List<Known> KNOWN = List.of(
            // Refuses anything newer than 26.2 (VersionCheckService), uses the Bukkit API only.
            new Known("CoreProtect", "24.", "26.2"),
            // Refuses anything newer than 26.3, uses the Bukkit API only.
            new Known("CoreProtect", "25.", "26.3"),
            // Picks its internals adapter by version and has none newer than 26.1.2.
            new Known("BetterHud", "2.0.", "26.1.2"),
            // FancySitula knows 26.2 by the name of its last pre-release only.
            new Known("FancyHolograms", "2.10.", "26.2 Pre-Release 4"),
            // Logs "unsupported server version" for anything newer than 26.1.2 (VersionUtil).
            new Known("Essentials", "2.22.", "26.1.2"),
            // Loads its internals bridge by version; the layer's Citizens adapter is the 26.3 one.
            new Known("Citizens", "2.0.", "26.3"));

    /** {@code bukkit.pretend-versions}: plugin name to version, or "off". */
    private static volatile Map<String, String> configured = Map.of();
    /** Whether any loaded plugin is told another version: otherwise callers are not looked up. */
    private static volatile boolean any;
    /** Plugins whose version was logged (a plugin that loads again is not logged twice). */
    private static final java.util.Set<String> LOGGED = java.util.concurrent.ConcurrentHashMap.newKeySet();

    private static final StackWalker WALKER = StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE);

    /** Reads {@code bukkit.pretend-versions} ({@code "Name=Version, Name=off"}); null or blank: none. */
    static void configure(String setting) {
        Map<String, String> out = new LinkedHashMap<>();
        if (setting != null) {
            for (String part : setting.split(",")) {
                int eq = part.indexOf('=');
                if (eq > 0) {
                    out.put(part.substring(0, eq).trim(), part.substring(eq + 1).trim());
                }
            }
        }
        configured = Map.copyOf(out);
    }

    /** The version a plugin is told, null for the real one; logs once when it is another. */
    static String of(PluginDescriptionFile description, java.util.logging.Logger logger) {
        String name = description.getName();
        String pretend = configured.get(name);
        if (pretend == null) {
            String version = description.getVersion();
            for (Known k : KNOWN) {
                if (k.plugin.equals(name) && version != null && version.startsWith(k.version)) {
                    pretend = k.pretend;
                }
            }
        }
        if (pretend == null || pretend.isEmpty() || pretend.equalsIgnoreCase("off")) {
            return null;
        }
        // A server older than the version it would be told (a host of an older Minecraft): the truth.
        if (configured.get(name) == null && compare(VServer.MINECRAFT, release(pretend)) <= 0) {
            return null;
        }
        any = true;
        if (LOGGED.add(name)) {
            logger.warning(description.getFullName() + " does not support Minecraft " + VServer.MINECRAFT
                    + " yet: the layer tells it Minecraft " + pretend + " (unofficial compatibility; "
                    + "bukkit.pretend-versions turns it off)");
        }
        return pretend;
    }

    /** The Minecraft version the calling plugin is told, null when it is the real one. */
    static String forCaller() {
        if (!any) {
            return null;
        }
        return WALKER.walk(frames -> frames.map(f -> f.getDeclaringClass().getClassLoader())
                .filter(l -> l instanceof VPluginClassLoader)
                .findFirst()
                .map(l -> ((VPluginClassLoader) l).pretendVersion())
                .orElse(null));
    }

    /** Compares two release versions ("1.21.11", "26.2") part by part, numerically. */
    static int compare(String a, String b) {
        String[] x = a.split("\\.");
        String[] y = b.split("\\.");
        for (int i = 0; i < Math.max(x.length, y.length); i++) {
            int c = Integer.compare(part(x, i), part(y, i));
            if (c != 0) {
                return c;
            }
        }
        return 0;
    }

    private static int part(String[] parts, int i) {
        if (i >= parts.length) {
            return 0;
        }
        try {
            return Integer.parseInt(parts[i]);
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    /** The release part of a Minecraft version name ("26.2 Pre-Release 4": "26.2"). */
    static String release(String version) {
        int space = version.indexOf(' ');
        return space < 0 ? version : version.substring(0, space);
    }
}
