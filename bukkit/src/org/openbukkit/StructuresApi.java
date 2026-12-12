// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.JAVA_FLOAT;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

import java.lang.foreign.MemorySegment;
import org.bukkit.World;
import org.bukkit.block.structure.Mirror;
import org.bukkit.block.structure.StructureRotation;
import org.openbukkit.abi.SoulCore;
import org.openbukkit.abi.SoulStructures;
import org.openbukkit.jvm.Native;

/**
 * Structure templates through {@code soulshale.structures}: a template is placed into a world and
 * copied from one in a single call each, by the server's own structure placement. Without the
 * interface ({@link #on} false) {@link VStructures} places and fills block by block.
 */
final class StructuresApi {
    private StructuresApi() {}

    /**
     * The JVM option {@code -Dopenbukkit.structures=blocks} keeps the block-by-block path even on
     * servers with {@code soulshale.structures} (to compare both paths).
     */
    private static final boolean BLOCKS_ONLY = "blocks".equals(System.getProperty("openbukkit.structures"));

    /** Whether the server places and captures templates ({@code soulshale.structures}). */
    static boolean on() {
        return !BLOCKS_ONLY && SoulStructures.available();
    }

    /** A template handle of structure NBT (gzip or not); 0 when the server refused it. */
    static long load(byte[] nbt) {
        var s = Native.scratch();
        MemorySegment out = s.alloc(Long.BYTES);
        if (SoulStructures.load(Native.plugin, ClientApi.bytes(s, nbt), out) != SoulCore.status.OK) {
            return 0;
        }
        return out.get(JAVA_LONG, 0);
    }

    /** The structure NBT of a template handle (gzip compressed); null when it failed. */
    static byte[] save(long template) {
        var s = Native.scratch();
        if (SoulStructures.save(Native.plugin, template, Native.sink(s)) != SoulCore.status.OK) {
            return null;
        }
        return Native.sunkBytes();
    }

    /** The structure NBT (gzip) of the template the server knows by a key; null for none. */
    static byte[] find(String key) {
        var s = Native.scratch();
        MemorySegment out = s.alloc(Long.BYTES);
        if (SoulStructures.find(Native.plugin, s.str(key), out) != SoulCore.status.OK) {
            return null;
        }
        long template = out.get(JAVA_LONG, 0);
        try {
            return save(template);
        } finally {
            release(template);
        }
    }

    /** Registers a template in the server under a key (not saved); a 0 handle is skipped. */
    static void store(String key, long template) {
        if (template != 0) {
            var s = Native.scratch();
            SoulStructures.store(Native.plugin, s.str(key), template, 0);
        }
    }

    /** Drops the server's registration of a key (the file stays). */
    static void forget(String key) {
        var s = Native.scratch();
        SoulStructures.forget(Native.plugin, s.str(key), 0);
    }

    static void release(long template) {
        if (template != 0) {
            SoulStructures.release(Native.plugin, template);
        }
    }

    /**
     * Places a template at a block position; the status of the call ({@code WRONG_OWNER} when the
     * calling thread does not own the world).
     */
    static int place(
            World world,
            long template,
            int x,
            int y,
            int z,
            StructureRotation rotation,
            Mirror mirror,
            float integrity,
            long seed,
            int palette,
            boolean entities) {
        var s = Native.scratch();
        MemorySegment spec = s.alloc(SoulStructures.PlaceSpec.SIZE);
        spec.set(JAVA_INT, SoulStructures.PlaceSpec.size, (int) SoulStructures.PlaceSpec.SIZE);
        MemorySegment.copy(s.pos(x, y, z), 0, spec, SoulStructures.PlaceSpec.pos, SoulCore.BlockPos.SIZE);
        // Bukkit's enums are in the order of the interface's codes.
        spec.set(JAVA_INT, SoulStructures.PlaceSpec.rotation, rotation.ordinal());
        spec.set(JAVA_INT, SoulStructures.PlaceSpec.mirror, mirror.ordinal());
        spec.set(JAVA_FLOAT, SoulStructures.PlaceSpec.integrity, integrity);
        spec.set(JAVA_LONG, SoulStructures.PlaceSpec.seed, seed);
        spec.set(JAVA_INT, SoulStructures.PlaceSpec.flags, entities ? SoulStructures.place_flag.ENTITIES : 0);
        spec.set(JAVA_INT, SoulStructures.PlaceSpec.palette, palette);
        MemorySegment out = s.alloc(Integer.BYTES);
        return SoulStructures.place(Ctx.current(), world(s, world), template, spec, out);
    }

    /**
     * A template of the box from {@code (x, y, z)} with the size {@code (sx, sy, sz)}, entities
     * included on request; 0 when the server did not capture it.
     */
    static long capture(World world, int x, int y, int z, int sx, int sy, int sz, boolean entities) {
        var s = Native.scratch();
        MemorySegment box = s.alloc(SoulCore.BlockBox.SIZE);
        MemorySegment.copy(s.pos(x, y, z), 0, box, SoulCore.BlockBox.min, SoulCore.BlockPos.SIZE);
        MemorySegment.copy(
                s.pos(x + sx - 1, y + sy - 1, z + sz - 1), 0, box, SoulCore.BlockBox.max, SoulCore.BlockPos.SIZE);
        MemorySegment out = s.alloc(Long.BYTES);
        int flags = entities ? SoulStructures.capture_flag.ENTITIES : 0;
        if (SoulStructures.capture(Ctx.current(), world(s, world), box, flags, out) != SoulCore.status.OK) {
            return 0;
        }
        return out.get(JAVA_LONG, 0);
    }

    private static MemorySegment world(Native.Scratch s, World world) {
        return s.world(Api.handle(((VWorld) world).id));
    }
}
