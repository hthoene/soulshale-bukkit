// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.bukkit.entity.HumanEntity;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;

/**
 * The inventory of a container block (a chest, a furnace, a jukebox, ...): its items are the
 * block entity's {@code Items} list (or its one item, e.g. a jukebox's record). The live
 * inventory ({@code Container.getInventory}) reads and writes the block entity at once; the
 * snapshot's ({@code getSnapshotInventory}) reads and changes its block state, which writes it on
 * {@code update()}.
 */
public abstract class VBlockInventory extends VInventory {
    final VWorld world;
    final int x;
    final int y;
    final int z;
    final InventoryType type;
    private final int size;
    /** The key of the one item of a single-item container, null for an {@code Items} list. */
    private final String single;
    /** The block state whose snapshot holds the items; null for the live inventory. */
    private final VTileState snapshot;

    protected VBlockInventory(
            VWorld world, int x, int y, int z, InventoryType type, int size, String single, VTileState snapshot) {
        this.world = world;
        this.x = x;
        this.y = y;
        this.z = z;
        this.type = type;
        this.size = size;
        this.single = single;
        this.snapshot = snapshot;
    }

    /** The inventory of a block entity kind (its id, e.g. {@code minecraft:furnace}); null for a kind without one. */
    static VBlockInventory create(VTileState state, String kind, boolean live) {
        Layout l = layout(kind);
        if (l == null) {
            return null;
        }
        try {
            Class<? extends VBlockInventory> c =
                    l.slots == null ? Impl.of(VBlockInventory.class) : Impl.of(VBlockInventory.class, l.slots);
            return c.getDeclaredConstructor(
                            VWorld.class,
                            int.class,
                            int.class,
                            int.class,
                            InventoryType.class,
                            int.class,
                            String.class,
                            VTileState.class)
                    .newInstance(state.world, state.x, state.y, state.z, l.type, l.size, l.single, live ? null : state);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    /** The shape of a kind of container. */
    private record Layout(InventoryType type, int size, String single, Class<?> slots) {}

    private static Layout layout(String kind) {
        return switch (kind) {
            case "minecraft:chest", "minecraft:trapped_chest" -> new Layout(InventoryType.CHEST, 27, null, null);
            case "minecraft:barrel" -> new Layout(InventoryType.BARREL, 27, null, null);
            case "minecraft:shulker_box" -> new Layout(InventoryType.SHULKER_BOX, 27, null, null);
            case "minecraft:dispenser" -> new Layout(InventoryType.DISPENSER, 9, null, null);
            case "minecraft:dropper" -> new Layout(InventoryType.DROPPER, 9, null, null);
            case "minecraft:hopper" -> new Layout(InventoryType.HOPPER, 5, null, null);
            case "minecraft:crafter" ->
                new Layout(InventoryType.CRAFTER, 9, null, org.bukkit.inventory.CrafterInventory.class);
            case "minecraft:furnace" -> new Layout(InventoryType.FURNACE, 3, null, InventorySlots.Furnace.class);
            case "minecraft:blast_furnace" ->
                new Layout(InventoryType.BLAST_FURNACE, 3, null, InventorySlots.Furnace.class);
            case "minecraft:smoker" -> new Layout(InventoryType.SMOKER, 3, null, InventorySlots.Furnace.class);
            case "minecraft:brewing_stand" -> new Layout(InventoryType.BREWING, 5, null, InventorySlots.Brewer.class);
            case "minecraft:shelf" -> new Layout(InventoryType.SHELF, 3, null, InventorySlots.Shelf.class);
            case "minecraft:chiseled_bookshelf" ->
                new Layout(InventoryType.CHISELED_BOOKSHELF, 6, null, InventorySlots.Bookshelf.class);
            case "minecraft:jukebox" ->
                new Layout(InventoryType.JUKEBOX, 1, "RecordItem", InventorySlots.Jukebox.class);
            case "minecraft:lectern" -> new Layout(InventoryType.LECTERN, 1, "Book", InventorySlots.Lectern.class);
            case "minecraft:decorated_pot" ->
                new Layout(InventoryType.DECORATED_POT, 1, "item", InventorySlots.DecoratedPot.class);
            default -> null;
        };
    }

    /** Whether a block entity kind has an inventory. */
    static boolean has(String kind) {
        return layout(kind) != null;
    }

    private Map<String, Object> data() {
        return snapshot != null ? snapshot.nbt() : NativeAccess.blockEntityData(world, x, y, z);
    }

    private void write(String key, Object value) {
        if (snapshot != null) {
            snapshot.put(key, value);
        } else {
            NativeAccess.mergeBlockEntityData(world, x, y, z, Map.of(key, value));
        }
    }

    /**
     * The live slots as the server holds them (a lectern's book has no slot there), null for the
     * snapshot's inventory.
     */
    private NativeBatch.Holder holder() {
        return snapshot == null && !"Book".equals(single) ? NativeBatch.Holder.blockEntity(world, x, y, z) : null;
    }

    /**
     * Writes live slots through the server's container path, as a hopper does (comparators see
     * the change); false when the server has no such call, so that the block entity's data is
     * merged instead.
     */
    private boolean setSlots(int first, ItemStack[] stacks) {
        NativeBatch.Holder h = holder();
        if (h == null) {
            return false;
        }
        int status = NativeBatch.setSlots(h, first, stacks);
        if (status == org.openbukkit.abi.SoulCore.status.WRONG_OWNER) {
            ItemStack[] copy = new ItemStack[stacks.length];
            for (int i = 0; i < stacks.length; i++) {
                copy[i] = stacks[i] == null ? null : stacks[i].clone();
            }
            return NativeAccess.deferBlock(world, x, y, z, status, () -> NativeBatch.setSlots(h, first, copy));
        }
        return status == org.openbukkit.abi.SoulCore.status.OK;
    }

    /** All slots at once (one read of the block entity). */
    private VItemStack[] all() {
        VItemStack[] out = new VItemStack[size];
        NativeBatch.Holder h = holder();
        String[] slots = h == null ? null : NativeBatch.slots(h, size);
        if (slots != null) {
            for (int i = 0; i < size; i++) {
                out[i] = slots[i].isEmpty() ? null : VItemStack.fromSnbt(slots[i]);
            }
            return out;
        }
        Map<String, Object> d = data();
        if (single != null) {
            if (d.get(single) instanceof Map<?, ?> m && !m.isEmpty()) {
                out[0] = VItemStack.fromSnbt(Snbt.write(m));
            }
            return out;
        }
        for (Object o : VTileState.list(d.get("Items"))) {
            if (o instanceof Map<?, ?> m
                    && m.get("Slot") instanceof Number n
                    && n.intValue() >= 0
                    && n.intValue() < size) {
                Map<Object, Object> item = new LinkedHashMap<>(m);
                item.remove("Slot");
                out[n.intValue()] = VItemStack.fromSnbt(Snbt.write(item));
            }
        }
        return out;
    }

    private void writeAll(VItemStack[] items) {
        if (setSlots(0, items)) {
            return;
        }
        if (single != null) {
            write(single, VTileState.itemNbt(items[0]));
            return;
        }
        List<Object> list = new ArrayList<>();
        for (int i = 0; i < items.length; i++) {
            if (items[i] != null && !items[i].isEmpty()) {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("Slot", (byte) i);
                item.putAll(VTileState.itemNbt(items[i]));
                list.add(item);
            }
        }
        write("Items", list);
    }

    @Override
    VItemStack slot(int index) {
        if (index < 0 || index >= size) {
            throw new ArrayIndexOutOfBoundsException(index);
        }
        VItemStack v = all()[index];
        return v == null || v.isEmpty() ? null : v.mirror(this, index);
    }

    @Override
    void put(int index, VItemStack stack) {
        if (index < 0 || index >= size) {
            throw new ArrayIndexOutOfBoundsException(index);
        }
        if (setSlots(index, new ItemStack[] {stack})) {
            return;
        }
        if (single != null) {
            write(single, VTileState.itemNbt(stack));
            return;
        }
        // The other slots stay as the block entity holds them: only the changed one is encoded.
        List<Object> list = new ArrayList<>();
        Map<String, Object> item = null;
        if (stack != null && !stack.isEmpty()) {
            item = new LinkedHashMap<>();
            item.put("Slot", (byte) index);
            item.putAll(VTileState.itemNbt(stack));
        }
        for (Object o : VTileState.list(data().get("Items"))) {
            int slot = o instanceof Map<?, ?> m && m.get("Slot") instanceof Number n ? n.intValue() : -1;
            if (slot == index) {
                continue;
            }
            if (item != null && slot > index) {
                list.add(item);
                item = null;
            }
            list.add(o);
        }
        if (item != null) {
            list.add(item);
        }
        write("Items", list);
    }

    @Override
    public ItemStack[] getContents() {
        VItemStack[] items = all();
        ItemStack[] out = new ItemStack[size];
        for (int i = 0; i < size; i++) {
            out[i] = items[i] == null || items[i].isEmpty() ? null : items[i].mirror(this, i);
        }
        return out;
    }

    @Override
    public void setContents(ItemStack[] items) {
        if (items.length > size) {
            throw new IllegalArgumentException(
                    "Invalid inventory size (" + items.length + "); expected " + size + " or less");
        }
        VItemStack[] out = new VItemStack[size];
        for (int i = 0; i < items.length; i++) {
            out[i] = items[i] == null || items[i].isEmpty()
                    ? null
                    : VItemStack.of(items[i]).clone();
        }
        writeAll(out);
    }

    @Override
    public int getSize() {
        return size;
    }

    /** The player whose {@code InventoryOpenEvent} of a block's menu runs: Paper counts it as a viewer already. */
    static final ThreadLocal<VPlayer> OPENING = new ThreadLocal<>();

    @Override
    public List<HumanEntity> getViewers() {
        if (snapshot != null || world == null) {
            return List.of();
        }
        List<HumanEntity> out = new java.util.ArrayList<>();
        for (VPlayer p : Layer.server.players.values()) {
            if (p == OPENING.get()
                    || p.openView != null && at(p.openView.getTopInventory().getLocation())) {
                out.add(p);
            }
        }
        return out;
    }

    /** Whether a menu's location is this block's. */
    private boolean at(org.bukkit.Location l) {
        return l != null && l.getWorld() == world && l.getBlockX() == x && l.getBlockY() == y && l.getBlockZ() == z;
    }

    @Override
    public InventoryType getType() {
        return type;
    }

    @Override
    public InventoryHolder getHolder() {
        if (snapshot != null) {
            return (InventoryHolder) snapshot;
        }
        return world.getBlockAt(x, y, z).getState() instanceof InventoryHolder h ? h : null;
    }

    @Override
    public org.bukkit.Location getLocation() {
        return world == null ? null : new org.bukkit.Location(world, x, y, z);
    }
}
