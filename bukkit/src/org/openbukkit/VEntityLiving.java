// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.lang.foreign.MemorySegment;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.bukkit.FluidCollisionMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Sound;
import org.bukkit.Tag;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.util.RayTraceResult;
import org.bukkit.util.Vector;
import org.openbukkit.abi.SoulCore;
import org.openbukkit.abi.SoulEntities;
import org.openbukkit.jvm.Native;

/**
 * What every living entity answers besides {@link VEntity}'s members (#529): eyes and what they
 * see, sounds, the killer, brain memories, knockback, and the animations and entity events its
 * viewers see, as Vanilla's {@code LivingEntity} answers them. A mixin of every living entity
 * type; players have it through {@link VPlayerMore} (their own members win).
 */
public interface VEntityLiving extends LivingEntity, VEntityLaunch {
    // ----- Eyes and what they see

    /** The type's eye height (Vanilla's entity type data), scaled with its current height (babies, scale). */
    @Override
    default double getEyeHeight() {
        float[] dims = VEntityCore.dimensions(getType());
        return dims == null || dims[0] <= 0 ? getHeight() * 0.85 : dims[1] * (getHeight() / dims[0]);
    }

    @Override
    default double getEyeHeight(boolean ignorePose) {
        return getEyeHeight();
    }

    @Override
    default Location getEyeLocation() {
        Location at = getLocation();
        at.setY(at.getY() + getEyeHeight());
        return at;
    }

    /** The blocks along the line of sight up to the first one not passed through (at most {@code maxLength} kept). */
    private List<Block> sight(Set<Material> transparent, int maxDistance, int maxLength) {
        List<Block> blocks = new ArrayList<>();
        var it = new org.bukkit.util.BlockIterator(this, Math.min(maxDistance, 120));
        while (it.hasNext()) {
            Block block = it.next();
            blocks.add(block);
            if (maxLength != 0 && blocks.size() > maxLength) {
                blocks.remove(0);
            }
            Material type = block.getType();
            if (transparent == null ? !type.isAir() : !transparent.contains(type)) {
                break;
            }
        }
        return blocks;
    }

    @Override
    default List<Block> getLineOfSight(Set<Material> transparent, int maxDistance) {
        return sight(transparent, maxDistance, 0);
    }

    @Override
    default Block getTargetBlock(Set<Material> transparent, int maxDistance) {
        return sight(transparent, maxDistance, 1).get(0);
    }

    @Override
    default List<Block> getLastTwoTargetBlocks(Set<Material> transparent, int maxDistance) {
        return sight(transparent, maxDistance, 2);
    }

    @Override
    default RayTraceResult rayTraceBlocks(double maxDistance, FluidCollisionMode mode) {
        Location eye = getEyeLocation();
        return getWorld().rayTraceBlocks(eye, eye.getDirection(), maxDistance, mode, false);
    }

    @Override
    default Block getTargetBlockExact(int maxDistance, FluidCollisionMode mode) {
        RayTraceResult hit = rayTraceBlocks(maxDistance, mode);
        return hit == null ? null : hit.getHitBlock();
    }

    private static FluidCollisionMode fluids(com.destroystokyo.paper.block.TargetBlockInfo.FluidMode mode) {
        return switch (mode) {
            case NEVER -> FluidCollisionMode.NEVER;
            case SOURCE_ONLY -> FluidCollisionMode.SOURCE_ONLY;
            case ALWAYS -> FluidCollisionMode.ALWAYS;
        };
    }

    @Override
    default Block getTargetBlock(int maxDistance, com.destroystokyo.paper.block.TargetBlockInfo.FluidMode mode) {
        return getTargetBlockExact(maxDistance, fluids(mode));
    }

    @Override
    default BlockFace getTargetBlockFace(int maxDistance, FluidCollisionMode mode) {
        RayTraceResult hit = rayTraceBlocks(maxDistance, mode);
        return hit == null ? null : hit.getHitBlockFace();
    }

    @Override
    default BlockFace getTargetBlockFace(
            int maxDistance, com.destroystokyo.paper.block.TargetBlockInfo.FluidMode mode) {
        return getTargetBlockFace(maxDistance, fluids(mode));
    }

    @Override
    default com.destroystokyo.paper.block.TargetBlockInfo getTargetBlockInfo(
            int maxDistance, com.destroystokyo.paper.block.TargetBlockInfo.FluidMode mode) {
        RayTraceResult hit = rayTraceBlocks(maxDistance, fluids(mode));
        return hit == null || hit.getHitBlock() == null
                ? null
                : new com.destroystokyo.paper.block.TargetBlockInfo(hit.getHitBlock(), hit.getHitBlockFace());
    }

