// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.lang.foreign.MemorySegment;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.bukkit.event.Cancellable;
import org.bukkit.event.Event;
import org.bukkit.event.EventPriority;
import org.bukkit.plugin.RegisteredListener;
import org.openbukkit.abi.SoulEvents;

/**
 * The native events of the areas in {@link PlayerEvents}, {@link EntityEvents},
 * {@link BlockEvents}, {@link ContainerEvents}, {@link WorldStateEvents}, {@link VehicleEvents},
 * {@link MenuEvents}, {@link PlayerMenuEvents}, {@link TradeEvents} and {@link CookEvents}: their
 * Bukkit event classes and the state that runs one native event's Bukkit events through the
 * priorities.
 */
final class EventStates {
    private EventStates() {}

    /** The native kinds of {@link BlockSystemEvents} and {@link WorldSystemEvents}. */
    private static final java.util.Set<Integer> SYSTEM_KINDS = systemKinds();

    private static java.util.Set<Integer> systemKinds() {
        Map<Class<? extends Event>, Integer> k = new HashMap<>();
        BlockSystemEvents.kinds(k);
        WorldSystemEvents.kinds(k);
        return java.util.Set.copyOf(k.values());
    }

    /** The Bukkit event classes (internal names) of these areas → native kinds. */
    static void kinds(Map<String, Integer> m) {
        Map<Class<? extends Event>, Integer> k = new HashMap<>();
        PlayerEvents.kinds(k);
        EntityEvents.kinds(k);
        BlockEvents.kinds(k);
        ContainerEvents.kinds(k);
        WorldStateEvents.kinds(k);
        BlockSystemEvents.kinds(k);
        WorldSystemEvents.kinds(k);
        LivingEvents.kinds(k);
        PlayerActionEvents.kinds(k);
        GameplayEvents.kinds(k);
        ActionEvents.kinds(k);
        ClientEvents.kinds(k);
        VehicleEvents.kinds(k);
        MenuEvents.kinds(k);
        PlayerMenuEvents.kinds(k);
        TradeEvents.kinds(k);
        CookEvents.kinds(k);
        ProtectionEvents.kinds(k);
        PaperEvents.kinds(k);
        // Last: where the server fires them, its events replace the layer's emulations above.
        ServerStateEvents.kinds(k);
        k.forEach((c, kind) -> m.put(c.getName().replace('.', '/'), kind));
    }

    /** The state of a native event of these areas; null when no listener wants it. */
    static Events.State create(int kind, MemorySegment header) {
        if (SYSTEM_KINDS.contains(kind)) {
            return BlockSystemEvents.create(kind, header);
        }
        if (kind >= SoulEvents.event.CHUNK_LOAD && kind <= SoulEvents.event.WORLD_UNLOAD
                || kind == SoulEvents.event.STRUCTURES_LOCATE) {
            return WorldStateEvents.create(kind, header);
        }
        if (kind >= SoulEvents.event.VEHICLE_CREATE && kind <= SoulEvents.event.VEHICLE_ENTITY_COLLISION) {
            return VehicleEvents.create(kind, header);
        }
        if (kind >= SoulEvents.event.TAB_COMPLETE && kind <= SoulEvents.event.PERMISSIONS_CHANGED
                || kind >= SoulEvents.event.TICK_START && kind <= SoulEvents.event.RESOURCES_RELOADED
                || kind == SoulEvents.event.ENTITIES_LOAD
                || kind == SoulEvents.event.ENTITIES_UNLOAD) {
            return ServerStateEvents.create(kind, header);
        }
        Events.State s = GameplayEvents.create(kind, header);
        if (s == null) {
            s = ActionEvents.create(kind, header);
        }
        if (s == null) {
            s = PlayerEvents.create(kind, header);
        }
        if (s == null) {
            s = EntityEvents.create(kind, header);
        }
        if (s == null) {
            s = BlockEvents.create(kind, header);
        }
        if (s == null) {
            s = LivingEvents.create(kind, header);
        }
        if (s == null) {
            s = PlayerActionEvents.create(kind, header);
        }
        if (s == null) {
            s = ClientEvents.create(kind, header);
        }
        if (s == null) {
            s = ContainerEvents.create(kind, header);
        }
        if (s == null) {
            s = MenuEvents.create(kind, header);
        }
        if (s == null) {
            s = PlayerMenuEvents.create(kind, header);
        }
        if (s == null) {
            s = TradeEvents.create(kind, header);
        }
        if (s == null) {
            s = ProtectionEvents.create(kind, header);
        }
        return s == null ? CookEvents.create(kind, header) : s;
    }

