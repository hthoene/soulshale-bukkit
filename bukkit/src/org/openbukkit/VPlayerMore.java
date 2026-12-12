// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.JAVA_FLOAT;
import static java.lang.foreign.ValueLayout.JAVA_INT;

import java.lang.foreign.MemorySegment;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import net.kyori.adventure.text.Component;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.openbukkit.abi.*;
import org.openbukkit.jvm.Native;

/**
 * What a player answers besides {@link VPlayer}'s members (#529): the attack cooldown and input
 * from the server's player state, what Vanilla saves of a player (last death, respawn point,
 * sleep, recipes, warden warnings, ...), bans and the whitelist, drops, resource packs and
 * cookies. VPlayer's own members win over these.
 */
public interface VPlayerMore extends Player, VEntityLiving, VPlayerStations, VEntityBody.KPlayer, VPlayerPaper {
    // ----- The server's player state (attack strength, input)

    /** The player's state record; null when the player is not on the calling thread's world or gone. */
    private MemorySegment state() {
        var s = Native.scratch();
        MemorySegment out = s.alloc(SoulPlayers.PlayerState.SIZE);
        out.set(JAVA_INT, SoulPlayers.PlayerState.size, (int) SoulPlayers.PlayerState.SIZE);
        return SoulPlayers.state(Ctx.current(), s.uuid(getUniqueId()), out) == SoulCore.status.OK ? out : null;
    }

    /** Vanilla's {@code getAttackStrengthScale(0.5)}: 1 once the weapon is charged. */
    @Override
    default float getAttackCooldown() {
        MemorySegment st = state();
        return st == null ? 1 : st.get(JAVA_FLOAT, SoulPlayers.PlayerState.attack_strength);
    }

    /** Vanilla's {@code getCurrentItemAttackStrengthDelay}: the ticks to charge an attack. */
    @Override
    default float getCooldownPeriod() {
        var speed = VEntity.attributeQuiet(this, org.bukkit.attribute.Attribute.ATTACK_SPEED);
        return (float) (1 / (speed == null ? 4 : speed.getValue()) * 20);
    }

    /** The attack strength {@code adjustTicks} after now (the server reports it half a tick ahead). */
    @Override
    default float getCooledAttackStrength(float adjustTicks) {
        float period = getCooldownPeriod();
        float scale = getAttackCooldown();
        if (scale >= 1) {
            return adjustTicks >= 0.5f ? 1 : Math.clamp((period - 0.5f + adjustTicks) / period, 0, 1);
        }
        float ticker = scale * period - 0.5f;
        return Math.clamp((ticker + adjustTicks) / period, 0, 1);
    }

    /** The movement keys the client last sent. */
    @Override
    default org.bukkit.Input getCurrentInput() {
        MemorySegment st = state();
        return new Input(st == null ? 0 : st.get(JAVA_INT, SoulPlayers.PlayerState.input));
    }

    /** The keys of a player's input packet ({@link SoulPlayers.input_key} bits). */
    record Input(int keys) implements org.bukkit.Input {
        @Override
        public boolean isForward() {
            return (keys & SoulPlayers.input_key.FORWARD) != 0;
        }

        @Override
        public boolean isBackward() {
            return (keys & SoulPlayers.input_key.BACKWARD) != 0;
        }

        @Override
        public boolean isLeft() {
            return (keys & SoulPlayers.input_key.LEFT) != 0;
        }

        @Override
        public boolean isRight() {
            return (keys & SoulPlayers.input_key.RIGHT) != 0;
        }

        @Override
        public boolean isJump() {
            return (keys & SoulPlayers.input_key.JUMP) != 0;
        }

        @Override
        public boolean isSneak() {
            return (keys & SoulPlayers.input_key.SHIFT) != 0;
        }

        @Override
        public boolean isSprint() {
            return (keys & SoulPlayers.input_key.SPRINT) != 0;
        }
    }

    /**
     * Vanilla's {@code canCriticalAttack}: falling, not on the ground, a ladder or in water,
     * not blind, not riding, not sprinting, and the target is alive.
     */
    @Override
    default boolean canCriticalAttack(Entity target) {
        if (target == null) {
            throw new IllegalArgumentException("target cannot be null");
        }
        return getFallDistance() > 0
                && !isOnGround()
                && !isClimbing()
                && !isInWater()
                && !hasPotionEffect(org.bukkit.potion.PotionEffectType.BLINDNESS)
                && !isInsideVehicle()
                && target instanceof org.bukkit.entity.LivingEntity
                && !isSprinting();
    }