    /**
     * The first other entity on the line of sight, blocks in front of it hide it unless ignored;
     * as Paper's {@code getTargetEntity} (a clip of each box), not one whose box holds the eyes.
     */
    @Override
    default RayTraceResult rayTraceEntities(int maxDistance, boolean ignoreBlocks) {
        if (maxDistance < 1 || maxDistance > 120) {
            throw new IllegalArgumentException("maxDistance must be between 1-120");
        }
        Location eye = getEyeLocation();
        Vector dir = eye.getDirection();
        UUID self = getUniqueId();
        Vector from = eye.toVector();
        RayTraceResult hit = getWorld()
                .rayTraceEntities(
                        eye,
                        dir,
                        maxDistance,
                        e -> !e.getUniqueId().equals(self)
                                && pickable(e)
                                && !e.getBoundingBox().contains(from));
        if (hit == null || ignoreBlocks) {
            return hit;
        }
        RayTraceResult block = getWorld().rayTraceBlocks(eye, dir, maxDistance, FluidCollisionMode.NEVER, true);
        return block != null
                        && block.getHitPosition().distanceSquared(eye.toVector())
                                < hit.getHitPosition().distanceSquared(eye.toVector())
                ? null
                : hit;
    }

    /** Vanilla's {@code isPickable}: what a player's crosshair can target (no items, orbs, projectiles, markers or spectators). */
    private static boolean pickable(Entity e) {
        return !(e instanceof org.bukkit.entity.Item
                || e instanceof org.bukkit.entity.ExperienceOrb
                || e instanceof org.bukkit.entity.Projectile
                || e instanceof org.bukkit.entity.AreaEffectCloud
                || e instanceof org.bukkit.entity.Marker
                || e instanceof org.bukkit.entity.Display
                || e instanceof org.bukkit.entity.LightningStrike
                || e instanceof org.bukkit.entity.EvokerFangs
                || e instanceof org.bukkit.entity.ArmorStand a && a.isMarker()
                || e instanceof org.bukkit.entity.Player p && p.getGameMode() == org.bukkit.GameMode.SPECTATOR
                || e.isDead());
    }

    @Override
    default Entity getTargetEntity(int maxDistance, boolean ignoreBlocks) {
        RayTraceResult hit = rayTraceEntities(maxDistance, ignoreBlocks);
        return hit == null ? null : hit.getHitEntity();
    }

    @Override
    default com.destroystokyo.paper.entity.TargetEntityInfo getTargetEntityInfo(int maxDistance, boolean ignoreBlocks) {
        RayTraceResult hit = rayTraceEntities(maxDistance, ignoreBlocks);
        return hit == null || hit.getHitEntity() == null
                ? null
                : new com.destroystokyo.paper.entity.TargetEntityInfo(hit.getHitEntity(), hit.getHitPosition());
    }

    /** Vanilla's {@code hasLineOfSight}: no block between the eyes and the point, at most 128 blocks away. */
    @Override
    default boolean hasLineOfSight(Location to) {
        Location eye = getEyeLocation();
        if (to.getWorld() == null || !to.getWorld().equals(eye.getWorld())) {
            return false;
        }
        Vector dir = to.toVector().subtract(eye.toVector());
        double distance = dir.length();
        if (distance > 128) {
            return false;
        }
        if (distance < 1e-7) {
            return true;
        }
        return getWorld().rayTraceBlocks(eye, dir, distance, FluidCollisionMode.NEVER, false) == null;
    }

    @Override
    default boolean hasLineOfSight(Entity other) {
        Location to = other instanceof LivingEntity l ? l.getEyeLocation() : other.getLocation();
        return hasLineOfSight(to);
    }

    /** An attribute the entity's type does not have, at the attribute's default (MythicMobs; ABI 1.1). */
    @Override
    default void registerAttribute(org.bukkit.attribute.Attribute attribute) {
        if (VEntity.attributeQuiet(this, attribute) != null) {
            return;
        }
        int key = Api.key(attribute.getKey().toString());
        var s = Native.scratch();
        Ctx.check(
                SoulEntities.register_attribute(Ctx.current(), s.uuid(getUniqueId()), key, s.alloc(4)),
                "Attributable.registerAttribute");
    }

    // ----- State kept in the entity's data

