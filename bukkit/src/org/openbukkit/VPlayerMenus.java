// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

import java.lang.foreign.MemorySegment;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import org.openbukkit.abi.*;
import org.openbukkit.jvm.Native;

/** A player's menus: the open view, opening and closing menus, the cursor and the ender chest. */
public abstract class VPlayerMenus extends VPlayerProps {
    protected VPlayerMenus(VWorld world, UUID uuid) {
        super(world, uuid);
    }

    private org.bukkit.inventory.PlayerInventory inventory;

    // ----- Menus

    /** The menu the player has open (null: its own inventory), and one being opened by a plugin. */
    VInventoryView openView;

    /** Why a plugin closes the menu while the core closes it ({@code InventoryCloseEvent.getReason}). */
    org.bukkit.event.inventory.InventoryCloseEvent.Reason closeReason;

    /** The core's close event of a plugin's close came (nested) and was fired. */
    boolean closeFired;

    /** The stack in hand of the throw about to launch a projectile ({@code PlayerLaunchProjectileEvent}). */
    org.bukkit.inventory.ItemStack launchStack;
    /** True while the layer opens a plugin menu: the core's close and open events of it are the layer's. */
    boolean openingMenu;

    VInventoryView pendingView;

    /** The item in a slot of the open menu, null when no menu is open. */
    VItemStack menuSlot(int slot) {
        var s = Native.scratch();
        MemorySegment out = s.alloc(8);
        if (SoulInventories.menu_slot(Ctx.current(), s.uuid(uuid), slot, out) != SoulCore.status.OK) {
            return null;
        }
        String snbt = Api.take(out.get(JAVA_LONG, 0));
        return VItemStack.fromSnbt(snbt.isEmpty() ? "{}" : snbt);
    }

    /**
     * Puts an item into a slot of the open menu: at once, also inside the player's own click
     * event (the server lends it the menu); after the event where the server cannot.
     */
    void sendMenuSlot(int slot, VItemStack stack) {
        String snbt = stack == null || stack.isEmpty() ? "" : stack.toSnbt();
        java.util.function.IntSupplier send = () -> {
            long handle = Api.stack(snbt);
            try {
                var s = Native.scratch();
                return SoulInventories.set_menu_slot(Ctx.current(), s.uuid(uuid), slot, handle);
            } finally {
                Api.release(handle);
            }
        };
        atOnceOrAfter(send);
    }

    /**
     * Paper's {@code containerMenu.broadcastChanges()}: the changed inventory slots fire their events now. Where the
     * server cannot (inside an event, an older server) the player's next tick reports them.
     */
    void broadcastChanges() {
        try {
            SoulInventories.broadcast_changes(Ctx.current(), Native.scratch().uuid(uuid));
        } catch (UnsupportedOperationException e) {
            // an older server: the next tick reports the changes
        }
    }

    /** Runs a menu write now; inside an event where the server refuses it, after the event. */
    // ReturnValueIgnored: the write is retried for its effect; a status after the event has no caller to go to.
    @SuppressWarnings("ReturnValueIgnored")
    private void atOnceOrAfter(java.util.function.IntSupplier write) {
        int status = write.getAsInt();
        if (status == SoulCore.status.WRONG_OWNER && Events.depth > 0) {
            Layer.server.scheduler.onWorld(worldId(), write::getAsInt);
        }
    }

    /** The player's own inventory as a view. */
    VInventoryView ownView() {
        return VInventoryView.create(
                (VPlayer) this,
                VMenuInventory.create((VPlayer) this, "minecraft:inventory"),
                Component.translatable("container.crafting"));
    }

    @Override
    public org.bukkit.inventory.InventoryView getOpenInventory() {
        if (NmsMode.running()) {
            org.bukkit.inventory.InventoryView plugin = NmsMode.pluginMenuView(uuid);
            if (plugin != null) {
                return plugin;
            }
        }
        return openView != null ? openView : ownView();
    }

    @Override
    public org.bukkit.inventory.InventoryView openInventory(org.bukkit.inventory.Inventory inventory) {
        if (inventory instanceof VPlayerInventory) {
            return getOpenInventory();
        }
        if (!(inventory instanceof VCustomInventory custom)) {
            throw new UnsupportedOperationException(
                    "Open Bukkit Layer: only inventories made by Bukkit.createInventory can be opened yet");
        }
        VInventoryView view = VInventoryView.create((VPlayer) this, custom, custom.title);
        openView(view);
        return view;
    }

