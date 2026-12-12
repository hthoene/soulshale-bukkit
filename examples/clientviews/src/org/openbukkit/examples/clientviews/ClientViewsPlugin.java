// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit.examples.clientviews;

import java.net.URI;
import java.util.List;
import java.util.stream.Collectors;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.EntityEffect;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.ServerLinks;
import org.bukkit.World;
import org.bukkit.WorldBorder;
import org.bukkit.block.Block;
import org.bukkit.block.Sign;
import org.bukkit.block.TileState;
import org.bukkit.block.sign.Side;
import org.bukkit.boss.BarColor;
import org.bukkit.boss.BarFlag;
import org.bukkit.boss.BarStyle;
import org.bukkit.boss.BossBar;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.map.MapCanvas;
import org.bukkit.map.MapRenderer;
import org.bukkit.map.MapView;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.scoreboard.Criteria;
import org.bukkit.scoreboard.DisplaySlot;
import org.bukkit.scoreboard.Objective;
import org.bukkit.scoreboard.Scoreboard;
import org.bukkit.scoreboard.Team;

/**
 * The per-player views plugins use, step by step from the console ({@code cv <step>}): bot b
 * (pt00001) sees a boss bar, a scoreboard of the plugin and a world border of its own, changes of
 * them, and one-shot effects; the scenario test compares what the bots got on both servers.
 */
public final class ClientViewsPlugin extends JavaPlugin {
    private BossBar bar;
    private Scoreboard board;
    private WorldBorder border;

    private static Player player(String name) {
        Player p = Bukkit.getPlayerExact(name);
        if (p == null) {
            throw new IllegalStateException(name + " is not online");
        }
        return p;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length != 1) {
            return false;
        }
        if (args[0].equals("players")) {
            Player b = Bukkit.getPlayerExact("pt00001");
            getLogger()
                    .info("bar players: " + names(bar.getPlayers()) + ", b online: " + (b != null)
                            + (b == null
                                    ? ""
                                    : ", board of b: " + (b.getScoreboard() == board ? "plugin" : "other")
                                            + ", border of b: "
                                            + (b.getWorldBorder() == null
                                                    ? "none"
                                                    : b.getWorldBorder().getSize())));
            return true;
        }
        Player a = player("pt00000");
        Player b = player("pt00001");
        switch (args[0]) {
            case "bar" -> {
                bar = Bukkit.createBossBar("Scenario Bar", BarColor.RED, BarStyle.SOLID);
                bar.setProgress(0.5);
                bar.addPlayer(b);
            }
            case "bar2" -> {
                bar.setProgress(0.25);
                bar.setTitle("Scenario Bar 2");
                bar.setColor(BarColor.BLUE);
                bar.setStyle(BarStyle.SEGMENTED_10);
                bar.addFlag(BarFlag.DARKEN_SKY);
            }
            case "barhide" -> bar.removePlayer(b);
            case "board" -> {
                board = Bukkit.getScoreboardManager().getNewScoreboard();
                Objective side = board.registerNewObjective("side", Criteria.DUMMY, Component.text("Side"));
                side.setDisplaySlot(DisplaySlot.SIDEBAR);
                side.getScore("line1").setScore(3);
                side.getScore("line2").setScore(7);
                Team red = board.registerNewTeam("red");
                red.prefix(Component.text("[R] "));
                red.color(NamedTextColor.RED);
                red.addEntry("pt00001");
                b.setScoreboard(board);
            }
            case "board2" -> {
                Objective side = board.getObjective("side");
                side.displayName(Component.text("Side 2"));
                side.getScore("line1").setScore(5);
                board.resetScores("line2");
                Team red = board.getTeam("red");
                red.suffix(Component.text(" !"));
                red.removeEntry("pt00001");
                board.registerNewTeam("blue").addEntry("pt00000");
                board.registerNewObjective("below", Criteria.DUMMY, Component.text("hp"))
                        .setDisplaySlot(DisplaySlot.BELOW_NAME);
            }
            case "boardmain" -> b.setScoreboard(Bukkit.getScoreboardManager().getMainScoreboard());
            case "border" -> {
                border = Bukkit.createWorldBorder();
                border.setCenter(10, 10);
                border.setSize(50);
                border.setWarningDistance(3);
                border.setWarningTimeTicks(400);
                b.setWorldBorder(border);
            }
            case "border2" -> {
                border.setSize(80);
                border.setCenter(-20, 5);
            }
            case "bordernull" -> b.setWorldBorder(null);
            // Who sees whom (Entity.getTrackedBy): the one-shot effects reach the other player
            // only through it.
            case "tracked" ->
                getLogger()
                        .info("tracked: a by " + names(List.copyOf(a.getTrackedBy())) + ", b by "
                                + names(List.copyOf(b.getTrackedBy())));
            case "shots" -> shots(a, b);
            case "swing" -> a.swingMainHand();
            default -> {
                return false;
            }
        }
        return true;
    }

    private static String names(List<Player> players) {
        return players.stream().map(Player::getName).sorted().collect(Collectors.joining(",", "[", "]"));
    }

    /** One-shot effects for b (and a swing of a that b sees). */
    private void shots(Player a, Player b) {
        World world = b.getWorld();
        b.sendBlockDamage(new Location(world, 1, 199, 1), 0.5f);
        b.sendExperienceChange(0.5f, 3);
        b.sendHealthUpdate(10, 15, 2.5f);
        b.sendHurtAnimation(90);
        a.playEffect(EntityEffect.TOTEM_RESURRECT);
        b.playEffect(new Location(world, 2, 200, 2), org.bukkit.Effect.CLICK1, 0);
        b.clearTitle();
        b.showElderGuardian(true);
        b.lookAt(5, 200, 5, io.papermc.paper.entity.LookAnchor.EYES);
        b.sendOpLevel((byte) 2);
        b.sendPotionEffectChange(a, new PotionEffect(PotionEffectType.SPEED, 100, 1));
        b.sendPotionEffectChangeRemove(a, PotionEffectType.SPEED);
        Block block = world.getBlockAt(6, 200, -2);
        block.setType(Material.OAK_SIGN);
        Sign sign = (Sign) block.getState();
        sign.getSide(Side.FRONT).line(0, Component.text("Scenario"));
        b.sendBlockUpdate(block.getLocation(), (TileState) sign);
        MapView map = Bukkit.createMap(world);
        map.getRenderers().forEach(map::removeRenderer);
        map.addRenderer(new MapRenderer() {
            @Override
            public void render(MapView view, MapCanvas canvas, Player player) {
                canvas.setPixelColor(1, 1, java.awt.Color.RED);
                canvas.setPixelColor(5, 3, java.awt.Color.BLUE);
            }
        });
        b.sendMap(map);
        b.storeCookie(new NamespacedKey("scenario", "cookie"), new byte[] {1, 2, 3});
        ServerLinks links = Bukkit.getServer().getServerLinks().copy();
        links.addLink(ServerLinks.Type.WEBSITE, URI.create("https://example.org/scenario"));
        b.sendLinks(links);
        b.addCustomChatCompletions(List.of("scenario"));
        a.unlistPlayer(b);
        Item item = world.dropItem(b.getLocation(), new ItemStack(Material.STICK));
        b.playPickupItemAnimation(item, 1);
        item.remove();
    }
}