    /** Vanilla's {@code invulnerableTime}: the ticks a new hit does no damage. */
    @Override
    default int getNoDamageTicks() {
        return this instanceof VEntity v && !VEntityKinds.DETACHED.containsKey(getUniqueId())
                ? (int) v.prop(SoulEntities.prop.NO_DAMAGE_TICKS, 0)
                : VEntityKinds.integer(this, "invulnerable_time", 0);
    }

    @Override
    default void setNoDamageTicks(int ticks) {
        if (this instanceof VEntity v && !VEntityKinds.DETACHED.containsKey(getUniqueId())) {
            v.setProp(SoulEntities.prop.NO_DAMAGE_TICKS, ticks, "LivingEntity.setNoDamageTicks");
        } else {
            VEntityKinds.merge(this, "invulnerable_time", ticks);
        }
    }

    @Override
    default boolean isGliding() {
        double gliding = VEntityProps.get(this, SoulEntities.prop.GLIDING, -1);
        return gliding < 0 ? VEntityKinds.bool(this, "FallFlying") : gliding != 0;
    }

    /** Gliding until the next tick ends it, unless the entity can glide (an elytra), as in Vanilla. */
    @Override
    default void setGliding(boolean gliding) {
        VEntityProps.set(this, SoulEntities.prop.GLIDING, gliding ? 1 : 0, "LivingEntity.setGliding");
    }

    @Override
    default boolean isSwimming() {
        double swimming = VEntityProps.get(this, SoulEntities.prop.SWIMMING, -1);
        return swimming < 0 ? getPose() == org.bukkit.entity.Pose.SWIMMING : swimming != 0;
    }

    /** Swimming until the next tick ends it out of water, as in Vanilla. */
    @Override
    default void setSwimming(boolean swimming) {
        if (!ApiEvents.swim(this, isSwimming(), swimming)) {
            return;
        }
        VEntityProps.set(this, SoulEntities.prop.SWIMMING, swimming ? 1 : 0, "LivingEntity.setSwimming");
    }

    @Override
    default void damage(double amount) {
        VEntityProps.damage(this, amount, (Entity) null);
    }

    @Override
    default void damage(double amount, Entity source) {
        VEntityProps.damage(this, amount, source);
    }

    @Override
    default void damage(double amount, org.bukkit.damage.DamageSource source) {
        VEntityProps.damage(this, amount, source);
    }

    /** Vanilla's {@code onClimbable}: in a climbable block, or an open trapdoor above a ladder facing the same way. */
    @Override
    default boolean isClimbing() {
        if (this instanceof Player p && p.getGameMode() == org.bukkit.GameMode.SPECTATOR) {
            return false;
        }
        Block feet = getLocation().getBlock();
        if (Tag.CLIMBABLE.isTagged(feet.getType())) {
            return true;
        }
        if (feet.getBlockData() instanceof org.bukkit.block.data.type.TrapDoor door
                && door.isOpen()
                && feet.getRelative(BlockFace.DOWN).getBlockData()
                        instanceof org.bukkit.block.data.type.Ladder ladder) {
            return ladder.getFacing() == door.getFacing();
        }
        return false;
    }

    @Override
    default int getActiveItemUsedTime() {
        ItemStack item = getActiveItem();
        if (item == null || item.isEmpty()) {
            return 0;
        }
        return item.getMaxItemUseDuration(this) - getActiveItemRemainingTime();
    }

    @Override
    default boolean canBreatheUnderwater() {
        return tagged("can_breathe_under_water");
    }

    private boolean tagged(String tag) {
        Tag<EntityType> t =
                org.bukkit.Bukkit.getTag(Tag.REGISTRY_ENTITY_TYPES, NamespacedKey.minecraft(tag), EntityType.class);
        return t != null && t.isTagged(getType());
    }

    @Override
    @SuppressWarnings("deprecation")
    default org.bukkit.entity.EntityCategory getCategory() {
        // Paper no longer answers it: entity type tags replace the categories.
        throw new UnsupportedOperationException("Method no longer applicable. Use Tags instead.");
    }

    // ----- Brain memories (as Vanilla saves them: Brain.memories.<key>.value)

    @Override
    @SuppressWarnings("unchecked")
    default <T> T getMemory(org.bukkit.entity.memory.MemoryKey<T> key) {
        if (!(VEntityKinds.nbt(this).get("Brain") instanceof Map<?, ?> brain
                && brain.get("memories") instanceof Map<?, ?> memories
                && memories.get(key.getKey().toString()) instanceof Map<?, ?> memory)) {
            return null;
        }
        Object v = memory.get("value");
        Class<T> type = key.getMemoryClass();
        Object out;
        if (type == Location.class) {
            out = v instanceof Map<?, ?> pos ? globalPos(pos) : null;
        } else if (type == UUID.class) {
            out = VEntityKinds.uuid(v);
        } else if (type == Boolean.class) {
            out = v instanceof Number n ? n.intValue() != 0 : null;
        } else if (type == Integer.class) {
            out = v instanceof Number n ? n.intValue() : null;
        } else if (type == Long.class) {
            out = v instanceof Number n ? n.longValue() : null;
        } else {
            out = null;
        }
        return (T) out;
    }