    // ----- What Vanilla saves of a player

    private Map<String, Object> saved() {
        return VEntityKinds.nbt(this);
    }

    @Override
    default int getSleepTicks() {
        return VEntityKinds.integer(this, "SleepTimer", 0);
    }

    @Override
    default boolean isDeeplySleeping() {
        return isSleeping() && getSleepTicks() >= 100;
    }

    /** {@code startSleepInBed(pos, force)} with the bed event; {@code force} ignores the time of day and monsters nearby. */
    @Override
    default boolean sleep(Location location, boolean force) {
        VEntityKinds.notNull(location, "Location");
        if (location.getWorld() == null) {
            throw new IllegalArgumentException("Location needs to be in a world");
        }
        if (!location.getWorld().equals(getWorld())) {
            throw new IllegalArgumentException("Cannot sleep across worlds");
        }
        return VEntityActions.flag(
                this, SoulEntities.entity_action.PLAYER_SLEEP, force ? 1 : 0, location, "HumanEntity.sleep");
    }

    /** {@code stopSleepInBed(true, setSpawnLocation)}, as on Paper. */
    @Override
    default void wakeup(boolean setSpawnLocation) {
        if (!isSleeping()) {
            throw new IllegalStateException("Cannot wakeup if not sleeping");
        }
        VEntityActions.flag(
                this, SoulEntities.entity_action.PLAYER_WAKE_UP, setSpawnLocation ? 1 : 0, null, "HumanEntity.wakeup");
    }

    @Override
    default Location getBedLocation() {
        if (!isSleeping()) {
            throw new IllegalStateException("Not sleeping");
        }
        Location at = VEntityKinds.pos(this, saved().get("sleeping_pos"));
        return at != null ? at : getLocation().getBlock().getLocation();
    }

    @Override
    default int getEnchantmentSeed() {
        return VEntityKinds.integer(this, "XpSeed", 0);
    }

    @Override
    default Location getLastDeathLocation() {
        return saved().get("LastDeathLocation") instanceof Map<?, ?> m ? VEntityLiving.globalPos(m) : null;
    }

    /** The saved respawn point (bed, anchor or {@code /spawnpoint}), without checking that it is still usable. */
    @Override
    default Location getPotentialRespawnLocation() {
        if (!(saved().get("respawn") instanceof Map<?, ?> m)) {
            return null;
        }
        Location at = VEntityLiving.globalPos(m);
        if (at != null) {
            at.setYaw(m.get("yaw") instanceof Number n ? n.floatValue() : 0);
            at.setPitch(m.get("pitch") instanceof Number n ? n.floatValue() : 0);
        }
        return at;
    }

    @Override
    default void setRespawnLocation(Location location, boolean force) {
        if (location == null) {
            if (getPotentialRespawnLocation() != null && !setRespawn(Map.of())) {
                throw new UnsupportedOperationException("Open Bukkit Layer: a respawn point cannot be cleared yet");
            }
            return;
        }
        if (location.getWorld() == null) {
            throw new IllegalArgumentException("Location has no world");
        }
        location = ApiEvents.respawn(this, location, force);
        if (location == null || !(location.getWorld() instanceof VWorld world)) {
            return;
        }
        // Vanilla's RespawnConfig, set at once; without force it holds only with a bed or anchor there
        Map<String, Object> respawn = new java.util.LinkedHashMap<>();
        respawn.put("dimension", world.dimensionKey());
        respawn.put("pos", new int[] {location.getBlockX(), location.getBlockY(), location.getBlockZ()});
        float yaw = location.getYaw() % 360;
        respawn.put("yaw", yaw >= 180 ? yaw - 360 : yaw < -180 ? yaw + 360 : yaw);
        respawn.put("pitch", Math.clamp(location.getPitch(), -90f, 90f));
        if (force) {
            respawn.put("forced", (byte) 1);
        }
        if (!setRespawn(respawn)) {
            // an older server or not on the player's world: Vanilla's command (always forced)
            command("execute in " + world.getKey() + " run spawnpoint " + getUniqueId() + " " + location.getBlockX()
                    + " " + location.getBlockY() + " " + location.getBlockZ() + " " + location.getYaw() + " "
                    + location.getPitch());
        }
    }

