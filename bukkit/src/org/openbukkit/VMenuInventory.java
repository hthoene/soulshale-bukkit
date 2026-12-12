// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.util.List;
import org.bukkit.Location;
import org.bukkit.entity.HumanEntity;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.inventory.InventoryHolder;

/**
 * The container part of a menu the server opened for a player (a chest, a furnace, its own
 * crafting grid, ...): every slot is read from and written to the player's open menu.
 */
public abstract class VMenuInventory extends VInventory {
    final VPlayer player;
    final String menuType;
    /** The workstation block a plugin's menu belongs to, null for none. */
    Location bound;
    /** The plugin merchant a merchant menu trades with, null for none. */
    VMerchant merchant;
    /** The block the server opened this menu for (a chest, a furnace, a crafting table, ...), null for none. */
    Location opener;

    private final InventoryType type;
    private final int size;

    protected VMenuInventory(VPlayer player, String menuType) {
        this.player = player;
        this.menuType = menuType;
        String t = menuType.substring(menuType.indexOf(':') + 1);
        if (t.startsWith("generic_9x")) {
            type = InventoryType.CHEST;
            size = 9 * (t.charAt(t.length() - 1) - '0');
        } else {
            InventoryType it;
            int n;
            switch (t) {
                case "inventory" -> {
                    it = InventoryType.CRAFTING;
                    n = 5;
                }
                case "generic_3x3" -> {
                    it = InventoryType.DISPENSER;
                    n = 9;
                }
                case "crafter_3x3" -> {
                    it = InventoryType.CRAFTER;
                    n = 9;
                }
                case "hopper" -> {
                    it = InventoryType.HOPPER;
                    n = 5;
                }
                case "shulker_box" -> {
                    it = InventoryType.SHULKER_BOX;
                    n = 27;
                }
                case "furnace" -> {
                    it = InventoryType.FURNACE;
                    n = 3;
                }
                case "blast_furnace" -> {
                    it = InventoryType.BLAST_FURNACE;
                    n = 3;
                }
                case "smoker" -> {
                    it = InventoryType.SMOKER;
                    n = 3;
                }
                case "brewing_stand" -> {
                    it = InventoryType.BREWING;
                    n = 5;
                }
                case "anvil" -> {
                    it = InventoryType.ANVIL;
                    n = 3;
                }
                case "grindstone" -> {
                    it = InventoryType.GRINDSTONE;
                    n = 3;
                }
                case "smithing" -> {
                    it = InventoryType.SMITHING;
                    n = 4;
                }
                case "enchantment" -> {
                    it = InventoryType.ENCHANTING;
                    n = 2;
                }
                case "beacon" -> {
                    it = InventoryType.BEACON;
                    n = 1;
                }
                case "cartography_table" -> {
                    it = InventoryType.CARTOGRAPHY;
                    n = 3;
                }
                case "loom" -> {
                    it = InventoryType.LOOM;
                    n = 4;
                }
                case "stonecutter" -> {
                    it = InventoryType.STONECUTTER;
                    n = 2;
                }
                case "merchant" -> {
                    it = InventoryType.MERCHANT;
                    n = 3;
                }
                case "crafting" -> {
                    it = InventoryType.WORKBENCH;
                    n = 10;
                }
                case "lectern" -> {
                    it = InventoryType.LECTERN;
                    n = 1;
                }
                default -> {
                    it = InventoryType.CHEST;
                    n = 27;
                }
            }
            type = it;
            size = n;
        }
    }

    /** The kind's inventory interface (its named slots) of a menu type, null for a plain one. */
    private static Class<?> slots(String menuType) {
        return switch (menuType.substring(menuType.indexOf(':') + 1)) {
            case "furnace", "blast_furnace", "smoker" -> InventorySlots.Furnace.class;
            case "brewing_stand" -> InventorySlots.Brewer.class;
            case "inventory", "crafting" -> InventorySlots.Crafting.class;
            case "enchantment" -> InventorySlots.Enchanting.class;
            case "beacon" -> InventorySlots.Beacon.class;
            case "smithing" -> InventorySlots.Smithing.class;
            case "lectern" -> InventorySlots.Lectern.class;
            case "crafter_3x3" -> org.bukkit.inventory.CrafterInventory.class;
            case "anvil" -> org.bukkit.inventory.AnvilInventory.class;
            case "grindstone" -> org.bukkit.inventory.GrindstoneInventory.class;
            case "stonecutter" -> org.bukkit.inventory.StonecutterInventory.class;
            case "cartography_table" -> org.bukkit.inventory.CartographyInventory.class;
            case "loom" -> org.bukkit.inventory.LoomInventory.class;
            case "merchant" -> InventorySlots.Merchant.class;
            default -> null;
        };
    }

    static VMenuInventory create(VPlayer player, String menuType) {
        try {
            Class<?> slots = slots(menuType);
            Class<? extends VMenuInventory> c = slots == org.bukkit.inventory.AnvilInventory.class
                    ? Impl.of(VMenuViews.AnvilSlots.class)
                    : slots == null ? Impl.of(VMenuInventory.class) : Impl.of(VMenuInventory.class, slots);
            return c.getDeclaredConstructor(VPlayer.class, String.class).newInstance(player, menuType);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    @Override
    VItemStack slot(int index) {
        VItemStack v = player.menuSlot(index);
        return v == null || v.isEmpty() ? null : v.mirror(this, index);
    }

    @Override
    void put(int index, VItemStack stack) {
        player.sendMenuSlot(index, stack);
    }

    @Override
    public int getSize() {
        return size;
    }

    @Override
    public List<HumanEntity> getViewers() {
        return List.of(player);
    }

    @Override
    public InventoryType getType() {
        return type;
    }

    /**
     * As on Paper: the container block's state (a double chest's {@code DoubleChest}) for a
     * container's menu, the player for its own inventory, else none.
     */
    @Override
    public InventoryHolder getHolder() {
        if (type == InventoryType.CRAFTING) {
            return player;
        }
        return opener != null && opener.getBlock().getState() instanceof org.bukkit.block.Container c
                ? c.getInventory().getHolder()
                : null;
    }

    /** The block the menu belongs to (a double chest's middle, as its inventory's), null for none. */
    @Override
    public Location getLocation() {
        if (opener == null) {
            return super.getLocation();
        }
        return opener.getBlock().getState() instanceof org.bukkit.block.Container c
                ? c.getInventory().getLocation()
                : opener.clone();
    }
}
