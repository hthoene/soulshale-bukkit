// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.JAVA_INT;
import static org.openbukkit.Events.str;
import static org.openbukkit.Events.uuid;
import static org.openbukkit.WorldEvents.*;

import java.lang.foreign.MemorySegment;
import java.util.LinkedHashMap;
import java.util.Map;
import net.kyori.adventure.text.Component;
import org.bukkit.block.Block;
import org.bukkit.event.Event;
import org.bukkit.event.EventPriority;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.inventory.ItemStack;
import org.openbukkit.abi.*;

/** The event states of menus for {@link WorldEvents}: native open, close, click and drag events → Bukkit inventory events. */
final class MenuStates {
    private MenuStates() {}

    // ----- Menus

    /** The view of a player's menu event: the plugin's when it opened it, else the server menu's. */
    private static VInventoryView view(VPlayer player, String key, int flags, String title) {
        boolean plugin = (flags & SoulEvents.menu_flag.PLUGIN) != 0;
        if (key.equals("minecraft:inventory")) {
            return (VInventoryView) player.getOpenInventory();
        }
        if (plugin && player.pendingView != null) {
            return player.pendingView;
        }
        if (player.openView != null) {
            return player.openView;
        }
        return VInventoryView.create(player, VMenuInventory.create(player, key), Events.fromJson(title));
    }

    /**
     * For a menu event while the layer opens a plugin menu: -1 (the layer fires both events
     * itself). For a plugin menu event while the layer's own menu is open: 1 when it is about
     * that menu, -1 when about another (one the layer replaced). Else 0.
     */
    private static int layerOpened(VPlayer player, MemorySegment e) {
        if (player.openingMenu) {
            return -1;
        }
        VInventoryView open = player.openView;
        if ((e.get(JAVA_INT, SoulEvents.MenuEvent.flags) & SoulEvents.menu_flag.PLUGIN) == 0
                || open == null
                || open.containerId == 0) {
            return 0;
        }
        return e.get(JAVA_INT, SoulEvents.MenuEvent.container) == open.containerId ? 1 : -1;
    }

    /** The view of a {@code MenuEvent}. */
    private static VInventoryView menuView(VPlayer player, MemorySegment e) {
        return view(
                player,
                str(e, SoulEvents.MenuEvent.menu_type),
                e.get(JAVA_INT, SoulEvents.MenuEvent.flags),
                str(e, SoulEvents.MenuEvent.title));
    }

    /**
     * The view the open and close events of a block's plain container menu (a chest, a barrel, a
     * hopper, ...) show: as on Paper, its top is the block's inventory, read from the block (the
     * menu is not open yet, or no longer). Else the view itself.
     */
    private static VInventoryView blockView(VPlayer player, MemorySegment e, VInventoryView view) {
        return blockView(player, e, view, false);
    }

    /**
     * {@code closing}: also the player's open view, whose menu copy the core empties as it closes (Paper's
     * close event still shows the block's contents).
     */
    private static VInventoryView blockView(VPlayer player, MemorySegment e, VInventoryView view, boolean closing) {
        if (!closing && view == player.openView
                || view == player.pendingView
                || !(view.top instanceof VMenuInventory m)
                || m.bound != null
                || VMenuViews.viewClass(m.menuType) != null
                || e.get(java.lang.foreign.ValueLayout.JAVA_BYTE, SoulEvents.MenuEvent.has_pos) == 0) {
            return view;
        }
        Block block = block((VWorld) player.getWorld(), pos(e, SoulEvents.MenuEvent.pos));
        if (block.getState(false) instanceof VContainerState c
                && c.getInventory() instanceof VInventory inv
                && inv.getType() == m.getType()
                && inv.getSize() == m.getSize()) {
            return VInventoryView.create(player, inv, view.title);
        }
        return view;
    }

    /**
     * Whether a plugin wrote the container the clicked menu shows while the write could only be
     * queued after the event: the click would then move the stacks as they were before the
     * write, and the write would undo or double them.
     */
    private static boolean wroteShownContainer(org.bukkit.inventory.InventoryView view) {
        return view.getTopInventory() instanceof VMenuInventory m && NativeAccess.eventWrote(m.opener);
    }

    private abstract static class Menu extends Events.State {
        final Event event;

        Menu(MemorySegment header, Event event) {
            super(header);
            this.event = event;
            NativeAccess.eventStarts();
            if (event instanceof org.bukkit.event.Cancellable c) {
                c.setCancelled(cancelled());
            }
        }

        @Override
        void stage(EventPriority p) {
            boolean was = Events.inMenuEvent;
            Events.inMenuEvent = true;
            try {
                Layer.server.pluginManager.call(event, p);
            } finally {
                Events.inMenuEvent = was;
            }
            // No dupes: a click or drag over a container a plugin wrote in this event, the write
            // queued after it, does not happen (the plugin's write does).
            if (p != EventPriority.MONITOR
                    && event instanceof org.bukkit.event.inventory.InventoryInteractEvent ie
                    && wroteShownContainer(ie.getView())) {
                ie.setCancelled(true);
            }
            if (p != EventPriority.MONITOR && event instanceof org.bukkit.event.Cancellable c) {
                cancel(c.isCancelled());
            }
        }
    }

