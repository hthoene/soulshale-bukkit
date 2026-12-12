// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_BYTE;
import static java.lang.foreign.ValueLayout.JAVA_DOUBLE;
import static java.lang.foreign.ValueLayout.JAVA_FLOAT;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

import java.lang.foreign.MemorySegment;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.bukkit.World;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.MerchantRecipe;
import org.openbukkit.abi.SoulBlocks;
import org.openbukkit.abi.SoulCore;
import org.openbukkit.abi.SoulInventories;
import org.openbukkit.abi.SoulPlayers;
import org.openbukkit.abi.SoulWorlds;
import org.openbukkit.jvm.Native;

/**
 * The host calls that read or write many values at once: the slots and offers of any holder
 * (inventories 1.6), a chunk's height map and block entity data as binary NBT (blocks 1.10),
 * particles and sounds for a world's players (worlds 1.17) and the players the server knows
 * (players 1.15). Each answers null, false or a failed status when the server lacks the call or
 * refuses it, so that the caller takes its older path.
 */
final class NativeBatch {
    private NativeBatch() {}

    /** Which of the interface versions the server has (asked once). */
    private static final class Has {
        static final boolean HOLDERS = on(SoulInventories.NAME, SoulInventories.MAJOR, 6);
        static final boolean BLOCKS = on(SoulBlocks.NAME, SoulBlocks.MAJOR, 10);
        static final boolean WORLDS = on(SoulWorlds.NAME, SoulWorlds.MAJOR, 17);
        static final boolean PLAYERS = on(SoulPlayers.NAME, SoulPlayers.MAJOR, 15);

        private static boolean on(String name, int major, int minor) {
            return !Native.table(name, major, minor).equals(MemorySegment.NULL);
        }
    }

    /** The status of a call the server does not have. */
    static final int MISSING = SoulCore.status.UNSUPPORTED;

    // ----- Holders

    /** Which slots a holder record names. */
    record Holder(int kind, UUID entity, World world, int x, int y, int z) {
        /** The slots of the block entity at a position alone (one half of a double chest). */
        static Holder blockEntity(World world, int x, int y, int z) {
            return new Holder(SoulInventories.holder.BLOCK_ENTITY, null, world, x, y, z);
        }

        /** An entity's slots or offers (a player's inventory, a minecart's items, a villager's offers). */
        static Holder entity(UUID entity) {
            return new Holder(SoulInventories.holder.ENTITY, entity, null, 0, 0, 0);
        }

        /** The menu a player has open. */
        static Holder menu(UUID player) {
            return new Holder(SoulInventories.holder.MENU, player, null, 0, 0, 0);
        }

        MemorySegment record(Native.Scratch s) {
            MemorySegment rec = s.alloc(SoulInventories.Holder.SIZE);
            rec.fill((byte) 0);
            rec.set(JAVA_INT, SoulInventories.Holder.size, (int) SoulInventories.Holder.SIZE);
            rec.set(JAVA_INT, SoulInventories.Holder.kind, kind);
            if (entity != null) {
                rec.asSlice(SoulInventories.Holder.entity, SoulCore.Uuid.SIZE).copyFrom(s.uuid(entity));
            }
            if (world != null) {
                rec.asSlice(SoulInventories.Holder.pos, SoulCore.BlockPos.SIZE).copyFrom(s.pos(x, y, z));
                rec.asSlice(SoulInventories.Holder.world, SoulCore.WorldHandle.SIZE)
                        .copyFrom(s.world(Api.handle(((VWorld) world).id)));
            }
            return rec;
        }
    }

    /** The SNBT of slots {@code 0..count} of a holder ({@code ""} for an empty slot); null when the server refused. */
    static String[] slots(Holder holder, int count) {
        if (!Has.HOLDERS) {
            return null;
        }
        var s = Native.scratch();
        MemorySegment data = s.alloc(8L * Math.max(count, 1));
        data.fill((byte) 0);
        int status = SoulInventories.slots(Ctx.current(), holder.record(s), 0, s.items(data, count));
        if (status != SoulCore.status.OK) {
            return null;
        }
        // The scratch memory is reused by the next call: the handles first.
        long[] handles = data.asSlice(0, 8L * count).toArray(JAVA_LONG);
        String[] out = new String[count];
        for (int i = 0; i < count; i++) {
            out[i] = Api.take(handles[i]);
        }
        return out;
    }

