// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_DOUBLE;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;
import static org.openbukkit.Events.str;
import static org.openbukkit.Events.uuid;
import static org.openbukkit.Events.world;

import io.papermc.paper.event.inventory.ItemCraftedEvent;
import io.papermc.paper.event.inventory.PrepareHopperTransferEvent;
import java.lang.foreign.MemorySegment;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.bukkit.NamespacedKey;
import org.bukkit.block.Block;
import org.bukkit.block.Container;
import org.bukkit.entity.Entity;
import org.bukkit.event.Event;
import org.bukkit.event.EventPriority;
import org.bukkit.event.inventory.BrewEvent;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.CraftItemEvent;
import org.bukkit.event.inventory.FurnaceBurnEvent;
import org.bukkit.event.inventory.FurnaceExtractEvent;
import org.bukkit.event.inventory.FurnaceSmeltEvent;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryMoveItemEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.event.inventory.PrepareAnvilEvent;
import org.bukkit.inventory.BrewerInventory;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.InventoryView;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.Recipe;
import org.openbukkit.abi.SoulCore;
import org.openbukkit.abi.SoulEvents;

/**
 * Native container events → Bukkit events: furnaces smelting, burning fuel and giving their
 * results, brewing, hoppers moving items (with Paper's transfer preparation) and players taking
 * crafting results (with Paper's crafted event).
 */
final class ContainerEvents {
    private ContainerEvents() {}

    static void kinds(Map<Class<? extends Event>, Integer> m) {
        m.put(FurnaceSmeltEvent.class, SoulEvents.event.FURNACE_SMELT);
        m.put(FurnaceBurnEvent.class, SoulEvents.event.FURNACE_BURN);
        m.put(FurnaceExtractEvent.class, SoulEvents.event.FURNACE_EXTRACT);
        m.put(BrewEvent.class, SoulEvents.event.BREW);
        m.put(InventoryMoveItemEvent.class, SoulEvents.event.INVENTORY_MOVE_ITEM);
        m.put(CraftItemEvent.class, SoulEvents.event.CRAFT_ITEM);
        m.put(PrepareAnvilEvent.class, SoulEvents.event.ANVIL_PREPARE);
        m.put(PrepareHopperTransferEvent.class, SoulEvents.event.INVENTORY_MOVE_ITEM);
        m.put(ItemCraftedEvent.class, SoulEvents.event.CRAFT_ITEM);
    }

    static Events.State create(int kind, MemorySegment h) {
        return switch (kind) {
            case SoulEvents.event.FURNACE_SMELT -> smelt(h.reinterpret(SoulEvents.SmeltEvent.SIZE));
            case SoulEvents.event.FURNACE_BURN -> burn(h.reinterpret(SoulEvents.FuelBurnEvent.SIZE));
            case SoulEvents.event.FURNACE_EXTRACT -> extract(h.reinterpret(SoulEvents.FurnaceExtractEvent.SIZE));
            case SoulEvents.event.BREW -> brew(h.reinterpret(SoulEvents.BrewEvent.SIZE));
            case SoulEvents.event.INVENTORY_MOVE_ITEM -> move(h.reinterpret(SoulEvents.ItemMoveEvent.SIZE));
            case SoulEvents.event.CRAFT_ITEM -> craft(h.reinterpret(SoulEvents.CraftEvent.SIZE));
            case SoulEvents.event.ANVIL_PREPARE -> AnvilPrepare.of(h.reinterpret(SoulEvents.AnvilPrepareEvent.SIZE));
            default -> null;
        };
    }

    /** Writes a changed stack into a stack handle field (a new handle the host takes). */
    static Runnable stackBack(
            MemorySegment e, long offset, java.util.function.Supplier<ItemStack> now, ItemStack first) {
        ItemStack[] written = {first.clone()};
        return () -> {
            ItemStack s = now.get();
            ItemStack v = s == null ? ItemStack.empty() : s;
            if (!v.equals(written[0])) {
                written[0] = v.clone();
                e.set(JAVA_LONG, offset, v.isEmpty() ? SoulCore.item_stack.EMPTY : Api.stack(VItemStack.snbt(v)));
            }
        };
    }

    private static Events.State smelt(MemorySegment e) {
        VWorld w = world(e, SoulEvents.SmeltEvent.world);
        if (w == null || !Events.listens(FurnaceSmeltEvent.class)) {
            return null;
        }
        Block block = WorldEvents.block(w, WorldEvents.pos(e, SoulEvents.SmeltEvent.pos));
        ItemStack result = WorldEvents.stack(e, SoulEvents.SmeltEvent.result);
        FurnaceSmeltEvent event =
                new FurnaceSmeltEvent(block, WorldEvents.stack(e, SoulEvents.SmeltEvent.input), result);
        return EventStates.Fire.of(e, event, stackBack(e, SoulEvents.SmeltEvent.result, event::getResult, result));
    }

