// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.JAVA_DOUBLE;
import static java.lang.foreign.ValueLayout.JAVA_FLOAT;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

import java.lang.foreign.MemorySegment;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.openbukkit.abi.*;
import org.openbukkit.jvm.Native;

/**
 * Direct world access by block state id for the layer's plugin adapters ({@code compat/}): what
 * the Bukkit API has no form for (state ids, block entity and entity data as SNBT). Every call
 * goes straight to the host; nothing is copied into the Java heap.
 */
public final class NativeAccess {
    private NativeAccess() {}

    private static String[] names = new String[0];

    private static MemorySegment world(Native.Scratch s, World world) {
        return s.world(Api.handle(((VWorld) world).id));
    }

    private static boolean notLoaded(int status) {
        return status == SoulCore.status.NOT_LOADED || status == SoulCore.status.NOT_FOUND;
    }

    /** Writes of events fired while a world ticks, per world, in the order they were made. */
    private static final Map<Integer, List<Runnable>> DEFERRED = new HashMap<>();

    /**
     * Whether a write that the running callback may not make (an event fired while its world
     * ticks, which only reads the world: WorldEdit's brush in PlayerInteractEvent) was queued for
     * the world's next tick. All writes queued in one tick run there in one task, in order.
     */
    private static boolean deferred(World world, int status, Runnable write) {
        if (status != SoulCore.status.WRONG_OWNER || Ctx.current().address() == 0) {
            return false;
        }
        int id = ((VWorld) world).id;
        List<Runnable> queue = DEFERRED.get(id);
        if (queue == null) {
            queue = new ArrayList<>();
            DEFERRED.put(id, queue);
            Layer.server.scheduler.onWorld(id, () -> {
                for (Runnable r : DEFERRED.remove(id)) {
                    try {
                        r.run();
                    } catch (RuntimeException e) {
                        Native.log(SoulCore.log_level.WARN, "Deferred world write failed: " + Native.trace(e));
                    }
                }
            });
        }
        queue.add(write);
        return true;
    }

    /** {@link #deferred} for the layer's other world writes. */
    static boolean defer(World world, int status, Runnable write) {
        return deferred(world, status, write);
    }

    /** {@link #deferred} of a write to a block's container or block entity; the event running now learns of it. */
    static boolean deferBlock(World world, int x, int y, int z, int status, Runnable write) {
        boolean queued = deferred(world, status, write);
        if (queued && Events.depth > 0) {
            EVENT_WRITES.get().add(new org.bukkit.Location(world, x, y, z));
        }
        return queued;
    }

    /** The blocks whose container or block entity a plugin wrote in the event running on this thread, the writes queued after it. */
    private static final ThreadLocal<List<org.bukkit.Location>> EVENT_WRITES = ThreadLocal.withInitial(ArrayList::new);

    /** An event that moves items starts: the writes queued by an earlier one concern it no more. */
    static void eventStarts() {
        EVENT_WRITES.get().clear();
    }

    /**
     * Whether a plugin wrote the container at {@code at} (a double chest's other half counts) in
     * the running event, queued after it: an event that moves its items (a click, a hopper's
     * move) must not happen then, else it moves the stacks as they were and the write undoes or
     * doubles them.
     */
    static boolean eventWrote(org.bukkit.Location at) {
        if (at == null) {
            return false;
        }
        for (org.bukkit.Location w : EVENT_WRITES.get()) {
            if (w.getWorld() == at.getWorld()
                    && w.getBlockY() == at.getBlockY()
                    && Math.abs(w.getBlockX() - at.getBlockX()) + Math.abs(w.getBlockZ() - at.getBlockZ()) <= 1) {
                return true;
            }
        }
        return false;
    }

    /**
     * Loads a chunk now, as Bukkit's block and chunk access does (the owner waits); false when it
     * cannot (outside a callback, another owner's world).
     */
    static boolean loadChunk(int world, int x, int z) {
        if (Ctx.current().equals(MemorySegment.NULL)) {
            return false;
        }
        var s = Native.scratchKept();
        return SoulChunks.load(Ctx.current(), s.world(Api.handle(world)), x, z) == SoulCore.status.OK;
    }