    static final class MenuOpen extends Menu {
        private final VPlayer player;
        private final VInventoryView view;
        /** The block that opened the menu, null for none. */
        private final org.bukkit.Location opener;

        MenuOpen(MemorySegment e, VPlayer player, VInventoryView view) {
            super(e, new InventoryOpenEvent(blockView(player, e, view)));
            this.player = player;
            this.view = view;
            this.opener = e.get(java.lang.foreign.ValueLayout.JAVA_BYTE, SoulEvents.MenuEvent.has_pos) == 0
                    ? null
                    : block((VWorld) player.getWorld(), pos(e, SoulEvents.MenuEvent.pos))
                            .getLocation();
        }

        @Override
        void stage(EventPriority p) {
            VPlayer before = VBlockInventory.OPENING.get();
            VBlockInventory.OPENING.set(player);
            try {
                super.stage(p);
            } finally {
                VBlockInventory.OPENING.set(before);
            }
        }

        static MenuOpen of(MemorySegment e) {
            VPlayer player = Layer.server.players.get(uuid(e, SoulEvents.MenuEvent.player));
            if (player == null) {
                return null;
            }
            if (player.openingMenu || layerOpened(player, e) == 1) {
                // The core's own event of a menu the layer opened and announced already.
                return null;
            }
            if (!lockCheck(player, e)) {
                e.set(JAVA_INT, SoulCore.EventHeader.cancelled, 1);
                return null;
            }
            return new MenuOpen(e, player, menuView(player, e));
        }

        /** A lockable block entity's default name ({@code getDefaultName}): its container's, not the block's. */
        private static Component containerName(org.bukkit.Material type) {
            String key = switch (type) {
                case CHEST, TRAPPED_CHEST -> "container.chest";
                case BARREL -> "container.barrel";
                case FURNACE -> "container.furnace";
                case BLAST_FURNACE -> "container.blast_furnace";
                case SMOKER -> "container.smoker";
                case HOPPER -> "container.hopper";
                case DISPENSER -> "container.dispenser";
                case DROPPER -> "container.dropper";
                case BREWING_STAND -> "container.brewing";
                case BEACON -> "container.beacon";
                case CRAFTER -> "container.crafter";
                default -> type.name().endsWith("SHULKER_BOX") ? "container.shulkerBox" : type.translationKey();
            };
            return Component.translatable(key);
        }

        /**
         * Paper's {@code BlockLockCheckEvent} before a lockable block's menu opens: denied, the menu stays shut
         * and the player gets the locked message and sound. Only menus the server's own lock check let through
         * reach the layer, so an allowed result changes nothing.
         */
        private static boolean lockCheck(VPlayer player, MemorySegment e) {
            if (e.get(java.lang.foreign.ValueLayout.JAVA_BYTE, SoulEvents.MenuEvent.has_pos) == 0
                    || io.papermc.paper.event.block.BlockLockCheckEvent.getHandlerList()
                                    .getRegisteredListeners()
                                    .length
                            == 0) {
                return true;
            }
            Block block = block((VWorld) player.getWorld(), pos(e, SoulEvents.MenuEvent.pos));
            if (!(block.getState(false) instanceof io.papermc.paper.block.LockableTileState state)) {
                return true;
            }
            Component name = state.customName() != null ? state.customName() : containerName(block.getType());
            var event = new io.papermc.paper.event.block.BlockLockCheckEvent(
                    block,
                    player,
                    Component.translatable("container.isLocked", name),
                    net.kyori.adventure.sound.Sound.sound(
                            net.kyori.adventure.key.Key.key("block.chest.locked"),
                            net.kyori.adventure.sound.Sound.Source.BLOCK,
                            1,
                            1));
            Layer.server.pluginManager.callEvent(event);
            if (event.getResult() != Event.Result.DENY) {
                return true;
            }
            if (event.getLockedMessage() != null) {
                player.sendActionBar(event.getLockedMessage());
            }
            if (event.getLockedSound() != null) {
                player.playSound(event.getLockedSound(), block.getX() + 0.5, block.getY() + 0.5, block.getZ() + 0.5);
            }
            return false;
        }

        @Override
        void done() {
            if (cancelled()) {
                return;
            }
            if (view.top instanceof VCustomInventory c && player.pendingView == view) {
                return;
            }
            if (view.top instanceof VMenuInventory m && m.bound == null && opener != null) {
                m.opener = opener;
            }
            player.openView = view;
        }
    }

    static final class MenuClose extends Menu {
        private final VPlayer player;
        private final VInventoryView view;

        MenuClose(MemorySegment e, VPlayer player, VInventoryView view, InventoryCloseEvent.Reason reason) {
            super(e, new InventoryCloseEvent(blockView(player, e, view, true), reason));
            this.player = player;
            this.view = view;
        }