    /**
     * Writes slots {@code first..} of a holder as hoppers do (the block's comparator output and
     * its saving follow); the server's status, {@link #MISSING} without the call.
     */
    static int setSlots(Holder holder, int first, ItemStack[] stacks) {
        if (!Has.HOLDERS) {
            return MISSING;
        }
        long[] handles = new long[stacks.length];
        try {
            for (int i = 0; i < stacks.length; i++) {
                handles[i] = handle(stacks[i]);
            }
            var s = Native.scratch();
            MemorySegment data = s.alloc(8L * Math.max(handles.length, 1));
            MemorySegment.copy(handles, 0, data, JAVA_LONG, 0, handles.length);
            return SoulInventories.set_slots(Ctx.current(), holder.record(s), first, s.items(data, handles.length));
        } finally {
            for (long h : handles) {
                Api.release(h);
            }
        }
    }

    /** A new stack handle of a Bukkit stack (the empty stack for null or air). */
    private static long handle(ItemStack item) {
        return item == null || item.isEmpty() ? SoulCore.item_stack.EMPTY : Api.stack(VItemStack.snbt(item));
    }

    /** An offer as the host pushes it: the stack handles are the layer's until it releases them. */
    private record Offer(
            long buy,
            long buyB,
            long sell,
            int uses,
            int maxUses,
            int xp,
            float priceMultiplier,
            int demand,
            int specialPrice,
            boolean rewardExp) {}

    private static List<Offer> offerRecords(Holder holder) {
        if (!Has.HOLDERS) {
            return null;
        }
        List<Offer> out = new ArrayList<>();
        // The holder before the list sink, which comes after it in the scratch memory.
        MemorySegment rec = holder.record(Native.scratch());
        int status = Native.forEach(
                sink -> SoulInventories.offers(Ctx.current(), rec, sink),
                o -> out.add(new Offer(
                        o.get(JAVA_LONG, SoulInventories.MerchantOffer.buy),
                        o.get(JAVA_LONG, SoulInventories.MerchantOffer.buy_b),
                        o.get(JAVA_LONG, SoulInventories.MerchantOffer.sell),
                        o.get(JAVA_INT, SoulInventories.MerchantOffer.uses),
                        o.get(JAVA_INT, SoulInventories.MerchantOffer.max_uses),
                        o.get(JAVA_INT, SoulInventories.MerchantOffer.xp),
                        o.get(JAVA_FLOAT, SoulInventories.MerchantOffer.price_multiplier),
                        o.get(JAVA_INT, SoulInventories.MerchantOffer.demand),
                        o.get(JAVA_INT, SoulInventories.MerchantOffer.special_price),
                        o.get(JAVA_INT, SoulInventories.MerchantOffer.reward_exp) != 0)));
        if (status != SoulCore.status.OK) {
            out.forEach(NativeBatch::release);
            return null;
        }
        return out;
    }

    private static void release(Offer o) {
        Api.release(o.buy);
        Api.release(o.buyB);
        Api.release(o.sell);
    }

    /** The offers of a merchant (a villager, a wandering trader, an open merchant menu); null when the server refused. */
    static List<MerchantRecipe> offers(Holder holder) {
        List<Offer> records = offerRecords(holder);
        if (records == null) {
            return null;
        }
        List<MerchantRecipe> out = new ArrayList<>(records.size());
        for (Offer o : records) {
            MerchantRecipe r = new MerchantRecipe(
                    VItemStack.fromSnbt(Api.take(o.sell)),
                    o.uses,
                    o.maxUses,
                    o.rewardExp,
                    o.xp,
                    o.priceMultiplier,
                    o.demand,
                    o.specialPrice);
            List<ItemStack> ingredients = new ArrayList<>(2);
            ingredients.add(VItemStack.fromSnbt(Api.take(o.buy)));
            String second = Api.take(o.buyB);
            if (!second.isEmpty()) {
                ingredients.add(VItemStack.fromSnbt(second));
            }
            r.setIngredients(ingredients);
            out.add(r);
        }
        return out;
    }