    /** The block state id at a position, -1 outside loaded chunks. */
    public static int state(World world, int x, int y, int z) {
        int cached = BlockCache.state((VWorld) world, x, y, z);
        if (cached >= 0) {
            return cached;
        }
        if (Ctx.asyncTask()) {
            return Layer.server.scheduler.onWorldAndWait(((VWorld) world).id, () -> state(world, x, y, z));
        }
        var s = Native.scratch();
        MemorySegment out = s.alloc(4);
        int status = SoulBlocks.get(Ctx.current(), world(s, world), s.pos(x, y, z), out);
        if (notLoaded(status) && loadChunk(((VWorld) world).id, x >> 4, z >> 4)) {
            status = SoulBlocks.get(Ctx.current(), world(s, world), s.pos(x, y, z), out);
        }
        if (notLoaded(status)) {
            return -1;
        }
        Ctx.check(status, "block read");
        return out.get(JAVA_INT, 0);
    }

    /** Sets a block state by id, with Vanilla's updates or without physics; false outside loaded chunks. */
    public static boolean setState(World world, int x, int y, int z, int state, boolean physics) {
        return setState(world, x, y, z, state, physics, 0);
    }

    /**
     * {@link #setState} as Bukkit's {@code BlockState.update}: a replaced block entity is removed
     * without dropping its contents.
     */
    static boolean setBukkitState(World world, int x, int y, int z, int state, boolean physics) {
        return setState(world, x, y, z, state, physics, NativeProps.skipBlockEntityDrops());
    }

    private static boolean setState(World world, int x, int y, int z, int state, boolean physics, int bits) {
        int status = setStateNow(world, x, y, z, state, physics, bits);
        if (notLoaded(status)) {
            return false;
        }
        if (deferred(world, status, () -> {
            int later = setStateNow(world, x, y, z, state, physics, bits);
            if (!notLoaded(later)) {
                Ctx.check(later, "block write");
            }
        })) {
            return true;
        }
        Ctx.check(status, "block write");
        return true;
    }

    private static int setStateNow(World world, int x, int y, int z, int state, boolean physics, int bits) {
        var s = Native.scratch();
        return SoulBlocks.set(
                Ctx.current(),
                world(s, world),
                s.pos(x, y, z),
                state,
                (physics ? SoulBlocks.set_mode.UPDATE : SoulBlocks.set_mode.NO_PHYSICS) | bits,
                s.alloc(4));
    }

    /** The text of a block state id, e.g. {@code minecraft:oak_log[axis=y]}; null for an unknown id. */
    public static String stateName(int state) {
        String[] table = names;
        if (state >= 0 && state < table.length && table[state] != null) {
            return table[state];
        }
        return slowName(state);
    }

    private static synchronized String slowName(int state) {
        if (state < 0) {
            return null;
        }
        Native.scratch();
        String name = Native.readString(buf -> SoulBlocks.state_text(Native.plugin, state, buf));
        if (name == null) {
            return null;
        }
        if (state >= names.length) {
            names = Arrays.copyOf(names, Math.max(state + 1, Math.max(1024, names.length * 2)));
        }
        names[state] = name;
        return name;
    }

    /** The id of a block state text, -1 when the server does not know it. */
    public static int stateId(String name) {
        var s = Native.scratch();
        MemorySegment out = s.alloc(4);
        if (SoulBlocks.parse_state(Native.plugin, s.str(name), out) != SoulCore.status.OK) {
            return -1;
        }
        return out.get(JAVA_INT, 0);
    }

    /**
     * A block type's states: {@code {default state, first state, state count, flags}} (flags from
     * {@code SoulData.block_type_flag}); null for an unknown block. A type's states have consecutive ids.
     */
    public static int[] blockType(String key) {
        MemorySegment info = blockTypeInfo(key);
        if (info == null) {
            return null;
        }
        int def = info.get(JAVA_INT, SoulData.BlockTypeInfo.default_state);
        int count = info.get(JAVA_INT, SoulData.BlockTypeInfo.state_count);
        int flags = info.get(JAVA_INT, SoulData.BlockTypeInfo.flags);
        if (Integer.toUnsignedLong(info.get(JAVA_INT, SoulData.BlockTypeInfo.size))
                >= SoulData.BlockTypeInfo.first_state + 4) {
            // data 1.8: the server says where the states start.
            return new int[] {def, info.get(JAVA_INT, SoulData.BlockTypeInfo.first_state), count, flags};
        }
        int first = def;
        String prefix = key + "[";
        while (first > 0 && first > def - count) {
            String name = stateName(first - 1);
            if (name == null || !(name.equals(key) || name.startsWith(prefix))) {
                break;
            }
            first--;
        }
        return new int[] {def, first, count, flags};
    }

    /** Spawn categories of the entity types, read once (Vanilla's mob categories). */
    private static volatile java.util.Map<org.bukkit.entity.EntityType, org.bukkit.entity.SpawnCategory> categories;

