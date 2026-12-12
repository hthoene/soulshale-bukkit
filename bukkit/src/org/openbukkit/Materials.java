// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.JAVA_INT;

import java.lang.foreign.MemorySegment;
import java.util.Arrays;
import java.util.Locale;
import org.bukkit.Material;
import org.openbukkit.abi.*;
import org.openbukkit.jvm.Native;

/** Block state ids ↔ {@link Material}, cached in arrays indexed by state id and by ordinal. */
public final class Materials {
    private Materials() {}

    private static Material[] byState = new Material[0];
    private static final int[] STATE = new int[Material.values().length];

    static {
        Arrays.fill(STATE, -1);
    }

    /** The materials before the first legacy one (Bukkit declares the legacy ones last). */
    private static final Material[] MODERN = modern();

    private static Material[] modern() {
        Material[] all = Material.values();
        int n = 0;
        while (n < all.length && !all[n].isLegacy()) {
            n++;
        }
        return Arrays.copyOf(all, n);
    }

    /** The modern materials the server has as a block or an item; null until the server answered. */
    private static volatile Material[] present;

    /**
     * {@code Material.values()} for plugins, as on Paper: without the legacy materials, and on a
     * server of an older Minecraft version without the blocks and items it does not have.
     */
    public static Material[] modernValues() {
        Material[] p = present;
        return (p == null ? present() : p).clone();
    }

    private static synchronized Material[] present() {
        if (present != null) {
            return present;
        }
        java.util.Set<String> known = new java.util.HashSet<>();
        for (String registry : new String[] {"minecraft:block", "minecraft:item"}) {
            java.util.List<String> entries;
            try {
                var s = Native.scratch();
                entries = Native.strings(sink -> SoulData.registry_entries(Native.plugin, s.str(registry), sink));
            } catch (UnsupportedOperationException e) {
                // No server (the self test) or one without the call: all of them.
                entries = null;
            }
            if (entries == null) {
                return MODERN;
            }
            known.addAll(entries);
        }
        java.util.List<Material> out = new java.util.ArrayList<>(MODERN.length);
        java.util.List<String> missing = new java.util.ArrayList<>();
        for (Material m : MODERN) {
            if (known.contains(m.getKey().toString())) {
                out.add(m);
            } else {
                missing.add(m.name());
            }
        }
        if (out.isEmpty()) {
            // A server that lists no blocks or items: nothing to go by.
            present = MODERN;
            return MODERN;
        }
        if (!missing.isEmpty()) {
            Native.log(
                    SoulCore.log_level.INFO,
                    "Material.values() lists " + out.size() + " of " + MODERN.length
                            + " materials: the server (Minecraft " + VServer.MINECRAFT + ") has no "
                            + String.join(", ", missing.subList(0, Math.min(5, missing.size())))
                            + (missing.size() > 5 ? " and " + (missing.size() - 5) + " more" : ""));
        }
        present = out.toArray(new Material[0]);
        return present;
    }

    /** Materials whose missing block was logged (once each). */
    private static final java.util.Set<Material> NO_BLOCK = java.util.concurrent.ConcurrentHashMap.newKeySet();

    /** The material of a block state id. */
    public static Material of(int state) {
        Material[] table = byState;
        if (state >= 0 && state < table.length && table[state] != null) {
            return table[state];
        }
        return slow(state);
    }

    private static synchronized Material slow(int state) {
        Native.scratch();
        String name = Native.readString(buf -> SoulBlocks.state_text(Native.plugin, state, buf));
        if (name == null) {
            return Material.AIR;
        }
        int props = name.indexOf('[');
        String key = (props < 0 ? name : name.substring(0, props)).replace("minecraft:", "");
        Material m = Material.getMaterial(key.toUpperCase(Locale.ROOT));
        if (m == null) {
            m = Material.AIR;
        }
        if (state >= byState.length) {
            byState = Arrays.copyOf(byState, Math.max(state + 1, byState.length * 2));
        }
        byState[state] = m;
        return m;
    }

    /** The default block state id of a block material. */
    public static int state(Material m) {
        int id = STATE[m.ordinal()];
        if (id >= 0) {
            return id;
        }
        // A legacy material (a plugin without api-version): today's block.
        Material block = m.isLegacy() ? LegacyMaterials.modern(m, 0, false) : m;
        var s = Native.scratch();
        MemorySegment out = s.alloc(4);
        int status = SoulBlocks.parse_state(Native.plugin, s.str(block.getKey().toString()), out);
        if (status != SoulCore.status.OK && !block.isBlock()) {
            // Paper's answer for a material that is no block; on an older server also new blocks.
            String message = block + " is not a block on this server (Minecraft " + VServer.MINECRAFT + ")";
            if (NO_BLOCK.add(block)) {
                Native.log(SoulCore.log_level.WARN, message);
            }
            throw new IllegalArgumentException(message);
        }
        Ctx.check(status, "block state of " + m);
        id = out.get(JAVA_INT, 0);
        STATE[m.ordinal()] = id;
        return id;
    }

    /** The Bukkit instrument of a note block {@code instrument} value ({@code harp}, {@code basedrum}...). */
    public static org.bukkit.Instrument instrument(String value) {
        return BlockSystemEvents.instrument(value);
    }
}