    private static Events.State burn(MemorySegment e) {
        VWorld w = world(e, SoulEvents.FuelBurnEvent.world);
        if (w == null || !Events.listens(FurnaceBurnEvent.class)) {
            return null;
        }
        Block block = WorldEvents.block(w, WorldEvents.pos(e, SoulEvents.FuelBurnEvent.pos));
        FurnaceBurnEvent event = new FurnaceBurnEvent(
                block,
                WorldEvents.stack(e, SoulEvents.FuelBurnEvent.fuel),
                e.get(JAVA_INT, SoulEvents.FuelBurnEvent.burn_ticks));
        return EventStates.Fire.of(e, event, () -> {
            e.set(JAVA_INT, SoulEvents.FuelBurnEvent.burn_ticks, event.getBurnTime());
            if (!event.isBurning()) {
                event.setCancelled(true);
                e.set(JAVA_INT, SoulCore.EventHeader.cancelled, 1);
            }
        });
    }

    private static Events.State extract(MemorySegment e) {
        VPlayer p = Layer.server.players.get(uuid(e, SoulEvents.FurnaceExtractEvent.player));
        if (p == null || !(p.getWorld() instanceof VWorld w) || !Events.listens(FurnaceExtractEvent.class)) {
            return null;
        }
        Block block = WorldEvents.block(w, WorldEvents.pos(e, SoulEvents.FurnaceExtractEvent.pos));
        ItemStack item = WorldEvents.stack(e, SoulEvents.FurnaceExtractEvent.item);
        FurnaceExtractEvent event = new FurnaceExtractEvent(
                p, block, item, item.getAmount(), e.get(JAVA_INT, SoulEvents.FurnaceExtractEvent.experience));
        return EventStates.Fire.of(
                e, event, () -> e.set(JAVA_INT, SoulEvents.FurnaceExtractEvent.experience, event.getExpToDrop()));
    }

    private static Events.State brew(MemorySegment e) {
        VWorld w = world(e, SoulEvents.BrewEvent.world);
        if (w == null || !Events.listens(BrewEvent.class)) {
            return null;
        }
        Block block = WorldEvents.block(w, WorldEvents.pos(e, SoulEvents.BrewEvent.pos));
        if (!(block.getState() instanceof org.bukkit.block.BrewingStand stand)) {
            return null;
        }
        List<ItemStack> results = new ArrayList<>();
        int n = WorldEvents.count(e, SoulEvents.BrewEvent.results);
        MemorySegment data = WorldEvents.items(e, SoulEvents.BrewEvent.results, 8);
        for (int i = 0; i < n; i++) {
            results.add(VItemStack.fromSnbt(Api.snbt(data.getAtIndex(JAVA_LONG, i))));
        }
        List<ItemStack> before = new ArrayList<>();
        results.forEach(r -> before.add(r.clone()));
        BrewerInventory inventory = stand.getInventory();
        BrewEvent event = new BrewEvent(block, inventory, results, stand.getFuelLevel());
        return EventStates.Fire.of(e, event, () -> {
            if (!event.getResults().equals(before)) {
                WorldEvents.setStacks(e.get(ADDRESS, SoulEvents.BrewEvent.results_out), event.getResults());
                before.clear();
                event.getResults().forEach(r -> before.add(r == null ? null : r.clone()));
            }
        });
    }

    /** The inventory at a position: a container block's, else the hopper minecart's. */
    static Inventory inventoryAt(VWorld w, MemorySegment e, long offset, Entity minecart) {
        Block b = w.getBlockAt(
                (int) Math.floor(e.get(JAVA_DOUBLE, offset + SoulCore.Vec3.x)),
                (int) Math.floor(e.get(JAVA_DOUBLE, offset + SoulCore.Vec3.y)),
                (int) Math.floor(e.get(JAVA_DOUBLE, offset + SoulCore.Vec3.z)));
        if (b.getState() instanceof Container c) {
            return c.getInventory();
        }
        return minecart instanceof InventoryHolder h ? h.getInventory() : null;
    }