    /**
     * The spawn category of an entity type ({@code CraftSpawnCategory.toBukkit} of its mob
     * category); null for {@code UNKNOWN} and types the server does not know.
     */
    public static org.bukkit.entity.SpawnCategory spawnCategory(org.bukkit.entity.EntityType type) {
        var map = categories;
        if (map == null) {
            map = new java.util.EnumMap<>(org.bukkit.entity.EntityType.class);
            for (org.bukkit.entity.EntityType t : org.bukkit.entity.EntityType.values()) {
                org.bukkit.entity.SpawnCategory c = t == org.bukkit.entity.EntityType.UNKNOWN ? null : readCategory(t);
                if (c != null) {
                    map.put(t, c);
                }
            }
            categories = map;
        }
        return map.get(type);
    }

    private static org.bukkit.entity.SpawnCategory readCategory(org.bukkit.entity.EntityType type) {
        int key = Api.key(type.getKey().toString());
        if (key == 0) {
            return null;
        }
        var s = Native.scratch();
        MemorySegment info = s.alloc(SoulData.EntityTypeInfo.SIZE);
        info.set(JAVA_INT, SoulData.EntityTypeInfo.size, (int) SoulData.EntityTypeInfo.SIZE);
        if (SoulData.entity_type(Native.plugin, key, info) != SoulCore.status.OK) {
            return null;
        }
        return switch (info.get(JAVA_INT, SoulData.EntityTypeInfo.category)) {
            case SoulData.mob_category.MONSTER -> org.bukkit.entity.SpawnCategory.MONSTER;
            case SoulData.mob_category.CREATURE -> org.bukkit.entity.SpawnCategory.ANIMAL;
            case SoulData.mob_category.AMBIENT -> org.bukkit.entity.SpawnCategory.AMBIENT;
            case SoulData.mob_category.AXOLOTLS -> org.bukkit.entity.SpawnCategory.AXOLOTL;
            case SoulData.mob_category.UNDERGROUND_WATER_CREATURE ->
                org.bukkit.entity.SpawnCategory.WATER_UNDERGROUND_CREATURE;
            case SoulData.mob_category.WATER_CREATURE -> org.bukkit.entity.SpawnCategory.WATER_ANIMAL;
            case SoulData.mob_category.WATER_AMBIENT -> org.bukkit.entity.SpawnCategory.WATER_AMBIENT;
            default -> org.bukkit.entity.SpawnCategory.MISC;
        };
    }

    /** The {@code BlockTypeInfo} of a block type in the thread's scratch; null for an unknown block. */
    private static MemorySegment blockTypeInfo(String key) {
        int block = Api.key(key);
        if (block == 0) {
            return null;
        }
        var s = Native.scratch();
        MemorySegment info = s.alloc(SoulData.BlockTypeInfo.SIZE);
        info.set(JAVA_INT, SoulData.BlockTypeInfo.size, (int) SoulData.BlockTypeInfo.SIZE);
        return SoulData.block_type(Native.plugin, block, info) == SoulCore.status.OK ? info : null;
    }

    /** A block type's numbers: {@code {hardness, blast resistance, friction}}; null for an unknown block. */
    public static float[] blockFacts(String key) {
        MemorySegment info = blockTypeInfo(key);
        if (info == null) {
            return null;
        }
        return new float[] {
            info.get(JAVA_FLOAT, SoulData.BlockTypeInfo.hardness),
            info.get(JAVA_FLOAT, SoulData.BlockTypeInfo.blast_resistance),
            info.get(JAVA_FLOAT, SoulData.BlockTypeInfo.friction)
        };
    }

    /**
     * Captures a chunk on its world's owner (this thread runs its callback): the handle for
     * {@link #chunkCaptureNbt}; 0 when it is not allowed here (another world's task).
     */
    public static long chunkCapture(World world, int x, int z) {
        var s = Native.scratch();
        MemorySegment out = s.alloc(8);
        if (SoulChunks.capture(Ctx.current(), world(s, world), x, z, out) != SoulCore.status.OK) {
            return 0;
        }
        return out.get(JAVA_LONG, 0);
    }

    /** Completes a capture (any thread but a world's owner): Vanilla's chunk NBT, null for a chunk never saved. */
    public static byte[] chunkCaptureNbt(long handle) {
        var s = Native.scratch();
        MemorySegment sink = Native.sink(s);
        if (SoulChunks.capture_nbt(Native.plugin, handle, sink) != SoulCore.status.OK) {
            return null;
        }
        return Native.sunkBytes();
    }