    /** A {@code GlobalPos} ({@code {dimension, pos}}) as a location; null when the world is not loaded. */
    static Location globalPos(Map<?, ?> pos) {
        if (!(pos.get("dimension") instanceof String dim) || !(pos.get("pos") instanceof int[] p) || p.length != 3) {
            return null;
        }
        World w = org.bukkit.Bukkit.getWorld(NamespacedKey.fromString(dim));
        return w == null ? null : new Location(w, p[0], p[1], p[2]);
    }

    static Map<String, Object> globalPosNbt(Location at) {
        Map<String, Object> pos = new java.util.LinkedHashMap<>();
        pos.put("dimension", at.getWorld().getKey().toString());
        pos.put("pos", VEntityKinds.posNbt(at));
        return pos;
    }

    @Override
    default <T> void setMemory(org.bukkit.entity.memory.MemoryKey<T> key, T value) {
        String id = key.getKey().toString();
        if (value == null) {
            if (getMemory(key) != null) {
                throw new UnsupportedOperationException("Open Bukkit Layer: a brain memory cannot be cleared yet");
            }
            return;
        }
        if (!(value instanceof Boolean
                || value instanceof Integer
                || value instanceof Long
                || value instanceof java.util.UUID
                || value instanceof org.bukkit.Location)) {
            // as Paper: only values of the memory types map, whatever the key's own type
            throw new UnsupportedOperationException("Do not know how to map " + value);
        }
        Object nbt = switch (value) {
            case Location at -> globalPosNbt(at);
            case UUID u -> VEntityKinds.uuidNbt(u);
            case Boolean b -> VEntityKinds.b(b);
            default -> value;
        };
        Map<String, Object> memory = new java.util.LinkedHashMap<>();
        memory.put("value", nbt);
        VEntityKinds.merge(this, "Brain", Map.of("memories", Map.of(id, memory)));
    }

    // ----- Damage

    // ----- Entities 2.8 (#588)

    @Override
    default boolean isJumping() {
        return VEntityTraits.flag(this, VEntityTraits.JUMPING, "LivingEntity.isJumping");
    }

    @Override
    default void setJumping(boolean jumping) {
        VEntityTraits.set(this, VEntityTraits.JUMPING, jumping, "LivingEntity.setJumping");
    }

    @Override
    default boolean isRiptiding() {
        return VEntityTraits.flag(this, VEntityTraits.RIPTIDING, "LivingEntity.isRiptiding");
    }

    @Override
    default void setRiptiding(boolean riptiding) {
        VEntityTraits.set(this, VEntityTraits.RIPTIDING, riptiding, "LivingEntity.setRiptiding");
    }

    @Override
    default int getNoActionTicks() {
        return (int) VEntityTraits.number(this, VEntityTraits.NO_ACTION_TICKS, "LivingEntity.getNoActionTicks");
    }

    @Override
    default void setNoActionTicks(int ticks) {
        if (ticks < 0) {
            throw new IllegalArgumentException("ticks must be >= 0");
        }
        VEntityTraits.set(this, VEntityTraits.NO_ACTION_TICKS, ticks, "LivingEntity.setNoActionTicks");
    }

    /** Paper's: the player counts as the last to hurt the entity for the next 100 ticks (its drops and experience). */
    @Override
    default void setKiller(Player killer) {
        VEntityTraits.need("LivingEntity.setKiller");
        MemorySegment rec = VEntityGameActs.record(SoulCore.value_tag.UUID);
        if (killer != null) {
            MemorySegment.copy(
                    Native.scratchKept().uuid(killer.getUniqueId()), 0, rec, SoulCore.Value.uuid, SoulCore.Uuid.SIZE);
        }
        VEntityGameActs.set(this, VEntityTraits.KILLER, rec, "LivingEntity.setKiller");
    }

