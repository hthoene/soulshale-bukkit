// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.util.List;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import org.bukkit.Location;

/**
 * #1134: the client views of {@code soulshale.client}. Without a server the interface is absent:
 * the Bukkit methods keep Vanilla's packets, and every call of {@link ClientApi} builds its records
 * and reaches its function of the interface's table (which refuses here, as a server without it).
 */
final class SelfTest1134 {
    private SelfTest1134() {}

    private static void check(boolean ok, String what) {
        if (!ok) {
            throw new AssertionError(what);
        }
        System.out.println("ok: " + what);
    }

    /** Whether a call got to the interface's table: without the interface it throws there. */
    private static boolean reaches(Runnable call) {
        try {
            call.run();
            return false;
        } catch (UnsupportedOperationException e) {
            return e.getMessage() != null && e.getMessage().contains("does not support this call");
        }
    }

    static void run(VWorld world) {
        check(!ClientApi.on(), "without a server no soulshale.client: the layer writes the packets");
        var bar = new VBossBars.PluginBar("x", org.bukkit.boss.BarColor.RED, org.bukkit.boss.BarStyle.SOLID);
        bar.setProgress(0.5);
        check(bar.getProgress() == 0.5, "a boss bar without soulshale.client keeps its state");
        var board = new VPluginScoreboard();
        check(board.handle == 0, "a plugin scoreboard without soulshale.client has no host board");
        board.registerNewObjective("o", org.bukkit.scoreboard.Criteria.DUMMY, Component.text("O"))
                .getScore("a")
                .setScore(3);
        check(board.getObjective("o").getScore("a").getScore() == 3, "its scores stay in the layer");

        UUID p = UUID.randomUUID();
        Location at = new Location(world, 1, 64, 2);
        var look = new VBossBars.Look(Component.text("bar"), 0.5f, 2, 1, 3);
        var format = VPluginScoreboard.format(null);
        var team = new ClientApi.Team(
                "t",
                Component.text("T"),
                Component.empty(),
                Component.empty(),
                "red",
                true,
                false,
                "always",
                "never",
                "pushOwnTeam");
        Object[][] calls = {
            {"bar_create", (Runnable) () -> ClientApi.barCreate(new Object(), look)},
            {"bar_set", (Runnable) () -> ClientApi.barSet(1, look)},
            {"bar_show", (Runnable) () -> ClientApi.barShow(1, List.of(p), true)},
            {"board_create", (Runnable) () -> ClientApi.boardCreate(new Object())},
            {"board_objective", (Runnable) () -> ClientApi.boardObjective(1, "o", Component.text("O"), true, format)},
            {"board_objective_remove", (Runnable) () -> ClientApi.boardObjectiveRemove(1, "o")},
            {"board_display", (Runnable) () -> ClientApi.boardDisplay(1, 1, "o")},
            {"board_score", (Runnable) () -> ClientApi.boardScore(1, "o", "a", 3, null, format)},
            {"board_score_reset", (Runnable) () -> ClientApi.boardScoreReset(1, "", "a")},
            {"board_team", (Runnable) () -> ClientApi.boardTeam(1, team)},
            {"board_team_remove", (Runnable) () -> ClientApi.boardTeamRemove(1, "t")},
            {"board_team_members", (Runnable) () -> ClientApi.boardTeamMembers(1, "t", List.of("a"), true)},
            {"board_show", (Runnable) () -> ClientApi.boardShow(p, 1)},
            {"set_border", (Runnable) () -> ClientApi.setBorder(p, new double[] {0, 0, 10, 20}, 100, 5, 15)},
            {"set_border null", (Runnable) () -> ClientApi.setBorder(p, null, 0, 0, 0)},
            {"block_damage", (Runnable) () -> ClientApi.blockDamage(p, at, 7, 3)},
            {"level_event", (Runnable) () -> ClientApi.levelEvent(at, 1000, 0, List.of(p))},
            {"show_health", (Runnable) () -> ClientApi.showHealth(p, 10, 20, 5)},
            {"show_experience", (Runnable) () -> ClientApi.showExperience(p, 0.5f, 3, 30)},
            {"clear_title", (Runnable) () -> ClientApi.clearTitle(p, true)},
            {"show_screen", (Runnable) () -> ClientApi.showScreen(p, 0)},
            {"look_at", (Runnable) () -> ClientApi.lookAt(p, 1, 1, 2, 3, 7, 0)},
            {"show_op_level", (Runnable) () -> ClientApi.showOpLevel(p, 4)},
            {"map_update", (Runnable) () -> ClientApi.mapColors(p, 0, 0, false, 0, 0, 2, 1, new byte[] {4, 5})},
            {"store_cookie", (Runnable) () -> ClientApi.storeCookie(p, "test:c", new byte[] {1})},
            {
                "server_links",
                (Runnable) () -> ClientApi.serverLinks(p, List.of(new ClientApi.Link(0, null, "https://example.org")))
            },
            {"chat_completions", (Runnable) () -> ClientApi.chatCompletions(p, 0, List.of("a"))},
            {"tab_listed", (Runnable) () -> ClientApi.tabListed(p, UUID.randomUUID(), false)},
        };
        for (Object[] call : calls) {
            check(reaches((Runnable) call[1]), "soulshale.client " + call[0] + " is wired");
        }
        // The key lookups of effects and block entity types need a server before the call.
        check(
                reaches(() -> ClientApi.showEffect(p, 7, "minecraft:speed", 1, 20, 0))
                        && reaches(() -> ClientApi.hideEffect(p, 7, "minecraft:speed"))
                        && reaches(() -> ClientApi.showBlockEntity(p, at, "minecraft:sign", new byte[] {10, 0, 0, 0})),
                "soulshale.client show_effect, hide_effect and show_block_entity are wired");
        ClientApi.animate(7, ClientApi.Animation.swing(true), List.of());
        check(
                reaches(() -> ClientApi.animate(7, ClientApi.Animation.hurt(90), List.of(p))),
                "animate without soulshale.client falls back to Vanilla's packet (network interface reached)");
    }
}