    /** The uses of each offer of a merchant; null when the server refused. */
    static int[] offerUses(Holder holder) {
        List<Offer> records = offerRecords(holder);
        if (records == null) {
            return null;
        }
        int[] out = new int[records.size()];
        for (int i = 0; i < out.length; i++) {
            out[i] = records.get(i).uses;
            release(records.get(i));
        }
        return out;
    }

    /**
     * Replaces a merchant's offers (a trading player's menu shows the new ones at once, its
     * result slot empties); the server's status, {@link #MISSING} without the call.
     */
    static int setOffers(Holder holder, List<MerchantRecipe> recipes) {
        if (!Has.HOLDERS) {
            return MISSING;
        }
        long[] handles = new long[recipes.size() * 3];
        try {
            int[][] values = new int[recipes.size()][];
            for (int i = 0; i < recipes.size(); i++) {
                MerchantRecipe r = recipes.get(i);
                List<ItemStack> ingredients = r.getIngredients();
                if (ingredients.isEmpty()
                        || ingredients.getFirst() == null
                        || ingredients.getFirst().isEmpty()) {
                    throw new IllegalArgumentException("A merchant recipe needs an ingredient");
                }
                handles[3 * i] = handle(ingredients.getFirst());
                handles[3 * i + 1] = ingredients.size() > 1 ? handle(ingredients.get(1)) : SoulCore.item_stack.EMPTY;
                handles[3 * i + 2] = handle(r.getResult());
                values[i] = new int[] {
                    r.getUses(), r.getMaxUses(), r.getVillagerExperience(), r.getDemand(), r.getSpecialPrice()
                };
            }
            var s = Native.scratch();
            long size = SoulInventories.MerchantOffer.SIZE;
            MemorySegment data = s.alloc(size * Math.max(recipes.size(), 1));
            data.fill((byte) 0);
            for (int i = 0; i < recipes.size(); i++) {
                MemorySegment o = data.asSlice(size * i, size);
                o.set(JAVA_INT, SoulInventories.MerchantOffer.size, (int) size);
                o.set(JAVA_LONG, SoulInventories.MerchantOffer.buy, handles[3 * i]);
                o.set(JAVA_LONG, SoulInventories.MerchantOffer.buy_b, handles[3 * i + 1]);
                o.set(JAVA_LONG, SoulInventories.MerchantOffer.sell, handles[3 * i + 2]);
                o.set(JAVA_INT, SoulInventories.MerchantOffer.uses, values[i][0]);
                o.set(JAVA_INT, SoulInventories.MerchantOffer.max_uses, values[i][1]);
                o.set(JAVA_INT, SoulInventories.MerchantOffer.xp, values[i][2]);
                o.set(
                        JAVA_FLOAT,
                        SoulInventories.MerchantOffer.price_multiplier,
                        recipes.get(i).getPriceMultiplier());
                o.set(JAVA_INT, SoulInventories.MerchantOffer.demand, values[i][3]);
                o.set(JAVA_INT, SoulInventories.MerchantOffer.special_price, values[i][4]);
                o.set(
                        JAVA_INT,
                        SoulInventories.MerchantOffer.reward_exp,
                        recipes.get(i).hasExperienceReward() ? 1 : 0);
            }
            return SoulInventories.set_offers(Ctx.current(), holder.record(s), s.items(data, recipes.size()));
        } finally {
            for (long h : handles) {
                Api.release(h);
            }
        }
    }

    // ----- Blocks

    /** Which height map {@code heights} reads. */
    static final int MOTION_BLOCKING = SoulBlocks.heightmap.MOTION_BLOCKING;

    /**
     * The height map {@code map} of the chunk holding column x/z at that column: the Y above its
     * highest block, loading the chunk as block reads do; {@link Integer#MIN_VALUE} when the
     * server has no such call or refused (a chunk that cannot load, another world's thread).
     */
    static int height(World world, int x, int z, int map) {
        if (!Has.BLOCKS) {
            return Integer.MIN_VALUE;
        }
        int[] out = new int[1];
        int status = heights(world, x, z, map, out);
        if (status == SoulCore.status.NOT_LOADED && NativeAccess.loadChunk(((VWorld) world).id, x >> 4, z >> 4)) {
            status = heights(world, x, z, map, out);
        }
        return status == SoulCore.status.OK ? out[0] : Integer.MIN_VALUE;
    }

