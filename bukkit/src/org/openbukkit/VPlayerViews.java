// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import io.papermc.paper.datacomponent.DataComponentTypes;
import io.papermc.paper.datacomponent.item.BlocksAttacks;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;
import org.openbukkit.abi.SoulCore;
import org.openbukkit.abi.SoulPlayers;
import org.openbukkit.jvm.Native;

/**
 * What a player sees of others: entities and players hidden from it by plugins (Paper keeps a set
 * of plugins per hidden entity; the entity is hidden while any of them hides it), players taken
 * off its player list, and the blocking state of its shield.
 */
public interface VPlayerViews extends Player {
    /** Per viewer: the entities whose visibility plugins inverted, with those plugins (a null key for none). */
    Map<UUID, Map<UUID, Set<Object>>> INVERTED = new ConcurrentHashMap<>();
    /** Per viewer: the players taken off its player list. */
    Map<UUID, Set<UUID>> UNLISTED = new ConcurrentHashMap<>();
    /** The plugin key of the deprecated methods without a plugin. */
    Object NO_PLUGIN = new Object();

    /** Forgets what a player that left saw, as Paper's player object goes with it. */
    static void forget(UUID viewer) {
        INVERTED.remove(viewer);
        UNLISTED.remove(viewer);
    }

    private Set<Object> inverters(UUID target, boolean create) {
        Map<UUID, Set<Object>> mine = create
                ? INVERTED.computeIfAbsent(getUniqueId(), k -> new ConcurrentHashMap<>())
                : INVERTED.getOrDefault(getUniqueId(), Map.of());
        return create
                ? mine.computeIfAbsent(target, k -> ConcurrentHashMap.newKeySet())
                : mine.getOrDefault(target, Set.of());
    }

    private void invert(Object plugin, Entity entity, boolean hide) {
        if (entity == null) {
            throw new IllegalArgumentException("entity cannot be null");
        }
        if (plugin instanceof Plugin p && !p.isEnabled()) {
            throw new IllegalArgumentException("Plugin (" + p.getName() + ") cannot change visibility while disabled");
        }
        if (entity.getUniqueId().equals(getUniqueId())) {
            return;
        }
        // Visible by default: plugins hide it; hidden by default: plugins show it.
        boolean add = hide == entity.isVisibleByDefault();
        Set<Object> by = inverters(entity.getUniqueId(), add);
        if (!add && by.isEmpty()) {
            return;
        }
        boolean before = by.isEmpty();
        if (add) {
            by.add(plugin);
        } else {
            by.remove(plugin);
        }
        if (before != by.isEmpty()) {
            var inverted = INVERTED.get(getUniqueId());
            if (by.isEmpty() && inverted != null) {
                inverted.remove(entity.getUniqueId());
            }
            var unlisted = UNLISTED.get(getUniqueId());
            if (hide && unlisted != null) {
                unlisted.remove(entity.getUniqueId());
            }
            boolean hidden = !canSee(entity);
            if (!hidden && entity instanceof VPlayer shown && NmsMode.running()) {
                // Skin plugins change the profile of the player's mirror, then hide and show it.
                NmsMode.syncProfile(shown);
            }
            setHidden(entity.getUniqueId(), hidden);
            ClientEvents.visibility((Player) this, entity, hidden);
        }
    }

    /** Tells the server, on the player's world (the change comes from any thread). */
    private void setHidden(UUID entity, boolean hidden) {
        UUID viewer = getUniqueId();
        Native.scratch();
        if (send(viewer, entity, hidden) == SoulCore.status.WRONG_OWNER
                || Ctx.current().address() == 0) {
            Layer.server.scheduler.onWorld(((VPlayer) this).worldId(), () -> {
                if (isOnline()) {
                    Native.scratch();
                    Ctx.check(send(viewer, entity, hidden), "Player.hideEntity");
                }
            });
        }
    }

    private static int send(UUID viewer, UUID entity, boolean hidden) {
        var s = Native.scratch();
        return SoulPlayers.set_entity_hidden(Ctx.current(), s.uuid(viewer), s.uuid(entity), hidden ? 1 : 0);
    }

    @Override
    default void hideEntity(Plugin plugin, Entity entity) {
        invert(Objects.requireNonNull(plugin, "plugin"), entity, true);
    }

    @Override
    default void showEntity(Plugin plugin, Entity entity) {
        invert(Objects.requireNonNull(plugin, "plugin"), entity, false);
    }

    @Override
    @Deprecated
    default void hidePlayer(Player player) {
        invert(NO_PLUGIN, player, true);
    }

    @Override
    @Deprecated
    default void showPlayer(Player player) {
        invert(NO_PLUGIN, player, false);
    }

    @Override
    default boolean canSee(Entity entity) {
        return entity.isVisibleByDefault()
                == inverters(entity.getUniqueId(), false).isEmpty();
    }

    @Override
    default boolean canSee(Player player) {
        return canSee((Entity) player);
    }

    // ----- The player list

    @Override
    default boolean isListed(Player other) {
        return canSee(other) && !UNLISTED.getOrDefault(getUniqueId(), Set.of()).contains(other.getUniqueId());
    }

    @Override
    default boolean unlistPlayer(Player other) {
        Objects.requireNonNull(other, "other");
        if (!isOnline()
                || !canSee(other)
                || !UNLISTED.computeIfAbsent(getUniqueId(), k -> ConcurrentHashMap.newKeySet())
                        .add(other.getUniqueId())) {
            return false;
        }
        sendListed(other.getUniqueId(), false);
        return true;
    }

    @Override
    default boolean listPlayer(Player other) {
        Objects.requireNonNull(other, "other");
        if (!canSee(other)) {
            throw new IllegalStateException("Player cannot see the player being listed");
        }
        Set<UUID> unlisted = UNLISTED.get(getUniqueId());
        if (unlisted == null || !unlisted.remove(other.getUniqueId())) {
            return false;
        }
        sendListed(other.getUniqueId(), true);
        return true;
    }

    /** {@code player_info_update} with only {@code UPDATE_LISTED} (action 3 of 8: one bit set byte). */
    private void sendListed(UUID other, boolean listed) {
        if (ClientApi.on()) {
            ClientApi.tabListed(getUniqueId(), other, listed);
            return;
        }
        ClientPackets.send(
                getUniqueId(),
                ClientPackets.of(
                        "minecraft:player_info_update",
                        new ClientPackets.Buf().u8(1 << 3).varInt(1).uuid(other).bool(listed)));
    }

    // ----- Blocking

    /** Vanilla's {@code isBlocking}: using an item that blocks attacks for at least its block delay. */
    @Override
    default boolean isBlocking() {
        if (!hasActiveItem()) {
            return false;
        }
        ItemStack item = getActiveItem();
        BlocksAttacks blocks = item.getData(DataComponentTypes.BLOCKS_ATTACKS);
        return blocks != null && getActiveItemUsedTime() >= Math.round(blocks.blockDelaySeconds() * 20.0F);
    }
}
