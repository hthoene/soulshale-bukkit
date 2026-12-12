// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import net.kyori.adventure.text.Component;
import org.bukkit.entity.HumanEntity;
import org.bukkit.inventory.InventoryView;
import org.bukkit.inventory.Merchant;
import org.bukkit.inventory.MerchantRecipe;
import org.openbukkit.abi.SoulInventories;
import org.openbukkit.jvm.Native;

/**
 * A plugin's merchant ({@code Server.createMerchant}): its offers live here; while a player
 * trades with it, the server's merchant menu runs the trades over a copy and counts their uses,
 * which flow back into these offers when they are read.
 */
final class VMerchant implements Merchant {
    final Component title;
    private final List<MerchantRecipe> recipes = new ArrayList<>();
    /** The player trading now, null for none. */
    volatile VPlayer trader;

    VMerchant(Component title) {
        this.title = title;
    }

    /** A merchant menu view for a plugin's merchant (a new one without); villagers trade only through the game. */
    static InventoryView view(VPlayer player, Merchant merchant, Component title) {
        if (merchant != null && !(merchant instanceof VMerchant)) {
            throw new UnsupportedOperationException(
                    "Open Bukkit Layer: opening the trades of a villager or wandering trader for a player");
        }
        VMerchant m = merchant != null ? (VMerchant) merchant : new VMerchant(title);
        VMenuInventory inv = VMenuInventory.create(player, "minecraft:merchant");
        inv.merchant = m;
        // Without a title, a plugin's merchant is named as a villager (as on Paper).
        Component t =
                title != null ? title : m.title != null ? m.title : Component.translatable("entity.minecraft.villager");
        InventoryView view = VInventoryView.create(player, inv, t);
        if (view instanceof VMenuViews.Merchants v) {
            v.merchant = m;
        }
        return view;
    }

    /** The offers as the server's merchant menu takes them. */
    synchronized String offersSnbt() {
        StringBuilder b = new StringBuilder("[");
        for (MerchantRecipe r : recipes) {
            String one = TradeEvents.snbt(r);
            if (!one.isEmpty()) {
                if (b.length() > 1) {
                    b.append(',');
                }
                b.append(one);
            }
        }
        return b.append(']').toString();
    }

    /** Takes the uses the trading player's menu counted. */
    synchronized void refresh() {
        VPlayer p = trader;
        if (p == null || !(p.openView != null && p.openView.top instanceof VMenuInventory m && m.merchant == this)) {
            return;
        }
        int[] counted = NativeBatch.offerUses(NativeBatch.Holder.menu(p.getUniqueId()));
        if (counted != null) {
            for (int i = 0; i < Math.min(counted.length, recipes.size()); i++) {
                recipes.get(i).setUses(counted[i]);
            }
            return;
        }
        String text = Native.readString(buf ->
                SoulInventories.menu_offers(Ctx.current(), Native.scratch().uuid(p.getUniqueId()), buf));
        if (text == null || text.isEmpty()) {
            return;
        }
        if (Snbt.compound("{o:" + text + "}").get("o") instanceof List<?> offers) {
            for (int i = 0; i < Math.min(offers.size(), recipes.size()); i++) {
                if (offers.get(i) instanceof Map<?, ?> o && o.get("uses") instanceof Number uses) {
                    recipes.get(i).setUses(uses.intValue());
                }
            }
        }
    }

    @Override
    public synchronized List<MerchantRecipe> getRecipes() {
        refresh();
        return List.copyOf(recipes);
    }

    @Override
    public synchronized void setRecipes(List<MerchantRecipe> recipes) {
        this.recipes.clear();
        this.recipes.addAll(recipes);
    }

    @Override
    public synchronized MerchantRecipe getRecipe(int i) {
        refresh();
        return recipes.get(i);
    }

    @Override
    public synchronized void setRecipe(int i, MerchantRecipe recipe) {
        recipes.set(i, recipe);
    }

    @Override
    public synchronized int getRecipeCount() {
        return recipes.size();
    }

    @Override
    public boolean isTrading() {
        return getTrader() != null;
    }

    @Override
    public HumanEntity getTrader() {
        VPlayer p = trader;
        return p != null
                        && p.isOnline()
                        && p.openView != null
                        && p.openView.top instanceof VMenuInventory m
                        && m.merchant == this
                ? p
                : null;
    }
}