    @Override
    public void openInventory(org.bukkit.inventory.InventoryView view) {
        if (view == null) {
            return;
        }
        if (!equals(view.getPlayer())) {
            throw new IllegalArgumentException("InventoryView must belong to the opening player");
        }
        org.bukkit.event.inventory.InventoryType top = view.getTopInventory().getType();
        if (top == org.bukkit.event.inventory.InventoryType.CRAFTING
                || top == org.bukkit.event.inventory.InventoryType.CREATIVE) {
            // The player's own inventory: what was open closes, as when the client opens its inventory.
            closeInventory();
            return;
        }
        if (view instanceof VInventoryView v && v.top instanceof VCustomInventory) {
            openView(VInventoryView.create((VPlayer) this, v.top, v.title));
        } else if (view instanceof VInventoryView w
                && (VMenuTypes.pluginWorkstation(view) || w.top instanceof VMenuInventory m && m.merchant != null)
                && w.player == this) {
            // a workstation's menu or a plugin merchant's trades
            openView(w);
        } else if (view != null) {
            openInventory(view.getTopInventory());
        }
    }

    private void openView(VInventoryView view) {
        Runnable open = () -> {
            if (NmsMode.running()) {
                NmsMode.dropPluginMenu(uuid);
            }
            // A plugin inventory's menu, or a workstation's (its own slots).
            VCustomInventory custom = view.top instanceof VCustomInventory c ? c : null;
            // As Paper's openInventory: the open menu makes way without an InventoryCloseEvent
            // (Paper fires only InventoryOpenEvent when a plugin opens one menu over another);
            // the core's open event would re-enter this plugin call and be dropped, so the layer
            // fires it.
            VInventoryView old = openView;
            if (old != null) {
                menuClosed();
            }
            var opening = new org.bukkit.event.inventory.InventoryOpenEvent(view);
            // As on Paper, the opening player is among the inventory's viewers during the event.
            boolean viewing = custom != null && custom.viewers.contains(this);
            if (custom != null && !viewing) {
                custom.viewers.add(this);
            }
            Layer.server.pluginManager.callEvent(opening);
            if (custom != null && !viewing) {
                custom.viewers.remove(this);
            }
            if (opening.isCancelled()) {
                if (old != null) {
                    SoulInventories.close_menu(Ctx.current(), Native.scratch().uuid(uuid));
                }
                return;
            }
            // Serialising the title may use the scratch arena itself: build every text before it.
            String menuType = custom != null ? custom.menuType() : ((VMenuInventory) view.top).menuType;
            String title = Texts.json(view.title);
            long container = custom != null ? custom.container() : 0;
            if (custom != null && container == 0) {
                Native.log(SoulCore.log_level.WARN, "Could not make the menu's container for " + name);
                return;
            }
            var s = Native.scratch();
            MemorySegment spec = s.alloc(SoulInventories.MenuSpec.SIZE);
            spec.fill((byte) 0);
            spec.set(JAVA_INT, SoulInventories.MenuSpec.size, (int) SoulInventories.MenuSpec.SIZE);
            MemorySegment.copy(s.str(menuType), 0, spec, SoulInventories.MenuSpec.menu_type, SoulCore.Str.SIZE);
            MemorySegment.copy(EntityApi.json(s, title), 0, spec, SoulInventories.MenuSpec.title, SoulCore.Text.SIZE);
            MemorySegment.copy(
                    s.items(s.alloc(SoulInventories.SlotItem.SIZE), 0),
                    0,
                    spec,
                    SoulInventories.MenuSpec.items,
                    SoulCore.Items.SIZE);
            spec.set(JAVA_LONG, SoulInventories.MenuSpec.container, container);
            if (view.top instanceof VMenuInventory m) {
                if (m.bound != null) {
                    spec.set(JAVA_INT, SoulInventories.MenuSpec.bound, 1);
                    spec.set(JAVA_INT, SoulInventories.MenuSpec.block + SoulCore.BlockPos.x, m.bound.getBlockX());
                    spec.set(JAVA_INT, SoulInventories.MenuSpec.block + SoulCore.BlockPos.y, m.bound.getBlockY());
                    spec.set(JAVA_INT, SoulInventories.MenuSpec.block + SoulCore.BlockPos.z, m.bound.getBlockZ());
                }
                if (m.merchant != null) {
                    MemorySegment.copy(
                            s.str(m.merchant.offersSnbt()),
                            0,
                            spec,
                            SoulInventories.MenuSpec.offers,
                            SoulCore.Str.SIZE);
                    m.merchant.trader = (VPlayer) this;
                }
            }
            pendingView = view;
            if (custom != null) {
                custom.viewers.add(this);
            }
            MemorySegment windowId = s.alloc(4);
            int status;
            openingMenu = true;
            try {
                status = SoulInventories.open_menu(Ctx.current(), s.uuid(uuid), spec, windowId);
            } finally {
                openingMenu = false;
            }
            if (status == SoulCore.status.OK && pendingView == view) {
                view.containerId = windowId.get(JAVA_INT, 0);
                openView = view;
            } else {
                if (status != SoulCore.status.OK) {
                    Native.log(
                            SoulCore.log_level.WARN, "Could not open a menu for " + name + " (status " + status + ")");
                }
                if (custom != null) {
                    custom.viewerLeft(this);
                }
            }
            pendingView = null;
        };
        if (Events.inMenuEvent) {
            Layer.server.scheduler.onWorld(worldId(), open);
        } else {
            open.run();
        }
    }