    private static int heights(World world, int x, int z, int map, int[] out) {
        var s = Native.scratch();
        MemorySegment data = s.alloc(4 * 256);
        int status = SoulBlocks.heights(
                Ctx.current(), s.world(Api.handle(((VWorld) world).id)), x >> 4, z >> 4, map, s.items(data, 256));
        out[0] = data.getAtIndex(JAVA_INT, (x & 15) + (z & 15) * 16);
        return status;
    }

    /** The block entity's data at a position from binary NBT; null when the server has no such call. */
    static Map<String, Object> blockEntity(World world, int x, int y, int z) {
        if (!Has.BLOCKS) {
            return null;
        }
        var s = Native.scratch();
        MemorySegment sink = Native.sink(s);
        int status = SoulBlocks.entity_nbt_bytes(
                Ctx.current(), s.world(Api.handle(((VWorld) world).id)), s.pos(x, y, z), sink);
        return status == SoulCore.status.OK ? BinaryNbt.read(Native.sunkBytes()) : new LinkedHashMap<>();
    }

    /**
     * Merges data into the block entity at a position as binary NBT; the server's status,
     * {@link #MISSING} without the call or for a value binary NBT has no form for.
     */
    static int mergeBlockEntity(World world, int x, int y, int z, Map<String, Object> data) {
        if (!Has.BLOCKS) {
            return MISSING;
        }
        byte[] bytes;
        try {
            bytes = BinaryNbt.write(data);
        } catch (IllegalArgumentException e) {
            return MISSING;
        }
        var s = Native.scratch();
        MemorySegment raw = s.alloc(Math.max(1, bytes.length));
        MemorySegment.copy(bytes, 0, raw, JAVA_BYTE, 0, bytes.length);
        MemorySegment rec = s.alloc(SoulCore.Bytes.SIZE);
        rec.set(ADDRESS, SoulCore.Bytes.ptr, raw);
        rec.set(JAVA_LONG, SoulCore.Bytes.len, bytes.length);
        return SoulBlocks.merge_entity_nbt_bytes(
                Ctx.current(), s.world(Api.handle(((VWorld) world).id)), s.pos(x, y, z), rec);
    }

    // ----- Worlds

    private static MemorySegment broadcast(Native.Scratch s) {
        MemorySegment to = s.alloc(SoulWorlds.Broadcast.SIZE);
        to.fill((byte) 0);
        to.set(JAVA_INT, SoulWorlds.Broadcast.size, (int) SoulWorlds.Broadcast.SIZE);
        // range 0: Vanilla's; except nil: nobody left out
        to.set(JAVA_DOUBLE, SoulWorlds.Broadcast.range, 0);
        return to;
    }

    /** Shows particles ({@code SoulPlayers.ParticleSpec}) to a world's players in Vanilla's range; false without the call. */
    static boolean particles(World world, MemorySegment spec) {
        if (!Has.WORLDS) {
            return false;
        }
        // after the spec in the scratch memory
        var s = Native.scratchKept();
        return SoulWorlds.particles(Native.plugin, s.world(Api.handle(((VWorld) world).id)), spec, broadcast(s))
                == SoulCore.status.OK;
    }

    /** Plays a sound ({@code SoulPlayers.SoundSpec}) to a world's players in Vanilla's range; false without the call. */
    static boolean sound(World world, MemorySegment spec) {
        if (!Has.WORLDS) {
            return false;
        }
        var s = Native.scratchKept();
        return SoulWorlds.play_sound(Native.plugin, s.world(Api.handle(((VWorld) world).id)), spec, broadcast(s))
                == SoulCore.status.OK;
    }

    // ----- Players

    /** Every player the server knows (who played here), with the last known name or null; null without the call. */
    static Map<UUID, String> known() {
        if (!Has.PLAYERS) {
            return null;
        }
        Map<UUID, String> out = new LinkedHashMap<>();
        int status = Native.forEach(sink -> SoulPlayers.known(Native.plugin, sink), p -> {
            String name = Native.string(p.asSlice(SoulPlayers.KnownPlayer.name, SoulCore.Str.SIZE));
            out.put(
                    Native.uuid(p.asSlice(SoulPlayers.KnownPlayer.player, SoulCore.Uuid.SIZE)),
                    name.isEmpty() ? null : name);
        });
        return status == SoulCore.status.OK ? out : null;
    }
}
