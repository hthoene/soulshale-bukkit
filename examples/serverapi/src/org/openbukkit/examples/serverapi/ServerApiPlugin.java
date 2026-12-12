// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit.examples.serverapi;

import com.destroystokyo.paper.event.server.AsyncTabCompleteEvent;
import com.destroystokyo.paper.event.server.PaperServerListPingEvent;
import com.destroystokyo.paper.event.server.ServerTickEndEvent;
import com.destroystokyo.paper.event.server.ServerTickStartEvent;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import net.kyori.adventure.chat.ChatType;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.block.Chest;
import org.bukkit.block.structure.Mirror;
import org.bukkit.block.structure.StructureRotation;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerHarvestBlockEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.structure.Structure;
import org.bukkit.structure.StructureManager;
import org.bukkit.util.BlockVector;

/**
 * Server calls plugins use, step by step from the console ({@code sa <step>}): structure
 * templates copied from the world, saved, loaded and placed rotated (with a chest's contents),
 * Vanilla's own templates, chat of chat types, and what the server list ping, tab completion,
 * berry harvest and tick events delivered; the scenario test compares the results on both servers.
 */
public final class ServerApiPlugin extends JavaPlugin implements Listener {
    private static final NamespacedKey KEY = new NamespacedKey("scenario", "house");
    private final AtomicInteger tickStarts = new AtomicInteger();
    private final AtomicInteger tickEnds = new AtomicInteger();
    private final List<String> seen = new ArrayList<>();

    @Override
    public void onEnable() {
        getServer().getPluginManager().registerEvents(this, this);
    }

    @EventHandler
    public void ping(PaperServerListPingEvent e) {
        e.motd(Component.text("Scenario MOTD"));
        e.setMaxPlayers(42);
        e.getListedPlayers().clear();
        e.getListedPlayers()
                .add(new PaperServerListPingEvent.ListedPlayerInfo(
                        "scenario", UUID.fromString("00000000-0000-0000-0000-00000000abcd")));
    }

    @EventHandler
    public void tab(AsyncTabCompleteEvent e) {
        String buffer = e.getBuffer();
        if (buffer.startsWith("/time ")) {
            e.completions(List.of(
                    AsyncTabCompleteEvent.Completion.completion("scenario", Component.text("from the plugin")),
                    AsyncTabCompleteEvent.Completion.completion("set")));
            e.setHandled(true);
        } else if (buffer.startsWith("/weather ")) {
            e.setCancelled(true);
        }
        synchronized (seen) {
            seen.add("tab " + buffer + " async=" + e.isAsynchronous());
        }
    }

    @EventHandler
    public void harvest(PlayerHarvestBlockEvent e) {
        List<String> items = new ArrayList<>();
        for (ItemStack i : e.getItemsHarvested()) {
            items.add(i.getType().getKey() + "x" + i.getAmount());
        }
        synchronized (seen) {
            seen.add("harvest " + e.getHarvestedBlock().getType().getKey() + " " + e.getHand() + " " + items);
        }
    }

    @EventHandler
    public void tickStart(ServerTickStartEvent e) {
        tickStarts.incrementAndGet();
    }

    @EventHandler
    public void tickEnd(ServerTickEndEvent e) {
        tickEnds.incrementAndGet();
    }

    private static Player player(String name) {
        Player p = Bukkit.getPlayerExact(name);
        if (p == null) {
            throw new IllegalStateException(name + " is not online");
        }
        return p;
    }