    /**
     * Native kinds the listened ones need as well. A Bukkit event without a handler list of its
     * own shares its parent's, so the parent's listeners get it too (as on Paper): {@code
     * PrepareInventoryResultEvent} anvils, {@code BlockCookEvent} furnaces, {@code
     * InventoryBlockStartEvent} all three starts, {@code VehicleCollisionEvent} blocks, {@code
     * InventoryClickEvent} crafts and creative slots. Menu events need the open menu (its view).
     */
    static void implied(Set<Integer> kinds) {
        if (kinds.contains(SoulEvents.event.PREPARE_RESULT)) {
            kinds.add(SoulEvents.event.ANVIL_PREPARE);
        }
        if (kinds.contains(SoulEvents.event.CAMPFIRE_COOK)) {
            kinds.add(SoulEvents.event.FURNACE_SMELT);
        }
        if (kinds.contains(SoulEvents.event.VEHICLE_ENTITY_COLLISION)) {
            kinds.add(SoulEvents.event.VEHICLE_BLOCK_COLLISION);
        }
        List<Integer> starts = List.of(
                SoulEvents.event.FURNACE_START_SMELT, SoulEvents.event.CAMPFIRE_START, SoulEvents.event.BREWING_START);
        if (starts.stream().anyMatch(kinds::contains)) {
            kinds.addAll(starts);
        }
        List<Integer> menus = List.of(
                SoulEvents.event.INVENTORY_OPEN,
                SoulEvents.event.INVENTORY_CLICK,
                SoulEvents.event.INVENTORY_DRAG,
                SoulEvents.event.INVENTORY_CLOSE,
                SoulEvents.event.CRAFT_PREPARE,
                SoulEvents.event.CRAFT_ITEM,
                SoulEvents.event.ANVIL_PREPARE,
                SoulEvents.event.ENCHANT_ITEM,
                SoulEvents.event.PREPARE_RESULT,
                SoulEvents.event.ENCHANT_PREPARE,
                SoulEvents.event.INVENTORY_CREATIVE,
                SoulEvents.event.TRADE_SELECT,
                SoulEvents.event.PLAYER_TRADE,
                SoulEvents.event.MENU_SELECT,
                SoulEvents.event.BUNDLE_SELECT,
                SoulEvents.event.ANVIL_DAMAGE,
                SoulEvents.event.BEACON_EFFECT);
        if (menus.stream().anyMatch(kinds::contains)) {
            kinds.addAll(List.of(
                    SoulEvents.event.INVENTORY_OPEN,
                    SoulEvents.event.INVENTORY_CLOSE,
                    SoulEvents.event.INVENTORY_CLICK,
                    SoulEvents.event.CRAFT_ITEM,
                    SoulEvents.event.INVENTORY_CREATIVE));
        }
    }

    /** Whether any of the classes has a listener. */
    @SafeVarargs
    static boolean listens(Class<? extends Event>... types) {
        for (Class<? extends Event> t : types) {
            if (Events.listens(t)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Bukkit events of one native event, called in order at each priority; any cancelled one
     * cancels the native event. {@code after} writes the other changes back after each stage
     * before {@code MONITOR}.
     */
    static final class Fire extends Events.State {
        private final List<Event> events;
        /** Whether any of the events can be cancelled (their state is written back after each stage). */
        private final boolean cancellable;

        private final Runnable after;
        private Runnable done;
        /** Whether an event after a cancelled one is not fired any further (Paper fires it only after one that went through). */
        private boolean chain;

        Fire(MemorySegment header, List<Event> events, Runnable after) {
            super(header);
            this.events = events;
            this.after = after;
            boolean any = false;
            for (Event e : events) {
                if (e instanceof Cancellable c) {
                    c.setCancelled(cancelled());
                    any = true;
                }
            }
            this.cancellable = any;
        }

        static Fire of(MemorySegment header, Event event) {
            return event == null ? null : new Fire(header, List.of(event), null);
        }

        static Fire of(MemorySegment header, Event event, Runnable after) {
            return event == null ? null : new Fire(header, List.of(event), after);
        }

        /** The events as a chain: one is fired only while those before it are not cancelled. */
        Fire chain() {
            this.chain = true;
            return this;
        }

        /** Cancels the events before the {@code MONITOR} stage whenever {@code veto} answers true. */
        Fire veto(java.util.function.BooleanSupplier veto) {
            this.veto = veto;
            return this;
        }

        private java.util.function.BooleanSupplier veto;

        private void vetoed() {
            if (veto != null && veto.getAsBoolean()) {
                for (Event e : events) {
                    if (e instanceof Cancellable c) {
                        c.setCancelled(true);
                    }
                }
            }
        }

        /** Runs {@code done} after the {@code MONITOR} stage. */
        Fire then(Runnable done) {
            this.done = done;
            return this;
        }

        @Override
        void done() {
            if (done != null) {
                done.run();
            }
        }

        /**
         * One event without write-backs between stages: one pass over its listeners, which
         * its handler list keeps in priority order (as Paper calls them); whether it is
         * cancelled is written back before the first {@code MONITOR} listener.
         */
        @Override
        void allStages() {
            if (events.size() != 1 || after != null) {
                super.allStages();
                return;
            }
            Event e = events.get(0);
            boolean written = !cancellable;
            for (RegisteredListener l : e.getHandlers().getRegisteredListeners()) {
                if (!written && l.getPriority() == EventPriority.MONITOR) {
                    vetoed();
                    cancel(((Cancellable) e).isCancelled());
                    written = true;
                }
                VPluginManager.callListener(e, l);
            }
            if (!written) {
                vetoed();
                cancel(((Cancellable) e).isCancelled());
            }
            done();
        }

        @Override
        void stage(EventPriority p) {
            boolean cancelled = false;
            for (Event e : events) {
                if (chain && cancelled) {
                    break;
                }
                if (e instanceof Cancellable c) {
                    c.setCancelled(c.isCancelled() || cancelled);
                }
                Layer.server.pluginManager.call(e, p);
                cancelled |= e instanceof Cancellable c && c.isCancelled();
            }
            if (p != EventPriority.MONITOR) {
                if (veto != null && veto.getAsBoolean()) {
                    vetoed();
                    cancelled = true;
                }
                if (cancellable) {
                    cancel(cancelled);
                }
                if (after != null) {
                    after.run();
                }
            }
        }
    }
}