    /** Sets the player's {@code respawn} data (empty: none) at once; false where it cannot (an older server, another thread). */
    private boolean setRespawn(Map<String, Object> respawn) {
        var s = Native.scratch();
        String snbt = Snbt.write(Map.of("respawn", respawn));
        return SoulEntities.merge_nbt(Ctx.current(), s.uuid(getUniqueId()), s.str(snbt)) == SoulCore.status.OK;
    }

    @Override
    @SuppressWarnings("deprecation")
    default GameMode getPreviousGameMode() {
        return saved().get("previousPlayerGameType") instanceof Number n ? GameMode.getByValue(n.intValue()) : null;
    }

    @Override
    default int getDeathScreenScore() {
        return VEntityKinds.integer(this, "Score", 0);
    }

    @Override
    default boolean hasSeenWinScreen() {
        return VEntityKinds.bool(this, "seenCredits");
    }

    private int warden(String key) {
        return saved().get("warden_spawn_tracker") instanceof Map<?, ?> m && m.get(key) instanceof Number n
                ? n.intValue()
                : 0;
    }

    @Override
    default int getWardenWarningLevel() {
        return warden("warning_level");
    }

    @Override
    default int getWardenWarningCooldown() {
        return warden("cooldown_ticks");
    }

    @Override
    default int getWardenTimeSinceLastWarning() {
        return warden("ticks_since_last_warning");
    }

    // ----- Recipes (the recipe book as Vanilla saves it; changed with /recipe)

    @Override
    default Set<NamespacedKey> getDiscoveredRecipes() {
        Set<NamespacedKey> out = new java.util.HashSet<>();
        if (saved().get("recipeBook") instanceof Map<?, ?> book && book.get("recipes") instanceof List<?> recipes) {
            for (Object r : recipes) {
                NamespacedKey k = r instanceof String s ? NamespacedKey.fromString(s) : null;
                if (k != null) {
                    out.add(k);
                }
            }
        }
        return out;
    }

    @Override
    default boolean hasDiscoveredRecipe(NamespacedKey recipe) {
        return getDiscoveredRecipes().contains(recipe);
    }

    /** Runs {@code /recipe give|take} for the recipes that change: their number. */
    private int recipes(Collection<NamespacedKey> recipes, boolean give) {
        Set<NamespacedKey> known = getDiscoveredRecipes();
        int changed = 0;
        for (NamespacedKey r : recipes) {
            if (known.contains(r) != give) {
                command("recipe " + (give ? "give " : "take ") + getUniqueId() + " " + r);
                changed++;
            }
        }
        return changed;
    }

    @Override
    default int discoverRecipes(Collection<NamespacedKey> recipes) {
        return recipes(recipes, true);
    }

    @Override
    default int undiscoverRecipes(Collection<NamespacedKey> recipes) {
        return recipes(recipes, false);
    }

    @Override
    default void setSpectatorTarget(Entity entity) {
        if (getGameMode() != GameMode.SPECTATOR) {
            throw new IllegalArgumentException("Player must be in spectator mode");
        }
        command(
                entity == null
                        ? "execute as " + getUniqueId() + " run spectate"
                        : "spectate " + entity.getUniqueId() + " " + getUniqueId());
    }

    /** A console command, at once where this callback owns the world (as Paper's setters), else in its next tick. */
    private static void command(String line) {
        VanillaDispatch.run(Layer.server.getConsoleSender(), line);
    }

    // ----- The connection

    @Override
    default java.net.SocketAddress getSocketAddress() {
        return getAddress();
    }

    @Override
    default String getClientBrandName() {
        var s = Native.scratch();
        String[] brand = new String[1];
        int status = Native.forEach(
                sink -> SoulPlayers.client(Native.plugin, s.uuid(getUniqueId()), sink),
                info -> brand[0] = Native.string(info.asSlice(SoulPlayers.ClientInfo.brand, SoulCore.Str.SIZE)));
        String b = brand[0];
        return status != SoulCore.status.OK || b == null || b.isEmpty() ? null : b;
    }

    /** The player's own view distance (Paper's {@code setViewDistance}), else its world's. */
    @Override
    default int getViewDistance() {
        int own = VEntityTraits.on()
                ? (int) VEntityTraits.number(this, VEntityTraits.PLAYER_VIEW_DISTANCE, "Player.getViewDistance")
                : -1;
        return own < 0 ? getWorld().getViewDistance() : own;
    }