    /**
     * {@code ItemStack.hurtAndBreak} by this entity: unbreaking and the like apply, a creative
     * player's items take no damage; the damaged copy, empty once it broke.
     */
    @Override
    default ItemStack damageItemStack(ItemStack stack, int amount) {
        VEntityKinds.notNull(stack, "Stack");
        // as Paper: a plugin's damage also wears a creative player's stack
        boolean infinite = false;
        // hurtAndBreak leaves an item that takes no damage alone, without an event
        if (!damageable(stack)) {
            return stack;
        }
        // The item damage events of hurtAndBreak: cancelled, nothing changes.
        if (amount > 0 && !infinite && !stack.getType().isAir()) {
            if (this instanceof Player p && Events.listens(org.bukkit.event.player.PlayerItemDamageEvent.class)) {
                var event = new org.bukkit.event.player.PlayerItemDamageEvent(p, stack, amount, amount);
                if (!ApiEvents.call(event)) {
                    return stack;
                }
                amount = event.getDamage();
            } else if (!(this instanceof Player)
                    && Events.listens(io.papermc.paper.event.entity.EntityDamageItemEvent.class)) {
                var event = new io.papermc.paper.event.entity.EntityDamageItemEvent(this, stack, amount);
                if (!ApiEvents.call(event)) {
                    return stack;
                }
                amount = event.getDamage();
            }
        }
        long handle = Api.stack(VItemStack.snbt(stack));
        try {
            var s = Native.scratch();
            MemorySegment out = s.alloc(8);
            Ctx.check(
                    org.openbukkit.abi.SoulItems.damage_item(Native.plugin, handle, amount, infinite ? 1 : 0, out),
                    "LivingEntity.damageItemStack");
            return VItemStack.fromSnbt(Api.take(out.get(java.lang.foreign.ValueLayout.JAVA_LONG, 0)));
        } finally {
            Api.release(handle);
        }
    }

    /** {@code ItemStack.isDamageableItem}: with a maximum damage, not unbreakable. */
    private static boolean damageable(ItemStack stack) {
        if (stack.getType().isAir()) {
            return false;
        }
        org.bukkit.inventory.meta.ItemMeta meta = stack.getItemMeta();
        boolean max = stack.getType().getMaxDurability() > 0
                || meta instanceof org.bukkit.inventory.meta.Damageable d && d.hasMaxDamage();
        return max && (meta == null || !meta.isUnbreakable());
    }

    /** Vanilla's {@code canUseSlot} of the entity: the slots it can wear or hold something in. */
    @Override
    default boolean canUseEquipmentSlot(EquipmentSlot slot) {
        if (slot == null) {
            // as Paper: no slot is no restriction
            return true;
        }
        int id = switch (slot) {
            case HAND -> 0;
            case OFF_HAND -> 1;
            case FEET -> 2;
            case LEGS -> 3;
            case CHEST -> 4;
            case HEAD -> 5;
            case BODY -> 6;
            case SADDLE -> 7;
        };
        return VEntityTraits.actFlag(
                this, VEntityTraits.CAN_USE_SLOT, id, null, null, "LivingEntity.canUseEquipmentSlot");
    }

    /** The colour of the entity on the locator bar ({@code locator_bar_icon}), null for its default. */
    @Override
    default org.bukkit.Color getWaypointColor() {
        return VEntityKinds.nbt(this).get("locator_bar_icon") instanceof Map<?, ?> icon
                        && icon.get("color") instanceof Number c
                ? org.bukkit.Color.fromRGB(c.intValue() & 0xFFFFFF)
                : null;
    }

    /** As {@code /waypoint modify}: a colour, or null for the default. */
    @Override
    default void setWaypointColor(org.bukkit.Color color) {
        if (removedIcon("color", color == null ? null : color.asRGB())) {
            return;
        }
        waypoint(color == null ? "color reset" : String.format("color hex %06X", color.asRGB()));
    }

    @Override
    default net.kyori.adventure.key.Key getWaypointStyle() {
        String style = VEntityKinds.nbt(this).get("locator_bar_icon") instanceof Map<?, ?> icon
                        && icon.get("style") instanceof String s
                ? s
                : "minecraft:default";
        return net.kyori.adventure.key.Key.key(style);
    }

    @Override
    default void setWaypointStyle(net.kyori.adventure.key.Key style) {
        if (removedIcon("style", style == null ? null : style.asString())) {
            return;
        }
        waypoint(style == null ? "style reset" : "style set " + style.asString());
    }