    /** The block entity at a position as SNBT ({@code /data get block}), null without one. */
    public static String blockEntity(World world, int x, int y, int z) {
        var s = Native.scratch();
        return Native.readString(buf -> SoulBlocks.entity_nbt(Ctx.current(), world(s, world), s.pos(x, y, z), buf));
    }

    /** Merges SNBT into the block entity at a position ({@code /data merge block}); false without one. */
    public static boolean mergeBlockEntity(World world, int x, int y, int z, String snbt) {
        int status = mergeBlockEntityNow(world, x, y, z, snbt);
        return status == SoulCore.status.OK
                || deferBlock(world, x, y, z, status, () -> mergeBlockEntityNow(world, x, y, z, snbt));
    }

    /** The block entity at a position as binary NBT (a named root compound), null without one. */
    public static byte[] blockEntityNbt(World world, int x, int y, int z) {
        Map<String, Object> data = blockEntityData(world, x, y, z);
        return data.isEmpty() ? null : BinaryNbt.write(data);
    }

    /**
     * SNBT as binary NBT (a named root compound), for adapters whose own SNBT reader refuses
     * some of the server's text (WorldEdit's: empty compounds and lists); null when unreadable.
     */
    public static byte[] snbtToNbt(String snbt) {
        Map<String, Object> data = Snbt.compound(snbt);
        try {
            return data.isEmpty() ? null : BinaryNbt.write(data);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /** The block entity at a position as a compound (binary NBT where the server has it), empty without one. */
    static Map<String, Object> blockEntityData(World world, int x, int y, int z) {
        Map<String, Object> data = NativeBatch.blockEntity(world, x, y, z);
        return data != null ? data : Snbt.compound(blockEntity(world, x, y, z));
    }

    /** {@link #mergeBlockEntity} of a compound, as binary NBT where the server has it. */
    static boolean mergeBlockEntityData(World world, int x, int y, int z, Map<String, Object> data) {
        int status = NativeBatch.mergeBlockEntity(world, x, y, z, data);
        if (status == NativeBatch.MISSING) {
            return mergeBlockEntity(world, x, y, z, Snbt.write(data));
        }
        return status == SoulCore.status.OK
                || deferBlock(world, x, y, z, status, () -> NativeBatch.mergeBlockEntity(world, x, y, z, data));
    }

    private static int mergeBlockEntityNow(World world, int x, int y, int z, String snbt) {
        var s = Native.scratch();
        return SoulBlocks.merge_entity_nbt(Ctx.current(), world(s, world), s.pos(x, y, z), s.str(snbt));
    }

    /** The biome at a position, e.g. {@code minecraft:plains}; null outside loaded chunks. */
    public static String biome(World world, int x, int y, int z) {
        if (Ctx.asyncTask() && world instanceof VWorld w) {
            // a plugin's async task: read on the world, as Paper answers there
            return Layer.server.scheduler.onWorldAndWait(w.id, () -> biome(world, x, y, z));
        }
        var s = Native.scratch();
        MemorySegment out = s.alloc(4);
        if (SoulBlocks.biome(Ctx.current(), world(s, world), s.pos(x, y, z), out) != SoulCore.status.OK) {
            return null;
        }
        return Api.keyName(out.get(JAVA_INT, 0));
    }

    /** Sets the biome of a box ({@code /fillbiome}); false when it failed. */
    public static boolean setBiome(World world, int x0, int y0, int z0, int x1, int y1, int z1, String biome) {
        int key = Api.key(biome);
        if (key == 0) {
            return false;
        }
        int status = setBiomeNow(world, x0, y0, z0, x1, y1, z1, key);
        return status == SoulCore.status.OK
                || deferred(world, status, () -> setBiomeNow(world, x0, y0, z0, x1, y1, z1, key));
    }

    private static int setBiomeNow(World world, int x0, int y0, int z0, int x1, int y1, int z1, int key) {
        var s = Native.scratch();
        MemorySegment box = s.alloc(SoulCore.BlockBox.SIZE);
        box.set(JAVA_INT, SoulCore.BlockBox.min + SoulCore.BlockPos.x, Math.min(x0, x1));
        box.set(JAVA_INT, SoulCore.BlockBox.min + SoulCore.BlockPos.y, Math.min(y0, y1));
        box.set(JAVA_INT, SoulCore.BlockBox.min + SoulCore.BlockPos.z, Math.min(z0, z1));
        box.set(JAVA_INT, SoulCore.BlockBox.max + SoulCore.BlockPos.x, Math.max(x0, x1));
        box.set(JAVA_INT, SoulCore.BlockBox.max + SoulCore.BlockPos.y, Math.max(y0, y1));
        box.set(JAVA_INT, SoulCore.BlockBox.max + SoulCore.BlockPos.z, Math.max(z0, z1));
        return SoulBlocks.set_biome(Ctx.current(), world(s, world), box, key);
    }

    /** An entity's data as SNBT ({@code /data get entity}), null when it is gone. */
    public static String entityData(Entity entity) {
        java.util.Map<String, Object> removed = entity instanceof VEntity v ? v.removedData : null;
        if (removed != null) {
            synchronized (removed) {
                return Snbt.write(removed);
            }
        }
        int world = VEntityTraits.asyncWorld(entity);
        if (world >= 0) {
            // a plugin's async task: read on the entity's world, as Paper answers there
            return Layer.server.scheduler.onWorldAndWait(world, () -> entityData(entity));
        }
        var s = Native.scratch();
        return Native.readString(buf -> SoulEntities.nbt(Ctx.current(), s.uuid(entity.getUniqueId()), buf));
    }

    /** Spawns an entity as {@code /summon} does (type, position, SNBT data or empty); null when it failed. */
    public static Entity spawn(World world, String type, double x, double y, double z, String snbt) {
        int kind = Api.key(type);
        if (kind == 0) {
            return null;
        }
        // a plugin's spawn: its events as for World.spawn (a vehicle's VehicleCreateEvent)
        Boolean outer = WorldEvents.PLUGIN_SPAWN.get();
        if (outer == null) {
            WorldEvents.PLUGIN_SPAWN.set(Boolean.TRUE);
        }
        Spawned spawned;
        try {
            spawned = spawnNow(world, kind, x, y, z, snbt);
        } finally {
            if (outer == null) {
                WorldEvents.PLUGIN_SPAWN.remove();
            }
        }
        if (spawned.status() == SoulCore.status.OK) {
            return VEntity.create((VWorld) world, spawned.uuid());
        }
        org.bukkit.entity.EntityType bukkitType =
                org.bukkit.Registry.ENTITY_TYPE.get(org.bukkit.NamespacedKey.fromString(type));
        if (spawned.status() != SoulCore.status.WRONG_OWNER || bukkitType == null) {
            return null;
        }
        // An event fired while the world ticks: the entity comes in the world's next tick, with
        // its UUID chosen now (as World.spawn in such an event).
        UUID uuid = UUID.randomUUID();
        String withId = VWorld.withUuid(snbt, uuid);
        if (!deferred(
                world,
                spawned.status(),
                () -> Ctx.check(spawnNow(world, kind, x, y, z, withId).status(), "spawn " + type))) {
            return null;
        }
        return VEntity.pending((VWorld) world, uuid, bukkitType, new org.bukkit.Location(world, x, y, z));
    }

    /** A spawn's status and, when it succeeded, the entity's UUID. */
    private record Spawned(int status, UUID uuid) {}

    private static Spawned spawnNow(World world, int kind, double x, double y, double z, String snbt) {
        var s = Native.scratch();
        MemorySegment spec = s.alloc(SoulEntities.SpawnSpec.SIZE);
        spec.fill((byte) 0);
        spec.set(JAVA_INT, SoulEntities.SpawnSpec.size, (int) SoulEntities.SpawnSpec.SIZE);
        spec.set(JAVA_INT, SoulEntities.SpawnSpec.kind, kind);
        spec.set(JAVA_DOUBLE, SoulEntities.SpawnSpec.pos + SoulCore.Vec3.x, x);
        spec.set(JAVA_DOUBLE, SoulEntities.SpawnSpec.pos + SoulCore.Vec3.y, y);
        spec.set(JAVA_DOUBLE, SoulEntities.SpawnSpec.pos + SoulCore.Vec3.z, z);
        MemorySegment.copy(s.str(snbt == null ? "" : snbt), 0, spec, SoulEntities.SpawnSpec.nbt, SoulCore.Str.SIZE);
        MemorySegment out = s.alloc(SoulCore.Uuid.SIZE);
        int status = SoulEntities.spawn(Ctx.current(), world(s, world), spec, out);
        return new Spawned(status, status == SoulCore.status.OK ? Native.uuid(out) : null);
    }

    /**
     * A player by UUID: an online one, else one who is logging in (its first play packets, such
     * as {@code login}, go out before it joins); null for none.
     */
    public static org.bukkit.entity.Player joiningPlayer(UUID id) {
        return Layer.server == null ? null : Layer.server.joining(id);
    }
}