    /** The player's own view distance ({@code setSendViewDistance}: Soulshale sends what it shows), else its world's. */
    @Override
    default int getSendViewDistance() {
        int own = VEntityTraits.on()
                ? (int) VEntityTraits.number(this, VEntityTraits.PLAYER_VIEW_DISTANCE, "Player.getSendViewDistance")
                : -1;
        return own < 0 ? getWorld().getSendViewDistance() : own;
    }

    /** The player's own simulation distance (Paper's {@code setSimulationDistance}), else its world's. */
    @Override
    default int getSimulationDistance() {
        int own = VEntityTraits.on()
                ? (int) VEntityTraits.number(
                        this, VEntityTraits.PLAYER_SIMULATION_DISTANCE, "Player.getSimulationDistance")
                : -1;
        return own < 0 ? getWorld().getSimulationDistance() : own;
    }

    @Override
    default void storeCookie(NamespacedKey key, byte[] value) {
        if (value.length > 5120) {
            throw new IllegalArgumentException("Cookie value too large, must be smaller than 5120 bytes");
        }
        if (ClientApi.on()) {
            ClientApi.storeCookie(getUniqueId(), key.toString(), value);
            return;
        }
        ClientPackets.Buf b = new ClientPackets.Buf().string(key.toString()).varInt(value.length);
        b.out.writeBytes(value);
        ClientPackets.send(getUniqueId(), ClientPackets.of("minecraft:store_cookie", b));
    }

    // ----- Resource packs

    private static String hex(byte[] hash) {
        if (hash == null) {
            return "";
        }
        if (hash.length != 20) {
            throw new IllegalArgumentException("Resource pack hash should be 20 bytes long but was " + hash.length);
        }
        return java.util.HexFormat.of().formatHex(hash);
    }

    /** {@code players.push_resource_pack}. */
    private void pushPack(UUID id, String url, byte[] hash, Component prompt, boolean force) {
        java.util.Objects.requireNonNull(id, "id");
        java.util.Objects.requireNonNull(url, "url");
        var s = Native.scratch();
        MemorySegment spec = s.alloc(SoulPlayers.ResourcePackSpec.SIZE);
        spec.set(JAVA_INT, SoulPlayers.ResourcePackSpec.size, (int) SoulPlayers.ResourcePackSpec.SIZE);
        MemorySegment.copy(s.uuid(id), 0, spec, SoulPlayers.ResourcePackSpec.id, SoulCore.Uuid.SIZE);
        MemorySegment.copy(s.str(url), 0, spec, SoulPlayers.ResourcePackSpec.url, SoulCore.Str.SIZE);
        MemorySegment.copy(s.str(hex(hash)), 0, spec, SoulPlayers.ResourcePackSpec.hash, SoulCore.Str.SIZE);
        MemorySegment.copy(
                prompt == null ? s.text("", SoulCore.text_format.PLAIN) : EntityApi.json(s, Texts.json(prompt)),
                0,
                spec,
                SoulPlayers.ResourcePackSpec.prompt,
                SoulCore.Text.SIZE);
        spec.set(JAVA_INT, SoulPlayers.ResourcePackSpec.required, force ? 1 : 0);
        SoulPlayers.push_resource_pack(Native.plugin, s.uuid(getUniqueId()), spec);
    }

    private void popPacks(UUID id, boolean all) {
        var s = Native.scratch();
        SoulPlayers.pop_resource_pack(
                Native.plugin, s.uuid(getUniqueId()), s.uuid(id == null ? new UUID(0, 0) : id), all ? 1 : 0);
    }

    @Override
    default void removeResourcePack(UUID id) {
        popPacks(java.util.Objects.requireNonNull(id, "id"), false);
    }

    @Override
    default void removeResourcePacks() {
        popPacks(null, true);
    }

    @Override
    @SuppressWarnings("deprecation")
    default void addResourcePack(UUID id, String url, byte[] hash, String prompt, boolean force) {
        pushPack(id, url, hash, prompt == null ? null : Texts.legacy(prompt), force);
    }

    @Override
    default void setResourcePack(UUID id, String url, byte[] hash, Component prompt, boolean force) {
        removeResourcePacks();
        pushPack(id, url, hash, prompt, force);
    }