    /** The locator bar icon of an entity a plugin removed: kept in its data as Paper's removed entity keeps it. */
    @SuppressWarnings("unchecked")
    private boolean removedIcon(String key, Object value) {
        return VEntity.editRemoved(this, d -> {
            Map<String, Object> icon = d.get("locator_bar_icon") instanceof Map<?, ?> m
                    ? new java.util.LinkedHashMap<>((Map<String, Object>) m)
                    : new java.util.LinkedHashMap<>();
            if (value == null) {
                icon.remove(key);
            } else {
                icon.put(key, value);
            }
            d.put("locator_bar_icon", icon);
        });
    }

    /** As {@code /waypoint modify}, at once where this callback owns the world (as Paper's setter), else in its next tick. */
    private void waypoint(String change) {
        VanillaDispatch.run(Layer.server.getConsoleSender(), "waypoint modify " + getUniqueId() + " " + change);
    }

    /**
     * The player who hurt the entity last ({@code lastHurtByPlayer}, as Paper's); before entities
     * 2.8 the player of its last damage.
     */
    @Override
    default Player getKiller() {
        if (VEntityTraits.on()) {
            return VEntityTraits.player(VEntityTraits.uuid(this, VEntityTraits.KILLER, "LivingEntity.getKiller"));
        }
        return lastDamager();
    }

    /** The player who hit the entity last (directly or with a projectile), from its last damage. */
    private Player lastDamager() {
        if (!(getLastDamageCause() instanceof org.bukkit.event.entity.EntityDamageByEntityEvent hit)) {
            return null;
        }
        Entity damager = hit.getDamager();
        if (damager instanceof org.bukkit.entity.Projectile p && p.getShooter() instanceof Player shooter) {
            return shooter;
        }
        return damager instanceof Player p ? p : null;
    }

    // ----- Paper's collision and air state (VEntityPaper)

    /** Paper's {@code collides}: a living entity that does not collide neither pushes nor is pushed. */
    @Override
    default boolean isCollidable() {
        return VEntityPaper.get(this, VEntityPaper.COLLIDABLE, 1) != 0;
    }

    @Override
    default void setCollidable(boolean collidable) {
        VEntityPaper.set(this, VEntityPaper.COLLIDABLE, collidable ? 1 : 0, 1, "LivingEntity.setCollidable");
    }

    /** The entities it collides with against {@link #isCollidable()} (not saved, as on Paper). */
    @Override
    default Set<UUID> getCollidableExemptions() {
        return VEntityPaper.exemptions(this);
    }

    /** The cap its air refills to ({@code getMaxAirSupply}); saved as Paper saves it. */
    @Override
    default int getMaximumAir() {
        return (int) VEntityPaper.get(this, VEntityPaper.MAX_AIR, VEntityPaper.vanillaMaxAir(this));
    }

    @Override
    default void setMaximumAir(int ticks) {
        VEntityPaper.set(
                this,
                VEntityPaper.MAX_AIR,
                Math.max(ticks, 0),
                VEntityPaper.vanillaMaxAir(this),
                "LivingEntity.setMaximumAir");
    }

    /** Vanilla's {@code lastHurt}: within the no-damage ticks a hit counts only by what it deals above it. */
    @Override
    default double getLastDamage() {
        Native.scratch();
        int[] status = new int[1];
        double value = Api.prop(getUniqueId(), SoulEntities.prop.LAST_DAMAGE, status);
        return status[0] == SoulCore.status.OK ? value : 0;
    }

    @Override
    default void setLastDamage(double damage) {
        if (this instanceof VPlayer p) {
            p.set(SoulEntities.prop.LAST_DAMAGE, damage);
            return;
        }
        Native.scratch();
        Ctx.check(Api.setProp(getUniqueId(), SoulEntities.prop.LAST_DAMAGE, damage), "LivingEntity.setLastDamage");
    }

    /** Vanilla's {@code yBodyRot}; a player's client turns its own body. */
    @Override
    default float getBodyYaw() {
        if (this instanceof org.bukkit.entity.ArmorStand) {
            // Vanilla's armor stand turns its body with its yaw every tick
            return getLocation().getYaw();
        }
        Double own = this instanceof VEntity v ? v.keptValue(SoulEntities.prop.BODY_YAW) : null;
        if (own != null) {
            return own.floatValue();
        }
        Native.scratch();
        int[] status = new int[1];
        double value = Api.prop(getUniqueId(), SoulEntities.prop.BODY_YAW, status);
        if (status[0] == SoulCore.status.OK) {
            return (float) value;
        }
        float yaw = getLocation().getYaw();
        return this instanceof VEntity v ? (float) v.kept(SoulEntities.prop.BODY_YAW, yaw) : yaw;
    }

