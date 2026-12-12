// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.JAVA_DOUBLE;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

import com.destroystokyo.paper.event.server.ServerTickEndEvent;
import com.destroystokyo.paper.event.server.ServerTickStartEvent;
import java.lang.foreign.MemorySegment;
import org.bukkit.Bukkit;
import org.openbukkit.abi.SoulServer;

/**
 * Paper's {@link ServerTickStartEvent} and {@link ServerTickEndEvent}: a task of the main thread
 * between two ticks ends the tick that just ran (with its real duration from the server's tick
 * times) and starts the next. It only runs once a plugin listens to one of the two events.
 */
final class ServerTicks {
    private ServerTicks() {}

    private static boolean started;
    /** The last tick a {@link ServerTickEndEvent} was fired for; -1 before the first. */
    private static long ended = -1;

    /** A plugin registered a listener for {@code type}: start the task if it is one of the two. */
    static void listened(Class<?> type) {
        // The server fires both itself (soulshale.events 1.30, {@link ServerStateEvents}).
        if (ServerStateEvents.NATIVE
                || started
                || (type != ServerTickStartEvent.class && type != ServerTickEndEvent.class)) {
            return;
        }
        started = true;
        Layer.server.scheduler.sync(null, ServerTicks::between, 0, 1, VScheduler.GLOBAL);
    }

    private static void between() {
        MemorySegment stats = VServerExtra.stats();
        long tick = stats.get(JAVA_LONG, SoulServer.ServerStats.tick);
        if (tick <= 0 || tick == ended) {
            return;
        }
        long interval = Math.round(1e9 / Math.max(stats.get(JAVA_DOUBLE, SoulServer.ServerStats.tick_rate), 0.1));
        long nanos = Layer.server.getTickTimes()[(int) (tick % 100)];
        if (ended >= 0) {
            Bukkit.getPluginManager().callEvent(new ServerTickEndEvent((int) tick, nanos / 1e6, interval - nanos));
        }
        ended = tick;
        Bukkit.getPluginManager().callEvent(new ServerTickStartEvent((int) tick + 1));
    }
}