    @Override
    @SuppressWarnings("deprecation")
    default void setResourcePack(UUID id, String url, byte[] hash, String prompt, boolean force) {
        setResourcePack(id, url, hash, prompt == null ? null : Texts.legacy(prompt), force);
    }

    @Override
    @SuppressWarnings("deprecation")
    default void setResourcePack(String url, byte[] hash, String prompt, boolean force) {
        setResourcePack(
                UUID.nameUUIDFromBytes(url.getBytes(java.nio.charset.StandardCharsets.UTF_8)),
                url,
                hash,
                prompt,
                force);
    }

    // ----- Bans and the whitelist

    @Override
    default void setWhitelisted(boolean value) {
        VOfflinePlayer.setOnList(SoulServer.access_list.WHITELIST, getUniqueId(), getName(), value, "");
    }

    @Override
    default <E extends org.bukkit.BanEntry<? super com.destroystokyo.paper.profile.PlayerProfile>> E ban(
            String reason, java.util.Date expires, String source) {
        return VOfflinePlayer.ban(this, reason, expires, source);
    }

    @Override
    default <E extends org.bukkit.BanEntry<? super com.destroystokyo.paper.profile.PlayerProfile>> E ban(
            String reason, java.time.Instant expires, String source) {
        return ban(reason, expires == null ? null : java.util.Date.from(expires), source);
    }

    @Override
    default <E extends org.bukkit.BanEntry<? super com.destroystokyo.paper.profile.PlayerProfile>> E ban(
            String reason, java.time.Duration duration, String source) {
        return ban(
                reason,
                duration == null
                        ? null
                        : java.util.Date.from(java.time.Instant.now().plus(duration)),
                source);
    }

    @Override
    @SuppressWarnings("deprecation")
    default <E extends org.bukkit.BanEntry<? super com.destroystokyo.paper.profile.PlayerProfile>> E ban(
            String reason, java.util.Date expires, String source, boolean kickPlayer) {
        E entry = ban(reason, expires, source);
        if (kickPlayer) {
            kickPlayer(reason);
        }
        return entry;
    }

    @Override
    default <E extends org.bukkit.BanEntry<? super com.destroystokyo.paper.profile.PlayerProfile>> E ban(
            String reason, java.time.Instant expires, String source, boolean kickPlayer) {
        return ban(reason, expires == null ? null : java.util.Date.from(expires), source, kickPlayer);
    }

    @Override
    default <E extends org.bukkit.BanEntry<? super com.destroystokyo.paper.profile.PlayerProfile>> E ban(
            String reason, java.time.Duration duration, String source, boolean kickPlayer) {
        return ban(
                reason,
                duration == null
                        ? null
                        : java.util.Date.from(java.time.Instant.now().plus(duration)),
                source,
                kickPlayer);
    }

    @Override
    @SuppressWarnings("deprecation")
    default org.bukkit.BanEntry<java.net.InetAddress> banIp(
            String reason, java.util.Date expires, String source, boolean kickPlayer) {
        java.net.InetSocketAddress address = getAddress();
        if (address == null) {
            throw new IllegalStateException("The player has no address");
        }
        org.bukkit.BanEntry<java.net.InetAddress> entry = VBanEntry.ip(address.getAddress(), reason, expires, source);
        if (kickPlayer) {
            kickPlayer(reason);
        }
        return entry;
    }

    @Override
    default org.bukkit.BanEntry<java.net.InetAddress> banIp(
            String reason, java.time.Instant expires, String source, boolean kickPlayer) {
        return banIp(reason, expires == null ? null : java.util.Date.from(expires), source, kickPlayer);
    }

    @Override
    default org.bukkit.BanEntry<java.net.InetAddress> banIp(
            String reason, java.time.Duration duration, String source, boolean kickPlayer) {
        return banIp(
                reason,
                duration == null
                        ? null
                        : java.util.Date.from(java.time.Instant.now().plus(duration)),
                source,
                kickPlayer);
    }

    // ----- Items: giving and dropping

    /** What {@link #give} could not put into the inventory, and the items it dropped of it. */
    record GiveResult(Collection<ItemStack> leftovers, Collection<Item> drops)
            implements io.papermc.paper.entity.PlayerGiveResult {}