    @Override
    default void setBodyYaw(float yaw) {
        if (this instanceof org.bukkit.entity.ArmorStand && this instanceof VEntity v) {
            // Vanilla's armor stand turns its head instead: its body follows its yaw
            v.setProp(SoulEntities.prop.HEAD_YAW, yaw, "LivingEntity.setBodyYaw");
            return;
        }
        Native.scratch();
        int status = Api.setProp(getUniqueId(), SoulEntities.prop.BODY_YAW, yaw);
        if (status == SoulCore.status.INVALID_ARGUMENT && this instanceof VEntity v) {
            // a player, whose client turns its body: kept for the getter, as Paper's field
            v.keep(SoulEntities.prop.BODY_YAW, yaw);
        } else if (status != SoulCore.status.UNSUPPORTED) {
            Ctx.check(status, "LivingEntity.setBodyYaw");
        }
    }

    /** Vanilla's {@code knockback}: lessened by the knockback resistance, away from the given direction. */
    @Override
    default void knockback(double strength, double directionX, double directionZ) {
        var resistance = VEntity.attributeQuiet(this, org.bukkit.attribute.Attribute.KNOCKBACK_RESISTANCE);
        strength *= 1 - (resistance == null ? 0 : resistance.getValue());
        if (strength <= 0) {
            return;
        }
        Vector push = new Vector(directionX, 0, directionZ);
        if (push.lengthSquared() < 1e-14) {
            return;
        }
        push.normalize().multiply(strength);
        push = ApiEvents.knockback(this, strength, push);
        if (push == null) {
            return;
        }
        Vector v = getVelocity();
        setVelocity(new Vector(
                v.getX() / 2 - push.getX(),
                isOnGround() ? Math.min(0.4, v.getY() / 2 + strength) : v.getY(),
                v.getZ() / 2 - push.getZ()));
    }

    @Override
    default void attack(Entity target) {
        if (target == null || !target.getWorld().equals(getWorld())) {
            throw new IllegalArgumentException("The target must be in the entity's world");
        }
        if (this instanceof Player player) {
            // `Player.attack`: the player's melee attack with its main hand, as a click does
            // (Paper's PrePlayerAttackEntityEvent first, fired here: the server's would re-enter this call).
            if (Events.listens(io.papermc.paper.event.player.PrePlayerAttackEntityEvent.class)
                    && !ApiEvents.call(
                            new io.papermc.paper.event.player.PrePlayerAttackEntityEvent(player, target, true))) {
                return;
            }
            NativeProps.act(
                    this,
                    org.openbukkit.abi.SoulEntities.entity_action.PLAYER_ATTACK,
                    0,
                    target.getUniqueId(),
                    null,
                    "LivingEntity.attack");
            return;
        }
        if (!(this instanceof org.bukkit.entity.Mob)) {
            // Vanilla's LivingEntity.doHurtTarget of a non-mob (an armour stand) does not attack
            return;
        }
        if (VEntity.attributeQuiet(this, org.bukkit.attribute.Attribute.ATTACK_DAMAGE) == null) {
            // as Vanilla's attribute lookup of a mob without attack damage (a pig, a villager)
            throw new IllegalArgumentException("Can't find attribute minecraft:attack_damage");
        }
        Npcs.attack(this, target);
    }

    // ----- Animations and entity events for the viewers

    @Override
    default void playHurtAnimation(float yaw) {
        VEntityMore.animate(this, ClientApi.Animation.hurt(yaw + 90), true);
    }

    @Override
    default void playPickupItemAnimation(org.bukkit.entity.Item item, int quantity) {
        VEntityMore.animate(this, ClientApi.Animation.pickup(item.getEntityId(), quantity), true);
    }

    @Override
    default void swingMainHand() {
        VEntityMore.animate(this, ClientApi.Animation.swing(true), true);
    }

    @Override
    default void swingOffHand() {
        VEntityMore.animate(this, ClientApi.Animation.swing(false), true);
    }

    @Override
    default void swingHand(EquipmentSlot hand, io.papermc.paper.datacomponent.item.SwingAnimation animation) {
        switch (hand) {
            case HAND -> swingMainHand();
            case OFF_HAND -> swingOffHand();
            default -> throw new IllegalArgumentException("Expected a hand, got " + hand);
        }
    }

    /** Vanilla's entity event of an item breaking in a slot. */
    private static int slotBreak(EquipmentSlot slot) {
        return switch (slot) {
            case HAND -> 47;
            case OFF_HAND -> 48;
            case HEAD -> 49;
            case CHEST -> 50;
            case LEGS -> 51;
            case FEET -> 52;
            case BODY -> 65;
            case SADDLE -> 68;
        };
    }