    /** The open menu closed (its event, or the player left). */
    void menuClosed() {
        VInventoryView view = openView;
        openView = null;
        if (view != null && view.top instanceof VMenuInventory m && m.merchant != null && m.merchant.trader == this) {
            m.merchant.trader = null;
        }
        if (view != null && view.top instanceof VCustomInventory custom) {
            custom.viewerLeft(this);
        }
    }

    @Override
    public void closeInventory(org.bukkit.event.inventory.InventoryCloseEvent.Reason reason) {
        Runnable close = () -> {
            if (NmsMode.running() && NmsMode.closePluginMenu(uuid)) {
                return;
            }
            VInventoryView view = openView;
            if (view != null && view.top instanceof VMenuInventory m && m.merchant != null) {
                // The trades' uses, read while the menu is still open.
                m.merchant.refresh();
            }
            closeReason = reason;
            closeFired = false;
            try {
                SoulInventories.close_menu(Ctx.current(), Native.scratch().uuid(uuid));
            } finally {
                closeReason = null;
            }
            // Where the core's close event re-entered this plugin call it was dropped: fire it here.
            // With no menu open, Paper closes the player's own inventory view, with its event.
            if (!closeFired) {
                Layer.server.pluginManager.callEvent(new org.bukkit.event.inventory.InventoryCloseEvent(
                        view != null ? view : getOpenInventory(), reason));
            }
            if (openView == view) {
                menuClosed();
            }
        };
        if (Events.inMenuEvent) {
            Layer.server.scheduler.onWorld(worldId(), close);
        } else {
            close.run();
        }
    }

    @Override
    public void closeInventory() {
        closeInventory(org.bukkit.event.inventory.InventoryCloseEvent.Reason.PLUGIN);
    }

    /** {@code InventoryView.setTitle} of the open menu: its screen opens again with the title. */
    void sendMenuTitle(Component title) {
        String json = Texts.json(title);
        Runnable send = () -> {
            var s = Native.scratch();
            SoulInventories.set_menu_title(Ctx.current(), s.uuid(uuid), EntityApi.json(s, json));
        };
        if (Events.inMenuEvent) {
            Layer.server.scheduler.onWorld(worldId(), send);
        } else {
            send.run();
        }
    }

    @Override
    public org.bukkit.inventory.ItemStack getItemOnCursor() {
        if (NmsMode.running() && NmsMode.pluginMenuView(uuid) instanceof org.bukkit.inventory.InventoryView plugin) {
            return plugin.getCursor();
        }
        var s = Native.scratch();
        MemorySegment out = s.alloc(8);
        // Where the server cannot lend the player to an event: the event's cursor (or one set since).
        if (SoulInventories.menu_cursor(Ctx.current(), s.uuid(uuid), out) != SoulCore.status.OK) {
            return openView != null ? openView.getCursor() : VItemStack.empty();
        }
        String snbt = Api.take(out.get(JAVA_LONG, 0));
        return snbt.isEmpty() ? VItemStack.empty() : VItemStack.fromSnbt(snbt);
    }

    @Override
    public void setItemOnCursor(org.bukkit.inventory.ItemStack item) {
        if (NmsMode.running() && NmsMode.pluginMenuView(uuid) instanceof org.bukkit.inventory.InventoryView plugin) {
            plugin.setCursor(item);
            return;
        }
        if (openView != null) {
            openView.cursor(item);
        }
        String snbt = item == null || item.isEmpty() ? "" : VItemStack.of(item).toSnbt();
        atOnceOrAfter(() -> {
            long handle = Api.stack(snbt);
            try {
                return SoulInventories.set_menu_cursor(
                        Ctx.current(), Native.scratch().uuid(uuid), handle);
            } finally {
                Api.release(handle);
            }
        });
    }

    @Override
    public org.bukkit.inventory.Inventory getEnderChest() {
        if (enderChest == null) {
            enderChest = VEnderChest.create((VPlayer) this);
        }
        return enderChest;
    }

    private org.bukkit.inventory.Inventory enderChest;

    /** As CraftBukkit: the player's inventory, which is also its equipment. */
    @Override
    public org.bukkit.inventory.EntityEquipment getEquipment() {
        return (org.bukkit.inventory.EntityEquipment) getInventory();
    }

    /** The entity a spectator watches through; the server does not report it yet, so none. */
    @Override
    public org.bukkit.entity.Entity getSpectatorTarget() {
        return null;
    }

    @Override
    public org.bukkit.inventory.PlayerInventory getInventory() {
        if (inventory == null) {
            inventory = VPlayerInventory.create((VPlayer) this);
        }
        return inventory;
    }

    @Override
    public void updateCommands() {
        SoulCommands.update(Native.plugin, Native.scratch().uuid(uuid));
    }
}
