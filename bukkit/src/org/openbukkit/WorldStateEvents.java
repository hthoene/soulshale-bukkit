// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;
import static org.openbukkit.Events.world;

import io.papermc.paper.event.world.StructuresLocateEvent;
import java.lang.foreign.MemorySegment;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.event.Event;
import org.bukkit.event.weather.ThunderChangeEvent;
import org.bukkit.event.weather.WeatherChangeEvent;
import org.bukkit.event.world.ChunkLoadEvent;
import org.bukkit.event.world.ChunkUnloadEvent;
import org.bukkit.event.world.PortalCreateEvent;
import org.bukkit.event.world.WorldSaveEvent;
import org.bukkit.event.world.WorldUnloadEvent;
import org.bukkit.generator.structure.Structure;
import org.openbukkit.abi.SoulCore;
import org.openbukkit.abi.SoulEvents;
import org.openbukkit.abi.SoulWorlds;

/**
 * Native world events → Bukkit events: chunks loading and unloading, worlds saving and
 * unloading, weather changes (rain and thunder) and structure searches.
 */
final class WorldStateEvents {
    private WorldStateEvents() {}

    static void kinds(Map<Class<? extends Event>, Integer> m) {
        m.put(ChunkLoadEvent.class, SoulEvents.event.CHUNK_LOAD);
        m.put(ChunkUnloadEvent.class, SoulEvents.event.CHUNK_UNLOAD);
        m.put(WorldSaveEvent.class, SoulEvents.event.WORLD_SAVE);
        m.put(WeatherChangeEvent.class, SoulEvents.event.WEATHER_CHANGE);
        m.put(ThunderChangeEvent.class, SoulEvents.event.WEATHER_CHANGE);
        m.put(WorldUnloadEvent.class, SoulEvents.event.WORLD_UNLOAD);
        m.put(org.bukkit.event.world.ChunkPopulateEvent.class, SoulEvents.event.CHUNK_LOAD);
        m.put(org.bukkit.event.world.EntitiesUnloadEvent.class, SoulEvents.event.CHUNK_UNLOAD);
        m.put(org.bukkit.event.world.EntitiesLoadEvent.class, SoulEvents.event.CHUNK_LOAD);
        m.put(org.bukkit.event.world.TimeSkipEvent.class, SoulEvents.event.TIME_SKIP);
        m.put(org.bukkit.event.world.ClockTimeSkipEvent.class, SoulEvents.event.TIME_SKIP);
        m.put(PortalCreateEvent.class, SoulEvents.event.PORTAL_CREATE);
        m.put(StructuresLocateEvent.class, SoulEvents.event.STRUCTURES_LOCATE);
    }

    static Events.State create(int kind, MemorySegment h) {
        return switch (kind) {
            case SoulEvents.event.CHUNK_LOAD, SoulEvents.event.CHUNK_UNLOAD ->
                chunk(kind, h.reinterpret(SoulEvents.ChunkEvent.SIZE));
            case SoulEvents.event.WORLD_SAVE, SoulEvents.event.WORLD_UNLOAD ->
                worldEvent(kind, h.reinterpret(SoulEvents.WorldEvent.SIZE));
            case SoulEvents.event.WEATHER_CHANGE -> weather(h.reinterpret(SoulEvents.WeatherChangeEvent.SIZE));
            case SoulEvents.event.PORTAL_CREATE -> portal(h.reinterpret(SoulEvents.PortalCreateEvent.SIZE));
            case SoulEvents.event.TIME_SKIP -> timeSkip(h.reinterpret(SoulEvents.TimeSkipEvent.SIZE));
            case SoulEvents.event.STRUCTURES_LOCATE ->
                structuresLocate(h.reinterpret(SoulEvents.StructuresLocateEvent.SIZE));
            default -> null;
        };
    }