    @Override
    default void broadcastSlotBreak(EquipmentSlot slot) {
        VEntityMore.animate(this, ClientApi.Animation.event(slotBreak(slot)), true);
    }

    @Override
    default void broadcastSlotBreak(EquipmentSlot slot, Collection<Player> players) {
        VEntityMore.animate(this, ClientApi.Animation.event(slotBreak(slot)), players);
    }

    // ----- Sounds (the type's own sound events, else the generic ones, as Vanilla names them)

    /** The type's sound {@code entity.<type>.<what>}, else {@code entity.generic.<what>}. */
    private Sound typeSound(String what) {
        Sound own = VEntityMore.sound("entity." + getType().getKey().getKey() + "." + what);
        return own != null ? own : VEntityMore.sound("entity.generic." + what);
    }

    @Override
    default Sound getHurtSound() {
        if (getType() == EntityType.ARMOR_STAND) {
            return VEntityMore.sound("entity.armor_stand.hit");
        }
        Sound variant = VEntityMobs.variantSound(this, "hurt_sound");
        return variant != null ? variant : typeSound("hurt");
    }

    /** A player's hurt sound depends on the damage: fire, drowning, sweet berry bushes and freezing have their own. */
    @Override
    default Sound getHurtSound(org.bukkit.damage.DamageSource source) {
        if (this instanceof Player) {
            String type = source.getDamageType().getKey().toString();
            String own = switch (type) {
                case "minecraft:on_fire" -> "entity.player.hurt_on_fire";
                case "minecraft:drown" -> "entity.player.hurt_drown";
                case "minecraft:sweet_berry_bush" -> "entity.player.hurt_sweet_berry_bush";
                case "minecraft:freeze" -> "entity.player.hurt_freeze";
                default -> null;
            };
            if (own != null) {
                return VEntityMore.sound(own);
            }
        }
        return getHurtSound();
    }

    @Override
    default Sound getDeathSound() {
        if (getType() == EntityType.ARMOR_STAND) {
            return VEntityMore.sound("entity.armor_stand.break");
        }
        Sound variant = VEntityMobs.variantSound(this, "death_sound");
        return variant != null ? variant : typeSound("death");
    }

    private String fallGroup() {
        if (this instanceof Player) {
            return "entity.player.";
        }
        return this instanceof org.bukkit.entity.Monster ? "entity.hostile." : "entity.generic.";
    }

    @Override
    default Sound getFallDamageSoundSmall() {
        return getType() == EntityType.ARMOR_STAND
                ? VEntityMore.sound("entity.armor_stand.fall")
                : VEntityMore.sound(fallGroup() + "small_fall");
    }

    @Override
    default Sound getFallDamageSoundBig() {
        return getType() == EntityType.ARMOR_STAND
                ? VEntityMore.sound("entity.armor_stand.fall")
                : VEntityMore.sound(fallGroup() + "big_fall");
    }

    @Override
    default Sound getFallDamageSound(int fallHeight) {
        return fallHeight > 4 ? getFallDamageSoundBig() : getFallDamageSoundSmall();
    }

    @Override
    default Sound getDrinkingSound(ItemStack item) {
        return VEntityMore.sound("entity.generic.drink");
    }

    /** The sound of consuming the item: food's eating sound, else the drinking one (Vanilla's default consumables). */
    @Override
    default Sound getEatingSound(ItemStack item) {
        return VEntityMore.sound(
                item != null && item.getType().isEdible() ? "entity.generic.eat" : "entity.generic.drink");
    }

    /** Vanilla's volumes: slimes by size, ghasts and the dragon loud, the others 1. */
    @Override
    default float getSoundVolume() {
        if (this instanceof org.bukkit.entity.Slime slime) {
            return 0.4f * slime.getSize();
        }
        return getType() == EntityType.GHAST || getType() == EntityType.ENDER_DRAGON ? 5 : 1;
    }

    /** Vanilla's voice pitch: random around 1, around 1.5 for babies. */
    @Override
    // IdentityBinaryExpression: two draws of the random source (Vanilla's triangular spread), not one value twice.
    @SuppressWarnings("IdentityBinaryExpression")
    default float getSoundPitch() {
        var r = java.util.concurrent.ThreadLocalRandom.current();
        boolean baby = this instanceof org.bukkit.entity.Ageable a && !a.isAdult();
        return (r.nextFloat() - r.nextFloat()) * 0.2f + (baby ? 1.5f : 1.0f);
    }
}