        @Override
        void stage(EventPriority p) {
            // the closing player still views the block's inventory, as on Paper
            VPlayer before = VBlockInventory.OPENING.get();
            VBlockInventory.OPENING.set(player);
            try {
                super.stage(p);
            } finally {
                VBlockInventory.OPENING.set(before);
            }
        }

        static MenuClose of(MemorySegment e) {
            VPlayer player = Layer.server.players.get(uuid(e, SoulEvents.MenuEvent.player));
            if (player == null) {
                return null;
            }
            boolean client = (e.get(JAVA_INT, SoulEvents.MenuEvent.flags) & PaperEvents.MENU_CLIENT) != 0;
            InventoryCloseEvent.Reason reason = player.closeReason != null
                    ? player.closeReason
                    : client ? InventoryCloseEvent.Reason.PLAYER : InventoryCloseEvent.Reason.UNKNOWN;
            if (e.get(JAVA_INT, SoulEvents.MenuEvent.container) == 0) {
                // The player closed its own inventory (events 1.11).
                return player.openView != null || !(player.getOpenInventory() instanceof VInventoryView own)
                        ? null
                        : new MenuClose(e, player, own, reason);
            }
            if (layerOpened(player, e) == -1) {
                // The core closing the menu the layer replaced: the layer fired its close already.
                return null;
            }
            player.closeFired = player.closeReason != null;
            return new MenuClose(e, player, menuView(player, e), reason);
        }

        @Override
        void done() {
            if (player.openView == view) {
                player.menuClosed();
            }
        }
    }

    static final class Click extends Menu {
        private final VPlayer player;
        private final VInventoryView view;

        Click(MemorySegment e, VPlayer player, VInventoryView view, InventoryClickEvent event) {
            super(e, event);
            this.player = player;
            this.view = view;
        }

        static Click of(MemorySegment e) {
            VPlayer player = Layer.server.players.get(uuid(e, SoulEvents.ClickEvent.player));
            if (player == null) {
                return null;
            }
            VInventoryView view = view(
                    player, str(e, SoulEvents.ClickEvent.menu_type), e.get(JAVA_INT, SoulEvents.ClickEvent.flags), "");
            int slot = e.get(JAVA_INT, SoulEvents.ClickEvent.slot);
            int button = e.get(JAVA_INT, SoulEvents.ClickEvent.button);
            ClickType type = clickType(e.get(JAVA_INT, SoulEvents.ClickEvent.click), button, slot);
            ItemStack cursor = stack(e, SoulEvents.ClickEvent.cursor);
            view.cursor(cursor);
            ItemStack current = slot < 0 ? null : stack(e, SoulEvents.ClickEvent.item);
            InventoryType.SlotType slotType = view.getSlotType(slot);
            InventoryAction action = action(type, current, cursor, slot);
            // The result slot of a smithing or cartography table: Paper's special click events.
            InventoryClickEvent event = MenuEvents.click(view, slotType, slot, type, action, button, current);
            if (event == null) {
                return null;
            }
            if (slot < 0) {
                event.setCurrentItem(current);
            } else if (!(view.top instanceof VCustomInventory)) {
                view.eventItem(slot, current);
            } else if (slot >= view.top.getSize()) {
                // a plugin inventory's view hands out null for an empty slot
                view.eventItem(slot, current == null || current.isEmpty() ? null : current);
            }
            return new Click(e, player, view, event);
        }
    }

    static final class Drag extends Menu {
        Drag(MemorySegment e, InventoryDragEvent event) {
            super(e, event);
        }

        static Drag of(MemorySegment e) {
            VPlayer player = Layer.server.players.get(uuid(e, SoulEvents.DragEvent.player));
            if (player == null || !Events.listens(InventoryDragEvent.class)) {
                return null;
            }
            VInventoryView view = view(
                    player, str(e, SoulEvents.DragEvent.menu_type), e.get(JAVA_INT, SoulEvents.DragEvent.flags), "");
            ItemStack cursor = stack(e, SoulEvents.DragEvent.cursor);
            Map<Integer, ItemStack> slots = new LinkedHashMap<>();
            int n = count(e, SoulEvents.DragEvent.slots);
            MemorySegment list = items(e, SoulEvents.DragEvent.slots, JAVA_INT.byteSize());
            int type = e.get(JAVA_INT, SoulEvents.DragEvent.drag);
            int each = n == 0
                    ? 0
                    : type == SoulEvents.drag_type.ONE_EACH
                            ? 1
                            : type == SoulEvents.drag_type.CLONE
                                    ? cursor.getMaxStackSize()
                                    : Math.max(1, cursor.getAmount() / n);
            for (int i = 0; i < n; i++) {
                ItemStack s = cursor.clone();
                s.setAmount(each);
                slots.put(list.getAtIndex(JAVA_INT, i), s);
            }
            ItemStack left = cursor.clone();
            left.setAmount(
                    Math.max(0, cursor.getAmount() - (type == SoulEvents.drag_type.CLONE ? 0 : each * slots.size())));
            return new Drag(
                    e,
                    new InventoryDragEvent(
                            view, left.isEmpty() ? null : left, cursor, type == SoulEvents.drag_type.ONE_EACH, slots));
        }
    }
}