    private static Events.State chunk(int kind, MemorySegment e) {
        boolean load = kind == SoulEvents.event.CHUNK_LOAD;
        VWorld w = world(e, SoulEvents.ChunkEvent.world);
        boolean generated = e.get(JAVA_INT, SoulEvents.ChunkEvent.generated) != 0;
        if (w == null
                || !(load
                        ? EventStates.listens(
                                ChunkLoadEvent.class,
                                org.bukkit.event.world.ChunkPopulateEvent.class,
                                org.bukkit.event.world.EntitiesLoadEvent.class)
                        : EventStates.listens(
                                ChunkUnloadEvent.class, org.bukkit.event.world.EntitiesUnloadEvent.class))) {
            return null;
        }
        var chunk = w.getChunkAt(e.get(JAVA_INT, SoulEvents.ChunkEvent.x), e.get(JAVA_INT, SoulEvents.ChunkEvent.z));
        List<Event> events = new ArrayList<>(2);
        if (load) {
            if (Events.listens(ChunkLoadEvent.class)) {
                events.add(new ChunkLoadEvent(chunk, generated));
            }
            // A new chunk is complete with its features when it loads: populated now.
            if (generated && Events.listens(org.bukkit.event.world.ChunkPopulateEvent.class)) {
                events.add(new org.bukkit.event.world.ChunkPopulateEvent(chunk));
            }
            // The chunk's entities load with it (where the server has no event of its own).
            if (!ServerStateEvents.NATIVE && Events.listens(org.bukkit.event.world.EntitiesLoadEvent.class)) {
                events.add(new org.bukkit.event.world.EntitiesLoadEvent(chunk, List.of(chunk.getEntities())));
            }
        } else {
            if (!ServerStateEvents.NATIVE && Events.listens(org.bukkit.event.world.EntitiesUnloadEvent.class)) {
                events.add(new org.bukkit.event.world.EntitiesUnloadEvent(chunk, List.of(chunk.getEntities())));
            }
            if (Events.listens(ChunkUnloadEvent.class)) {
                events.add(new ChunkUnloadEvent(chunk, true));
            }
        }
        if (events.isEmpty()) {
            return null;
        }
        if (!load) {
            return new EventStates.Fire(e, events, null);
        }
        w.loadEventChunk = VWorld.packChunk(chunk.getX(), chunk.getZ());
        return new EventStates.Fire(e, events, null).then(() -> w.loadEventChunk = VWorld.NO_CHUNK);
    }

    /** The world clock of a world for time skip events (the world's own). */
    static io.papermc.paper.world.WorldClock clock(VWorld w) {
        org.bukkit.NamespacedKey key = w.getKey();
        return new io.papermc.paper.world.WorldClock() {
            @Override
            public org.bukkit.NamespacedKey getKey() {
                return key;
            }
        };
    }

    private static Events.State timeSkip(MemorySegment e) {
        VWorld w = world(e, SoulEvents.TimeSkipEvent.world);
        if (w == null
                || !EventStates.listens(
                        org.bukkit.event.world.TimeSkipEvent.class, org.bukkit.event.world.ClockTimeSkipEvent.class)) {
            return null;
        }
        var reason = switch (e.get(JAVA_INT, SoulEvents.TimeSkipEvent.reason)) {
            case SoulEvents.time_skip_reason.COMMAND -> org.bukkit.event.world.ClockTimeSkipEvent.SkipReason.COMMAND;
            case SoulEvents.time_skip_reason.CUSTOM -> org.bukkit.event.world.ClockTimeSkipEvent.SkipReason.CUSTOM;
            default -> org.bukkit.event.world.ClockTimeSkipEvent.SkipReason.NIGHT_SKIP;
        };
        long ticks = e.get(java.lang.foreign.ValueLayout.JAVA_LONG, SoulEvents.TimeSkipEvent.ticks);
        // TimeSkipEvent is a ClockTimeSkipEvent: listeners of either get it.
        var event = new org.bukkit.event.world.TimeSkipEvent(w, clock(w), reason, ticks);
        return EventStates.Fire.of(
                e,
                event,
                () -> e.set(
                        java.lang.foreign.ValueLayout.JAVA_LONG,
                        SoulEvents.TimeSkipEvent.ticks,
                        event.getSkipAmount()));
    }

    /**
     * A structure search is about to run (Paper's {@code StructuresLocateEvent}): listeners may
     * cancel it, give its result or change the structures, the radius and whether only unexplored
     * structures count. Structures the registry does not know are left out of the list.
     */
    private static Events.State structuresLocate(MemorySegment e) {
        VWorld w = world(e, SoulEvents.StructuresLocateEvent.world);
        if (w == null || !Events.listens(StructuresLocateEvent.class)) {
            return null;
        }
        int[] origin = WorldEvents.pos(e, SoulEvents.StructuresLocateEvent.origin);
        long list = SoulEvents.StructuresLocateEvent.structures;
        long count = e.get(JAVA_LONG, list + SoulCore.Items.len);
        MemorySegment keys = e.get(ADDRESS, list + SoulCore.Items.ptr).reinterpret(count * JAVA_INT.byteSize());
        List<Structure> structures = new ArrayList<>((int) count);
        for (long i = 0; i < count; i++) {
            Structure st = structure(Api.keyName(keys.getAtIndex(JAVA_INT, i)));
            if (st != null) {
                structures.add(st);
            }
        }
        List<Structure> before = List.copyOf(structures);
        var event = new StructuresLocateEvent(
                w,
                new org.bukkit.Location(w, origin[0], origin[1], origin[2]),
                structures,
                e.get(JAVA_INT, SoulEvents.StructuresLocateEvent.radius),
                e.get(JAVA_INT, SoulEvents.StructuresLocateEvent.find_unexplored) != 0);
        return EventStates.Fire.of(e, event, () -> {
            e.set(JAVA_INT, SoulEvents.StructuresLocateEvent.radius, event.getRadius());
            e.set(JAVA_INT, SoulEvents.StructuresLocateEvent.find_unexplored, event.shouldFindUnexplored() ? 1 : 0);
            if (!event.getStructures().equals(before)) {
                StringBuilder ids = new StringBuilder();
                for (Structure st : event.getStructures()) {
                    ids.append(ids.isEmpty() ? "" : " ").append(st.getKey());
                }
                Events.setText(
                        e.get(ADDRESS, SoulEvents.StructuresLocateEvent.structures_out),
                        ids.toString(),
                        SoulCore.text_format.PLAIN);
            }
            StructuresLocateEvent.Result result = event.getResult();
            e.set(JAVA_INT, SoulEvents.StructuresLocateEvent.found, result == null ? 0 : 1);
            if (result != null) {
                long at = SoulEvents.StructuresLocateEvent.result;
                e.set(JAVA_INT, at + SoulCore.BlockPos.x, result.pos().blockX());
                e.set(JAVA_INT, at + SoulCore.BlockPos.y, result.pos().blockY());
                e.set(JAVA_INT, at + SoulCore.BlockPos.z, result.pos().blockZ());
                e.set(
                        JAVA_INT,
                        SoulEvents.StructuresLocateEvent.result_structure,
                        Api.key(result.structure().getKey().toString()));
            }
        });
    }