    /** Gives items as {@code /give} does: into the inventory, the rest dropped at the player for them only (or left over). */
    @Override
    default io.papermc.paper.entity.PlayerGiveResult give(Collection<ItemStack> items, boolean dropIfFull) {
        List<ItemStack> leftovers = new ArrayList<>();
        List<Item> drops = new ArrayList<>();
        for (ItemStack item : items) {
            if (item == null || item.isEmpty()) {
                continue;
            }
            for (ItemStack rest : getInventory().addItem(item.clone()).values()) {
                leftovers.add(rest);
                if (dropIfFull) {
                    UUID self = getUniqueId();
                    drops.add(getWorld().dropItem(getLocation(), rest, e -> {
                        e.setPickupDelay(0);
                        e.setOwner(self);
                    }));
                }
            }
        }
        // Paper ends with containerMenu.broadcastChanges(): the slot change events come within the call.
        ((VPlayer) this).broadcastChanges();
        return new GiveResult(List.copyOf(leftovers), List.copyOf(drops));
    }

    /**
     * Vanilla's {@code Player.drop}: from the eyes, thrown where the player looks (or in a random
     * direction), picked up after 2 seconds, the player its thrower.
     */
    @Override
    // IdentityBinaryExpression: two draws of the random source (Vanilla's triangular spread), not one value twice.
    @SuppressWarnings("IdentityBinaryExpression")
    default Item dropItem(ItemStack item, boolean throwRandomly, Consumer<Item> function) {
        if (item == null || item.isEmpty()) {
            return null;
        }
        var r = java.util.concurrent.ThreadLocalRandom.current();
        Location at = getLocation();
        org.bukkit.util.Vector velocity;
        if (throwRandomly) {
            double f = r.nextFloat() * 0.5;
            double g = r.nextFloat() * Math.PI * 2;
            velocity = new org.bukkit.util.Vector(-Math.sin(g) * f, 0.2, Math.cos(g) * f);
        } else {
            double pitch = Math.toRadians(at.getPitch());
            double yaw = Math.toRadians(at.getYaw());
            double k = r.nextFloat() * Math.PI * 2;
            double l = 0.02 * r.nextFloat();
            velocity = new org.bukkit.util.Vector(
                    -Math.sin(yaw) * Math.cos(pitch) * 0.3 + Math.cos(k) * l,
                    -Math.sin(pitch) * 0.3 + 0.1 + (r.nextFloat() - r.nextFloat()) * 0.1,
                    Math.cos(yaw) * Math.cos(pitch) * 0.3 + Math.sin(k) * l);
        }
        at.setY(at.getY() + getEyeHeight() - 0.3);
        UUID self = getUniqueId();
        return getWorld().dropItem(at, item.clone(), e -> {
            e.setPickupDelay(40);
            e.setThrower(self);
            e.setVelocity(velocity);
            if (function != null) {
                function.accept(e);
            }
        });
    }

    @Override
    default Item dropItem(int slot, int amount, boolean throwRandomly, Consumer<Item> function) {
        var inventory = getInventory();
        if (slot < 0 || slot >= inventory.getSize()) {
            throw new IllegalArgumentException("Slot " + slot + " is not in the inventory");
        }
        ItemStack in = inventory.getItem(slot);
        if (in == null || in.isEmpty() || amount <= 0) {
            return null;
        }
        int n = Math.min(amount, in.getAmount());
        ItemStack dropped = in.asQuantity(n);
        in.setAmount(in.getAmount() - n);
        inventory.setItem(slot, in.getAmount() <= 0 ? null : in);
        return dropItem(dropped, throwRandomly, function);
    }

    @Override
    default Item dropItem(EquipmentSlot slot, int amount, boolean throwRandomly, Consumer<Item> function) {
        var inventory = getInventory();
        ItemStack in = inventory.getItem(slot);
        if (in == null || in.isEmpty() || amount <= 0) {
            return null;
        }
        int n = Math.min(amount, in.getAmount());
        ItemStack dropped = in.asQuantity(n);
        in.setAmount(in.getAmount() - n);
        inventory.setItem(slot, in.getAmount() <= 0 ? null : in);
        return dropItem(dropped, throwRandomly, function);
    }

    /** Drops the held item (one, or the whole stack), as the drop key does. */
    @Override
    default boolean dropItem(boolean dropAll) {
        ItemStack held = getInventory().getItemInMainHand();
        return !held.isEmpty() && dropItem(EquipmentSlot.HAND, dropAll ? held.getAmount() : 1, false, null) != null;
    }
}