    private String chest(World w, int x, int y, int z) {
        return w.getBlockAt(x, y, z).getState() instanceof Chest c
                ? String.valueOf(c.getBlockInventory().all(Material.DIAMOND).values().stream()
                        .mapToInt(ItemStack::getAmount)
                        .sum())
                : "no chest";
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length != 1) {
            return false;
        }
        World w = Bukkit.getWorlds().get(0);
        StructureManager structures = Bukkit.getStructureManager();
        File file = new File(getDataFolder(), "house.nbt");
        try {
            switch (args[0]) {
                case "build" -> {
                    for (int x = 0; x < 3; x++) {
                        for (int z = -3; z < 0; z++) {
                            w.getBlockAt(x, 205, z).setType(Material.STONE_BRICKS);
                        }
                    }
                    w.getBlockAt(0, 206, -3).setBlockData(Bukkit.createBlockData("minecraft:oak_stairs[facing=east]"));
                    w.getBlockAt(2, 206, -1)
                            .setBlockData(Bukkit.createBlockData("minecraft:lever[face=floor,facing=north]"));
                    w.getBlockAt(1, 206, -2).setType(Material.CHEST);
                    if (w.getBlockAt(1, 206, -2).getState() instanceof Chest c) {
                        c.getBlockInventory().addItem(new ItemStack(Material.DIAMOND, 3));
                    }
                    getLogger().info("built");
                }
                case "capture" -> {
                    Structure s = structures.createStructure();
                    s.fill(new Location(w, 0, 205, -3), new BlockVector(3, 3, 3), false);
                    getDataFolder().mkdirs();
                    structures.saveStructure(file, s);
                    structures.registerStructure(KEY, s);
                    getLogger()
                            .info("captured size " + s.getSize() + ", palettes " + s.getPaletteCount()
                                    + ", blocks " + s.getPalettes().get(0).getBlockCount() + ", entities "
                                    + s.getEntityCount());
                }
                case "place" -> {
                    Structure s = structures.loadStructure(file);
                    s.place(
                            new Location(w, 10, 205, -3),
                            false,
                            StructureRotation.CLOCKWISE_90,
                            Mirror.NONE,
                            0,
                            1.0F,
                            new Random(1));
                    Structure registered = structures.getStructure(KEY);
                    registered.place(
                            new Location(w, 0, 205, 10),
                            false,
                            StructureRotation.NONE,
                            Mirror.LEFT_RIGHT,
                            0,
                            1.0F,
                            new Random(1));
                    getLogger()
                            .info("placed: source chest " + chest(w, 1, 206, -2) + ", rotated chest "
                                    + chest(w, 9, 206, -2) + " "
                                    + w.getBlockAt(10, 206, -3).getBlockData().getAsString()
                                    + ", mirrored chest " + chest(w, 1, 206, 9) + " "
                                    + w.getBlockAt(0, 206, 10).getBlockData().getAsString());
                }
                case "vanilla" -> {
                    Structure igloo = structures.loadStructure(NamespacedKey.minecraft("igloo/top"));
                    getLogger()
                            .info("igloo/top: "
                                    + (igloo == null
                                            ? "none"
                                            : "size " + igloo.getSize() + ", blocks "
                                                    + igloo.getPalettes().get(0).getBlockCount()));
                    if (igloo != null) {
                        igloo.place(
                                new Location(w, 20, 205, 10),
                                false,
                                StructureRotation.NONE,
                                Mirror.NONE,
                                0,
                                1.0F,
                                new Random(1));
                    }
                }
                case "forget" -> {
                    Structure removed = structures.unregisterStructure(KEY);
                    getLogger().info("unregistered " + (removed != null) + ", now " + structures.getStructure(KEY));
                }
                case "chat" -> {
                    Player a = player("pt00000");
                    a.sendMessage(
                            Component.text("said by the server"), ChatType.SAY_COMMAND.bind(Component.text("Server")));
                    a.sendMessage(
                            Component.text("whispered"),
                            ChatType.MSG_COMMAND_INCOMING.bind(Component.text("Sender"), Component.text("pt00000")));
                    getLogger().info("chat sent");
                }
                case "berries" -> {
                    w.getBlockAt(1, 199, 2).setType(Material.GRASS_BLOCK);
                    w.getBlockAt(1, 200, 2).setBlockData(Bukkit.createBlockData("minecraft:sweet_berry_bush[age=3]"));
                    player("pt00000").getInventory().setItemInMainHand(null);
                    getLogger().info("bush planted");
                }
                case "seen" -> {
                    synchronized (seen) {
                        getLogger().info("seen: " + seen);
                        seen.clear();
                    }
                    getLogger().info("ticks seen: " + (tickStarts.get() > 0) + " " + (tickEnds.get() > 0));
                }
                default -> {
                    return false;
                }
            }
        } catch (IOException e) {
            getLogger().warning(args[0] + " failed: " + e);
        }
        return true;
    }
}