    private static Structure structure(String key) {
        NamespacedKey k = key == null ? null : NamespacedKey.fromString(key);
        return k == null ? null : Registry.STRUCTURE.get(k);
    }

    /**
     * A nether portal is about to be lit (by fire, or for a traveller's way back): its blocks are
     * given as the portal block at its lowest corner, which tells plugins the portal's kind.
     */
    private static Events.State portal(MemorySegment e) {
        VWorld w = world(e, SoulEvents.PortalCreateEvent.world);
        if (w == null || !Events.listens(PortalCreateEvent.class)) {
            return null;
        }
        java.util.UUID id = Events.uuid(e, SoulEvents.PortalCreateEvent.entity);
        org.bukkit.entity.Entity entity = id.getMostSignificantBits() == 0 && id.getLeastSignificantBits() == 0
                ? null
                : WorldEvents.entity(w, id, null);
        org.bukkit.block.BlockState corner = WorldEvents.block(w, WorldEvents.pos(e, SoulEvents.PortalCreateEvent.pos))
                .getState();
        corner.setType(org.bukkit.Material.NETHER_PORTAL);
        return EventStates.Fire.of(
                e,
                new PortalCreateEvent(
                        new java.util.ArrayList<>(java.util.List.of(corner)),
                        w,
                        entity,
                        entity == null
                                ? PortalCreateEvent.CreateReason.FIRE
                                : PortalCreateEvent.CreateReason.NETHER_PAIR));
    }

    private static Events.State worldEvent(int kind, MemorySegment e) {
        VWorld w = world(e, SoulEvents.WorldEvent.world);
        boolean save = kind == SoulEvents.event.WORLD_SAVE;
        if (w == null || !Events.listens(save ? WorldSaveEvent.class : WorldUnloadEvent.class)) {
            return null;
        }
        return EventStates.Fire.of(e, save ? new WorldSaveEvent(w) : new WorldUnloadEvent(w));
    }

    private static Events.State weather(MemorySegment e) {
        VWorld w = world(e, SoulEvents.WeatherChangeEvent.world);
        if (w == null || !EventStates.listens(WeatherChangeEvent.class, ThunderChangeEvent.class)) {
            return null;
        }
        int to = e.get(JAVA_INT, SoulEvents.WeatherChangeEvent.to);
        int from = e.get(JAVA_INT, SoulEvents.WeatherChangeEvent.from);
        boolean rainNow = to != SoulWorlds.weather.CLEAR;
        boolean thunderNow = to == SoulWorlds.weather.THUNDER;
        boolean thunderBefore = from == SoulWorlds.weather.THUNDER;
        boolean command = false;
        if (NativeProps.hasEventCauses()) {
            // the thunder flag itself: it is kept while it does not rain
            int thunder = e.get(JAVA_INT, SoulEvents.WeatherChangeEvent.thunder);
            thunderBefore = (thunder & SoulEvents.weather_thunder.BEFORE) != 0;
            thunderNow = (thunder & SoulEvents.weather_thunder.NOW) != 0;
            command = e.get(JAVA_INT, SoulEvents.WeatherChangeEvent.cause) == SoulEvents.weather_cause.COMMAND;
        }
        List<Event> events = new ArrayList<>();
        if (rainNow != (from != SoulWorlds.weather.CLEAR) && Events.listens(WeatherChangeEvent.class)) {
            events.add(new WeatherChangeEvent(
                    w, rainNow, command ? WeatherChangeEvent.Cause.COMMAND : WeatherChangeEvent.Cause.NATURAL));
        }
        if (thunderNow != thunderBefore && Events.listens(ThunderChangeEvent.class)) {
            events.add(new ThunderChangeEvent(
                    w, thunderNow, command ? ThunderChangeEvent.Cause.COMMAND : ThunderChangeEvent.Cause.NATURAL));
        }
        return events.isEmpty() ? null : new EventStates.Fire(e, events, null);
    }
}
