// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.kyori.adventure.text.Component;
import org.bukkit.NamespacedKey;
import org.bukkit.block.TileState;

/**
 * The state of a block with a block entity, as Bukkit's {@link TileState}: a snapshot of the
 * block entity's data (read on first use), which the kinds of block state read and change;
 * like Paper's snapshot, the changed keys and the persistent data ({@code PublicBukkitValues})
 * are written back on {@link #update}.
 */
public abstract class VTileState extends VBlockState implements TileState {
    static final String KEY = "PublicBukkitValues";

    private Map<String, Object> nbt;
    private final Set<String> dirty = new LinkedHashSet<>();
    private VPersistentData data;
    /** Values under keys that are no namespaced key (other tools write them); written back as they were. */
    private Map<String, Object> foreign = Map.of();

    protected VTileState(VWorld world, int x, int y, int z, int state) {
        super(world, x, y, z, state);
    }

    /** The snapshot of the block entity's data (empty when the block has none). */
    final Map<String, Object> nbt() {
        if (nbt == null) {
            nbt = NativeAccess.blockEntityData(world, x, y, z);
        }
        return nbt;
    }

    /** Takes a block entity's data read already as the snapshot. */
    final void snapshot(Map<String, Object> read) {
        nbt = read;
    }

    /** A value of the snapshot. */
    final Object get(String key) {
        return nbt().get(key);
    }

    /** An integer value of the snapshot, {@code fallback} without one. */
    final int getInt(String key, int fallback) {
        return get(key) instanceof Number n ? n.intValue() : fallback;
    }

    /** A boolean value of the snapshot (a byte), false without one. */
    final boolean getBool(String key) {
        Object v = get(key);
        return v instanceof Boolean b ? b : v instanceof Number n && n.intValue() != 0;
    }

    /** Changes a value of the snapshot; {@link #update} writes it. */
    final void put(String key, Object value) {
        nbt().put(key, value);
        dirty.add(key);
    }

    /** A text value of the snapshot (Vanilla's text in NBT), null without one. */
    final Component text(String key) {
        return textOf(get(key));
    }

    static Component textOf(Object v) {
        return v == null ? null : VItemMeta.text(v);
    }

    /** A text as the NBT value Vanilla stores. */
    static Object textNbt(Component c) {
        return VItemMeta.snbtText(c == null ? Component.empty() : c);
    }

    /** A stack of the snapshot (an item compound), null for none or an empty one. */
    final VItemStack item(String key) {
        Object v = get(key);
        if (!(v instanceof Map<?, ?> m) || m.isEmpty()) {
            return null;
        }
        VItemStack s = VItemStack.fromSnbt(Snbt.write(m));
        return s.isEmpty() ? null : s;
    }

    /** Changes a stack of the snapshot (null or empty: none). */
    final void putItem(String key, org.bukkit.inventory.ItemStack item) {
        put(key, itemNbt(item));
    }

    /** An item stack as its compound, an empty compound for none. */
    static Map<String, Object> itemNbt(org.bukkit.inventory.ItemStack item) {
        return item == null || item.isEmpty() ? new LinkedHashMap<>() : Snbt.compound(VItemStack.snbt(item));
    }

    @Override
    @SuppressWarnings("unchecked")
    public org.bukkit.craftbukkit.persistence.CraftPersistentDataContainer getPersistentDataContainer() {
        if (data == null) {
            Map<String, Object> stored = nbt().get(KEY) instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of();
            data = VPersistentData.fromNbt(stored);
            Map<String, Object> other = new LinkedHashMap<>();
            stored.forEach((k, v) -> {
                if (NamespacedKey.fromString(k) == null) {
                    other.put(k, v);
                }
            });
            foreign = other;
        }
        return data;
    }

    /** Whether a plugin read the persistent data (and may have changed it). */
    final boolean persistentDataChanged() {
        return data != null;
    }

    /** The persistent data as written to {@code PublicBukkitValues}. */
    final Map<String, Object> persistentData() {
        Map<String, Object> values = new LinkedHashMap<>(foreign);
        values.putAll(data.toNbt());
        return values;
    }

    @Override
    public boolean isSnapshot() {
        return true;
    }

    @Override
    public boolean update(boolean force, boolean applyPhysics) {
        if (!super.update(force, applyPhysics)) {
            return false;
        }
        Map<String, Object> merge = new LinkedHashMap<>();
        for (String k : dirty) {
            merge.put(k, nbt.get(k));
        }
        if (data != null) {
            merge.put(KEY, persistentData());
        }
        if (!merge.isEmpty()) {
            NativeAccess.mergeBlockEntityData(world, x, y, z, merge);
        }
        return true;
    }

    // ----- Nameable and Lockable (the kinds that are take these)

    public Component customName() {
        return text("CustomName");
    }

    public void customName(Component name) {
        if (name == null) {
            if (get("CustomName") != null) {
                // A merge into the block entity only adds and replaces keys.
                throw new UnsupportedOperationException(
                        "Open Bukkit Layer: removing a block's custom name is not implemented yet");
            }
            return;
        }
        put("CustomName", textNbt(name));
    }

    public String getCustomName() {
        Component c = customName();
        return c == null
                ? null
                : net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer.legacySection()
                        .serialize(c);
    }

    public void setCustomName(String name) {
        customName(name == null ? null : Texts.legacy(name));
    }

    /** The lock: Vanilla's item predicate a key must match; an empty one is no lock. */
    private Map<?, ?> lock() {
        return get("lock") instanceof Map<?, ?> m ? m : Map.of();
    }

    public boolean isLocked() {
        return !lock().isEmpty();
    }

    /** The name a key needs (Bukkit's lock string): the custom name the lock asks for, else empty. */
    public String getLock() {
        if (lock().get("components") instanceof Map<?, ?> c && c.get("minecraft:custom_name") != null) {
            return net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText()
                    .serialize(VItemMeta.text(c.get("minecraft:custom_name")));
        }
        return "";
    }

    public void setLock(String key) {
        if (key == null || key.isEmpty()) {
            put("lock", new LinkedHashMap<>());
        } else {
            Map<String, Object> lock = new LinkedHashMap<>();
            lock.put("components", new LinkedHashMap<>(Map.of("minecraft:custom_name", textNbt(Component.text(key)))));
            put("lock", lock);
        }
    }

    /** Locks with an item: a key must be of its type and have all of its components. */
    public void setLockItem(org.bukkit.inventory.ItemStack key) {
        if (key == null || key.isEmpty()) {
            put("lock", new LinkedHashMap<>());
            return;
        }
        Map<String, Object> item = itemNbt(key);
        Map<String, Object> lock = new LinkedHashMap<>();
        lock.put("items", item.get("id"));
        if (item.get("components") instanceof Map<?, ?> c && !c.isEmpty()) {
            lock.put("components", c);
        }
        put("lock", lock);
    }

    /** The values of an NBT list, empty when there is none. */
    static List<?> list(Object v) {
        return v instanceof List<?> l ? l : List.of();
    }
}