    /**
     * Paper's {@code PrepareHopperTransferEvent} first (whole, before the move event, as Paper
     * asks before it picks the stack), then {@code InventoryMoveItemEvent}. The move names no
     * slot: the first source slot holding the moved stack is the one a plugin may disallow, which
     * cancels the move (Paper would try the next slot).
     */
    private static Events.State move(MemorySegment e) {
        VWorld w = world(e, SoulEvents.ItemMoveEvent.world);
        boolean prepare = Events.listens(PrepareHopperTransferEvent.class);
        if (w == null || !prepare && !Events.listens(InventoryMoveItemEvent.class)) {
            return null;
        }
        UUID cart = uuid(e, SoulEvents.ItemMoveEvent.minecart);
        Entity minecart = cart.equals(WorldEvents.NIL) ? null : WorldEvents.entity(w, cart, null);
        Inventory from = inventoryAt(w, e, SoulEvents.ItemMoveEvent.from, minecart);
        Inventory to = inventoryAt(w, e, SoulEvents.ItemMoveEvent.to, minecart);
        if (from == null || to == null) {
            return null;
        }
        // A dropper pushes its item into the container in front (no hopper transfer to prepare).
        boolean dropper = from.getType() == InventoryType.DROPPER;
        boolean sourceMoves = dropper || from.getType() == InventoryType.HOPPER && to.getType() != InventoryType.HOPPER;
        ItemStack item = WorldEvents.stack(e, SoulEvents.ItemMoveEvent.item);
        if (prepare && !dropper) {
            PrepareHopperTransferEvent pre = new PrepareHopperTransferEvent(from, to, sourceMoves);
            Layer.server.pluginManager.callEvent(pre);
            int slot = firstSlot(from, item);
            if (slot >= 0 && !pre.isSlotAllowed(slot)) {
                e.set(JAVA_INT, SoulCore.EventHeader.cancelled, 1);
                return null;
            }
        }
        if (!Events.listens(InventoryMoveItemEvent.class)) {
            return null;
        }
        NativeAccess.eventStarts();
        InventoryMoveItemEvent move = new InventoryMoveItemEvent(from, item, to, sourceMoves);
        org.bukkit.Location fromAt = from.getLocation();
        org.bukkit.Location toAt = to.getLocation();
        // No dupes: a move between containers a plugin wrote in this event, the write queued
        // after it, does not happen (the plugin's write does).
        return EventStates.Fire.of(e, move)
                .veto(() -> NativeAccess.eventWrote(fromAt) || NativeAccess.eventWrote(toAt));
    }

    /** The first slot of an inventory holding a stack like this one; -1 for none. */
    private static int firstSlot(Inventory inv, ItemStack like) {
        for (int i = 0; i < inv.getSize(); i++) {
            ItemStack s = inv.getItem(i);
            if (s != null && s.isSimilar(like)) {
                return i;
            }
        }
        return -1;
    }

    /**
     * {@code CraftItemEvent} (a plain click event when the recipe is unknown), then Paper's {@code
     * ItemCraftedEvent} when the craft was not cancelled.
     */
    private static Events.State craft(MemorySegment e) {
        VPlayer p = Layer.server.players.get(uuid(e, SoulEvents.CraftEvent.player));
        boolean crafted = Events.listens(ItemCraftedEvent.class);
        if (p == null || !crafted && !Events.listens(CraftItemEvent.class)) {
            return null;
        }
        ItemStack result = WorldEvents.stack(e, SoulEvents.CraftEvent.result);
        InventoryClickEvent event = null;
        if (Events.listens(CraftItemEvent.class)) {
            InventoryView view = p.getOpenInventory();
            NamespacedKey key = NamespacedKey.fromString(str(e, SoulEvents.CraftEvent.recipe));
            Recipe recipe = key == null ? null : Layer.server.getRecipe(key);
            int button = e.get(JAVA_INT, SoulEvents.CraftEvent.button);
            ClickType click = WorldEvents.clickType(e.get(JAVA_INT, SoulEvents.CraftEvent.click), button, 0);
            InventoryAction action = WorldEvents.action(click, result, p.getItemOnCursor(), 0);
            event = recipe != null
                    ? new CraftItemEvent(recipe, view, InventoryType.SlotType.RESULT, 0, click, action)
                    : new InventoryClickEvent(view, InventoryType.SlotType.RESULT, 0, click, action);
        }
        EventStates.Fire fire = new EventStates.Fire(e, event == null ? List.of() : List.of(event), null);
        if (crafted && !result.isEmpty()) {
            fire.then(() -> {
                if (!fire.cancelled()) {
                    Layer.server.pluginManager.callEvent(new ItemCraftedEvent(p, result.clone()));
                }
            });
        }
        return fire;
    }

    /**
     * {@code PrepareAnvilEvent}: the anvil view's cost and name are the event's while it runs;
     * the result and cost go back to the anvil.
     */
    private static final class AnvilPrepare extends Events.State {
        private final VMenuViews.Anvil view;
        private final PrepareAnvilEvent event;
        private final Runnable result;

        private AnvilPrepare(MemorySegment e, VMenuViews.Anvil view, ItemStack result) {
            super(e);
            this.view = view;
            this.event = new PrepareAnvilEvent(view, result);
            this.result = stackBack(e, SoulEvents.AnvilPrepareEvent.result, event::getResult, result);
        }

        static AnvilPrepare of(MemorySegment e) {
            VPlayer p = Layer.server.players.get(uuid(e, SoulEvents.AnvilPrepareEvent.player));
            if (p == null || !Events.listens(PrepareAnvilEvent.class)) {
                return null;
            }
            return new AnvilPrepare(
                    e, VMenuViews.anvilView(p), WorldEvents.stack(e, SoulEvents.AnvilPrepareEvent.result));
        }

        @Override
        void stage(EventPriority p) {
            boolean was = Events.inMenuEvent;
            Events.inMenuEvent = true;
            view.event = header;
            try {
                Layer.server.pluginManager.call(event, p);
            } finally {
                view.event = null;
                Events.inMenuEvent = was;
            }
            if (p != EventPriority.MONITOR) {
                result.run();
            }
        }
    }
}
