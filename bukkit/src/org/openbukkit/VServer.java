// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

import java.io.File;
import java.lang.foreign.MemorySegment;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Logger;
import net.kyori.adventure.text.Component;
import org.bukkit.OfflinePlayer;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.command.CommandMap;
import org.bukkit.command.CommandSender;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.command.PluginCommand;
import org.bukkit.command.SimpleCommandMap;
import org.bukkit.entity.Player;
import org.bukkit.plugin.PluginManager;
import org.bukkit.plugin.ServicesManager;
import org.bukkit.plugin.SimpleServicesManager;
import org.bukkit.plugin.messaging.Messenger;
import org.bukkit.plugin.messaging.StandardMessenger;
import org.bukkit.scheduler.BukkitScheduler;
import org.openbukkit.abi.*;
import org.openbukkit.jvm.Native;

/** Soulshale as a Bukkit {@link Server} (its generated class is {@code org.bukkit.craftbukkit.CraftServer}). */
public abstract class VServer extends VServerWorlds {
    final Map<UUID, VPlayer> players = new ConcurrentHashMap<>();
    /** The online players in the order they joined (Paper's player list order). */
    final List<VPlayer> joinOrder = new java.util.concurrent.CopyOnWriteArrayList<>();
    /** The players in the order they joined, which a respawn does not change (the chunks' viewers). */
    final List<VPlayer> connectOrder = new java.util.concurrent.CopyOnWriteArrayList<>();
    /** Players between login and join, with the time of their login. */
    private final Map<UUID, Pending> pending = new ConcurrentHashMap<>();
    /**
     * Players who joined while the server runs, for offline-player lookups: at most
     * {@link #MAX_OFFLINE}, the ones who joined longest ago go first.
     */
    private final Map<UUID, VOfflinePlayer> offline =
            java.util.Collections.synchronizedMap(new java.util.LinkedHashMap<>(16, 0.75f, false) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<UUID, VOfflinePlayer> eldest) {
                    return size() > MAX_OFFLINE;
                }
            });

    private static final int MAX_OFFLINE = 10_000;
    /**
     * A login whose join never came (the connection ended in between) is forgotten after this
     * long; far longer than any configuration takes.
     */
    private static final long PENDING_NANOS = java.util.concurrent.TimeUnit.MINUTES.toNanos(10);

    private record Pending(VPlayer player, long since) {}

    @Impl.Mirrored
    SimpleCommandMap commandMap;

    final VScheduler scheduler = Impl.create(VScheduler.class);
    final VConsole console = Impl.create(VConsole.class);
    final SimpleServicesManager services = new SimpleServicesManager();
    /** Bukkit's messenger; incoming channels are registered with the server so their messages arrive. */
    final StandardMessenger messenger = new StandardMessenger() {
        @Override
        public org.bukkit.plugin.messaging.PluginMessageListenerRegistration registerIncomingPluginChannel(
                org.bukkit.plugin.Plugin plugin,
                String channel,
                org.bukkit.plugin.messaging.PluginMessageListener listener) {
            var registration = super.registerIncomingPluginChannel(plugin, channel, listener);
            String id = validateAndCorrectChannel(channel);
            int status = org.openbukkit.abi.SoulNetwork.register_channel(
                    org.openbukkit.jvm.Native.plugin,
                    org.openbukkit.jvm.Native.scratch().str(id));
            if (status != org.openbukkit.abi.SoulCore.status.OK) {
                org.openbukkit.jvm.Native.log(
                        org.openbukkit.abi.SoulCore.log_level.WARN,
                        "Plugin messages on " + id + " of " + plugin.getName()
                                + " will not arrive: the server did not accept the channel (status " + status + ")");
            }
            return registration;
        }
    };

    final VHelpMap helpMap = new VHelpMap();
    final VItemFactory itemFactory = Impl.create(VItemFactory.class);
    private final Logger logger = Layer.logger(Log4j.SERVER_LOGGER);
    private final Properties properties = new Properties();
    File pluginsFolder;

    protected VServer() {}

    /** Creates the command map and plugin manager (after {@code Bukkit.setServer}). */
    void init(File pluginsFolder) {
        this.pluginsFolder = pluginsFolder;
        commandMap = new SimpleCommandMap(this, new HashMap<>());
        pluginManager = VPluginManager.create(this, commandMap);
        writeCommandsYml();
        writeBukkitYml();
        ConfigFiles.checkAtStart();
        // CraftItemFactory's registration: item metas in configuration files under "ItemMeta";
        // offline players under "Player"; stacks this layer wrote under its own class names
        // before it named them as ItemStack (#832) are read as item stacks.
        org.bukkit.configuration.serialization.ConfigurationSerialization.registerClass(
                org.bukkit.craftbukkit.inventory.SerializableMeta.class);
        org.bukkit.configuration.serialization.ConfigurationSerialization.registerClass(
                org.bukkit.craftbukkit.CraftOfflinePlayer.class);
        for (String old :
                new String[] {"org.openbukkit.VItemStack", "org.bukkit.craftbukkit.inventory.CraftItemStack"}) {
            org.bukkit.configuration.serialization.ConfigurationSerialization.registerClass(
                    org.bukkit.inventory.ItemStack.class, old);
        }
        Impl.mirror(this);
        try (var in = Files.newBufferedReader(Path.of("server.properties"))) {
            properties.load(in);
        } catch (java.io.IOException e) {
            // defaults
        }
        try {
            // Paper's configuration folder: plugins write their files next to Paper's (Streamotes).
            Files.createDirectories(Path.of("config"));
        } catch (java.io.IOException e) {
            // read-only server folder: the plugin reports it
        }
    }

    // ----- Players' life cycle

    VPlayer pending(UUID id, String name) {
        VPlayer p = VPlayer.create(world(0), id, name);
        long now = System.nanoTime();
        pending.values().removeIf(e -> now - e.since() > PENDING_NANOS);
        pending.put(id, new Pending(p, now));
        return p;
    }

    /** An online player, else one who is logging in. */
    VPlayer joining(UUID id) {
        VPlayer p = players.get(id);
        if (p != null) {
            return p;
        }
        Pending e = pending.get(id);
        return e != null ? e.player() : null;
    }

    void dropPending(UUID id) {
        pending.remove(id);
    }

    VPlayer joined(UUID id, String name, VWorld world) {
        Pending e = pending.remove(id);
        VPlayer p = e != null ? e.player() : null;
        if (p == null) {
            p = VPlayer.create(world, id, name);
        } else if (world != null) {
            p.world = world;
        }
        VPlayer before = players.put(id, p);
        if (before != null) {
            joinOrder.remove(before);
            connectOrder.remove(before);
        }
        joinOrder.remove(p);
        joinOrder.add(p);
        connectOrder.remove(p);
        connectOrder.add(p);
        offline.remove(id);
        offline.put(id, VOfflinePlayer.create(id, name));
        NmsMode.joined(id);
        // The operator defaults with the level the player joined with, and again whenever it
        // changes (the server has no event for /op and /deop: a cheap check every few ticks).
        p.recalculatePermissions();
        if (!opWatch) {
            opWatch = true;
            scheduler.sync(null, this::checkOps, OP_CHECK_TICKS, OP_CHECK_TICKS, VScheduler.GLOBAL);
        }
        return p;
    }

    private static final long OP_CHECK_TICKS = 5;
    private boolean opWatch;

    private void checkOps() {
        for (VPlayer p : players.values()) {
            p.checkOp();
        }
    }

    void left(VPlayer player) {
        players.remove(player.getUniqueId(), player);
        joinOrder.remove(player);
        connectOrder.remove(player);
        OffThreadReads.forget(player);
        VPlayerViews.forget(player.getUniqueId());
        VPlayerBorders.forget(player.getUniqueId());
        ServerPackets.forget(player.getUniqueId());
        player.leaveScoreboard();
        NmsMode.quit(player.getUniqueId());
        if (players.isEmpty()) {
            IdleGc.schedule(this);
        }
    }

    // ----- Server

    private String property(String key, String fallback) {
        return properties.getProperty(key, fallback).strip();
    }

    @Override
    String setting(String key, String fallback) {
        return property(key, fallback);
    }

    /** {@code level-name}: the name of the main world, as on Paper. */
    String levelName() {
        String name = property("level-name", "world");
        return name.isEmpty() ? "world" : name;
    }

    /**
     * The server's name towards plugins ({@code Bukkit.getName()}, the build info's brand name). It contains "paper"
     * for plugins that look for a known server name, and only letters, digits, spaces, dots, underscores and hyphens,
     * so tools that accept only such names (VoxelBench's report) show it.
     */
    static final String NAME = ServerGame.get().brand() + " - Paper-compatible";

    @Override
    public String getName() {
        // Plugins that warn about server software look for a known name in it (Iris: "paper").
        return NAME;
    }

    /** The Minecraft version the server implements. */
    static final String MINECRAFT = ServerGame.get().minecraft();

    // The versions: a plugin that refuses newer ones may be told an older one (PretendVersions).

    @Override
    public String getVersion() {
        String pretend = PretendVersions.forCaller();
        String release = pretend == null ? MINECRAFT : PretendVersions.release(pretend);
        return release + "-"
                + ServerGame.get().brand().toLowerCase(java.util.Locale.ROOT).replace(' ', '-') + " (MC: " + release
                + ")";
    }

    @Override
    public String getBukkitVersion() {
        String pretend = PretendVersions.forCaller();
        return (pretend == null ? MINECRAFT : PretendVersions.release(pretend)) + "-R0.1-SNAPSHOT";
    }

    @Override
    @Impl.Mirrored
    public String getMinecraftVersion() {
        String pretend = PretendVersions.forCaller();
        return pretend == null ? MINECRAFT : pretend;
    }

    @Override
    public java.util.Iterator<org.bukkit.boss.KeyedBossBar> getBossBars() {
        return VBossBar.all();
    }

    @Override
    public org.bukkit.boss.KeyedBossBar getBossBar(org.bukkit.NamespacedKey key) {
        return VBossBar.get(key);
    }

    @Override
    public org.bukkit.boss.KeyedBossBar createBossBar(
            org.bukkit.NamespacedKey key,
            String title,
            org.bukkit.boss.BarColor color,
            org.bukkit.boss.BarStyle style,
            org.bukkit.boss.BarFlag... flags) {
        return VBossBar.create(key, title, color, style, flags);
    }

    @Override
    public org.bukkit.boss.BossBar createBossBar(
            String title,
            org.bukkit.boss.BarColor color,
            org.bukkit.boss.BarStyle style,
            org.bukkit.boss.BarFlag... flags) {
        return new VBossBars.PluginBar(title, color, style, flags);
    }

    @Override
    public boolean removeBossBar(org.bukkit.NamespacedKey key) {
        return VBossBar.remove(key);
    }

    @Override
    public org.bukkit.scoreboard.ScoreboardManager getScoreboardManager() {
        return VScoreboard.MANAGER;
    }

    @Override
    public org.bukkit.scoreboard.Criteria getScoreboardCriteria(String name) {
        return VCriteria.of(name);
    }

    @Override
    public <T extends org.bukkit.Keyed> org.bukkit.Tag<T> getTag(
            String registry, org.bukkit.NamespacedKey tag, Class<T> clazz) {
        return org.openbukkit.registry.VTag.get(registry, tag, clazz);
    }

    @Override
    public <T extends org.bukkit.Keyed> Iterable<org.bukkit.Tag<T>> getTags(String registry, Class<T> clazz) {
        return org.openbukkit.registry.VTag.all(registry, clazz);
    }

    @Override
    public org.bukkit.entity.EntityFactory getEntityFactory() {
        return new VEntityCore.Factory();
    }

    @Override
    @SuppressWarnings("deprecation")
    public org.bukkit.UnsafeValues getUnsafe() {
        return VUnsafe.INSTANCE;
    }

    @Override
    public Logger getLogger() {
        return logger;
    }

    @Override
    public PluginManager getPluginManager() {
        return pluginManager.spm;
    }

    @Override
    public BukkitScheduler getScheduler() {
        return scheduler;
    }

    @Override
    public ServicesManager getServicesManager() {
        return services;
    }

    @Override
    public Messenger getMessenger() {
        return messenger;
    }

    @Override
    public org.bukkit.inventory.Inventory createInventory(
            org.bukkit.inventory.InventoryHolder owner, org.bukkit.event.inventory.InventoryType type) {
        return createInventory(owner, type, type.defaultTitle());
    }

    @Override
    public org.bukkit.inventory.Inventory createInventory(
            org.bukkit.inventory.InventoryHolder owner,
            org.bukkit.event.inventory.InventoryType type,
            Component title) {
        int size = type == org.bukkit.event.inventory.InventoryType.CHEST ? 27 : type.getDefaultSize();
        return VCustomInventory.create(type, size, owner, title);
    }

    @Override
    public org.bukkit.inventory.Inventory createInventory(
            org.bukkit.inventory.InventoryHolder owner, org.bukkit.event.inventory.InventoryType type, String title) {
        if (title == null) {
            throw new IllegalArgumentException("title cannot be null");
        }
        return createInventory(owner, type, Texts.legacy(title));
    }

    @Override
    public org.bukkit.inventory.Inventory createInventory(org.bukkit.inventory.InventoryHolder owner, int size) {
        return createInventory(owner, size, org.bukkit.event.inventory.InventoryType.CHEST.defaultTitle());
    }

    @Override
    public org.bukkit.inventory.Inventory createInventory(
            org.bukkit.inventory.InventoryHolder owner, int size, Component title) {
        if (size < 9 || size > 54 || size % 9 != 0) {
            throw new IllegalArgumentException(
                    "Chests must have a size that is a multiple of 9 between 9 and 54 slots (got " + size + ")");
        }
        return VCustomInventory.create(org.bukkit.event.inventory.InventoryType.CHEST, size, owner, title);
    }

    @Override
    public org.bukkit.inventory.Inventory createInventory(
            org.bukkit.inventory.InventoryHolder owner, int size, String title) {
        if (title == null) {
            throw new IllegalArgumentException("title cannot be null");
        }
        return createInventory(owner, size, Texts.legacy(title));
    }

    @Override
    public org.bukkit.block.data.BlockData createBlockData(org.bukkit.Material material) {
        return VBlockData.of(Materials.state(material));
    }

    @Override
    public org.bukkit.block.data.BlockData createBlockData(
            org.bukkit.Material material,
            java.util.function.Consumer<? super org.bukkit.block.data.BlockData> consumer) {
        var data = createBlockData(material);
        if (consumer != null) {
            consumer.accept(data);
        }
        return data;
    }

    @Override
    public org.bukkit.block.data.BlockData createBlockData(String data) {
        return VBlockData.parse(data);
    }

    @Override
    public org.bukkit.block.data.BlockData createBlockData(org.bukkit.Material material, String data) {
        String key = material == null ? "" : material.getKey().toString();
        return VBlockData.parse(data == null || data.isEmpty() ? key : data.startsWith("[") ? key + data : data);
    }

    @Override
    public org.bukkit.inventory.ItemFactory getItemFactory() {
        return itemFactory;
    }

    @Override
    public org.bukkit.potion.PotionBrewer getPotionBrewer() {
        return VPotionBrewer.INSTANCE;
    }

    private VStructures structureManager;

    @Override
    public synchronized org.bukkit.structure.StructureManager getStructureManager() {
        if (structureManager == null) {
            structureManager = new VStructures(new File(getWorldContainer(), property("level-name", "world")));
        }
        return structureManager;
    }

    @Override
    public int getSpawnRadius() {
        MemorySegment out = Native.scratch().alloc(4);
        if (SoulServer.spawn_protection(Native.plugin, out) == SoulCore.status.OK) {
            return out.get(java.lang.foreign.ValueLayout.JAVA_INT, 0);
        }
        try {
            return Integer.parseInt(property("spawn-protection", "16"));
        } catch (NumberFormatException e) {
            return 16;
        }
    }

    @Override
    public org.bukkit.help.HelpMap getHelpMap() {
        return helpMap;
    }

    @Override
    @Impl.Mirrored
    public CommandMap getCommandMap() {
        return commandMap;
    }

    @Override
    public ConsoleCommandSender getConsoleSender() {
        return console;
    }

    @Override
    public boolean getOnlineMode() {
        return Boolean.parseBoolean(property("online-mode", "true"));
    }

    /**
     * Paper's proxy settings. Soulshale takes forwarded players itself (its {@code proxy}
     * settings, not visible to plugins): for plugins there is no proxy configuration.
     */
    @Override
    public io.papermc.paper.configuration.ServerConfiguration getServerConfig() {
        return new io.papermc.paper.configuration.ServerConfiguration() {
            @Override
            public boolean isProxyOnlineMode() {
                return false;
            }

            @Override
            public boolean isProxyEnabled() {
                return false;
            }
        };
    }

    @Override
    public int getMaxPlayers() {
        var s = Native.scratch();
        MemorySegment out = s.alloc(SoulServer.ServerStats.SIZE);
        out.set(JAVA_INT, SoulServer.ServerStats.size, (int) SoulServer.ServerStats.SIZE);
        if (SoulServer.stats(Native.plugin, out) == SoulCore.status.OK) {
            // The server's limit, which `setMaxPlayers` changes.
            return out.get(JAVA_INT, SoulServer.ServerStats.max_players);
        }
        try {
            return Integer.parseInt(property("max-players", "20"));
        } catch (NumberFormatException e) {
            return 20;
        }
    }

    @Override
    public int getPort() {
        try {
            return Integer.parseInt(property("server-port", "25565"));
        } catch (NumberFormatException e) {
            return 25565;
        }
    }

    @Override
    public String getIp() {
        return property("server-ip", "");
    }

    // ----- The server's resource pack (server.properties, as on Paper)

    @Override
    public String getResourcePack() {
        return property("resource-pack", "");
    }

    @Override
    public String getResourcePackHash() {
        return property("resource-pack-sha1", "");
    }

    /** The prompt as legacy text (the property is a JSON text component). */
    @Override
    public String getResourcePackPrompt() {
        String json = property("resource-pack-prompt", "");
        if (json.isEmpty()) {
            return "";
        }
        try {
            return net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer.legacySection()
                    .serialize(net.kyori.adventure.text.serializer.gson.GsonComponentSerializer.gson()
                            .deserialize(json));
        } catch (RuntimeException e) {
            return json;
        }
    }

    @Override
    public boolean isResourcePackRequired() {
        return Boolean.parseBoolean(property("require-resource-pack", "false"));
    }

    @Override
    public org.bukkit.packs.ResourcePack getServerResourcePack() {
        String url = getResourcePack();
        if (url.isEmpty()) {
            return null;
        }
        java.util.UUID id;
        try {
            String configured = property("resource-pack-id", "");
            id = configured.isEmpty()
                    ? java.util.UUID.nameUUIDFromBytes(url.getBytes(java.nio.charset.StandardCharsets.UTF_8))
                    : java.util.UUID.fromString(configured);
        } catch (IllegalArgumentException e) {
            id = java.util.UUID.nameUUIDFromBytes(url.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }
        java.util.UUID packId = id;
        String hash = getResourcePackHash();
        String prompt = getResourcePackPrompt();
        boolean required = isResourcePackRequired();
        return new org.bukkit.packs.ResourcePack() {
            @Override
            public java.util.UUID getId() {
                return packId;
            }

            @Override
            public String getUrl() {
                return url;
            }

            @Override
            public String getHash() {
                return hash;
            }

            @Override
            public String getPrompt() {
                return prompt;
            }

            @Override
            public boolean isRequired() {
                return required;
            }
        };
    }

    @Override
    public int getSimulationDistance() {
        try {
            return Integer.parseInt(property("simulation-distance", "10"));
        } catch (NumberFormatException e) {
            return 10;
        }
    }

    @Override
    public Iterable<? extends net.kyori.adventure.audience.Audience> audiences() {
        List<net.kyori.adventure.audience.Audience> out = new ArrayList<>(players.values());
        out.add(console);
        // A plain iterable, as on Paper (not a collection a plugin could cast and change).
        return out::iterator;
    }

    @Override
    public int getViewDistance() {
        try {
            return Integer.parseInt(property("view-distance", "10"));
        } catch (NumberFormatException e) {
            return 10;
        }
    }

    /** The message of the day a plugin set, null while it is the configured one. */
    private volatile Component motd;

    @Override
    public String getMotd() {
        Component m = motd;
        return m != null
                ? net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer.legacySection()
                        .serialize(m)
                : property("motd", "A Minecraft Server");
    }

    @Override
    public Component motd() {
        Component m = motd;
        return m != null ? m : Texts.legacy(property("motd", "A Minecraft Server"));
    }

    @Override
    public void setMotd(String motd) {
        motd(Texts.legacy(motd == null ? "" : motd));
    }

    /** Replaces the server list's message of the day (until the restart). */
    @Override
    public void motd(Component motd) {
        Component m = motd == null ? Component.empty() : motd;
        var s = Native.scratch();
        Ctx.check(SoulServer.set_motd(Native.plugin, s.text(Texts.json(m), SoulCore.text_format.JSON)), "Server.motd");
        this.motd = m;
    }

    @Override
    public org.bukkit.util.CachedServerIcon getServerIcon() {
        File file = new File("server-icon.png");
        try {
            return file.isFile() ? VServerIcon.load(file) : null;
        } catch (Exception e) {
            return null;
        }
    }

    @Override
    public org.bukkit.util.CachedServerIcon loadServerIcon(File file) throws Exception {
        return VServerIcon.load(file);
    }

    @Override
    public org.bukkit.util.CachedServerIcon loadServerIcon(java.awt.image.BufferedImage image) throws Exception {
        return VServerIcon.load(image);
    }

    @Override
    public boolean getAllowFlight() {
        return Boolean.parseBoolean(property("allow-flight", "false"));
    }

    @Override
    public boolean getAllowEnd() {
        return true;
    }

    @Override
    public boolean getAllowNether() {
        return true;
    }

    /** Whether the whitelist is on as a plugin set it, null while it is as configured. */
    private volatile Boolean whitelist;

    @Override
    public boolean hasWhitelist() {
        Boolean w = whitelist;
        return w != null ? w : Boolean.parseBoolean(property("white-list", "false"));
    }

    /** Switches the whitelist on or off, as {@code /whitelist on|off}. */
    @Override
    public void setWhitelist(boolean on) {
        Native.scratch();
        Ctx.check(
                Api.accessSet(SoulServer.access_list.WHITELIST_ON, new UUID(0, 0), "", on, ""), "Server.setWhitelist");
        whitelist = on;
    }

    @Override
    public boolean isWhitelistEnforced() {
        MemorySegment out = Native.scratch().alloc(4);
        if (SoulServer.whitelist_enforced(Native.plugin, out) == SoulCore.status.OK) {
            return out.get(java.lang.foreign.ValueLayout.JAVA_INT, 0) != 0;
        }
        return Boolean.parseBoolean(property("enforce-whitelist", "false"));
    }

    @Override
    public boolean isHardcore() {
        return Boolean.parseBoolean(property("hardcore", "false"));
    }

    @Override
    public File getWorldContainer() {
        return new File(".");
    }

    /** The folder of the main world ({@code level-name}). */
    @Override
    public java.nio.file.Path getLevelDirectory() {
        WorldApi.Info main = world(0) == null ? null : WorldApi.info(0);
        return main != null ? Path.of(main.folder()) : Path.of(levelName());
    }

    @Override
    public File getUpdateFolderFile() {
        return new File(pluginsFolder, "update");
    }

    @Override
    public String getUpdateFolder() {
        return "update";
    }

    /** Set when the server shuts the layer down. */
    volatile boolean stopping;

    @Override
    public File getPluginsFolder() {
        return pluginsFolder;
    }

    @Override
    public boolean isStopping() {
        return stopping;
    }

    /** Paper's tick counter (WorldEdit's click debouncer reads it); 0 before the first tick. */
    @Override
    public int getCurrentTick() {
        var s = Native.scratch();
        MemorySegment out = s.alloc(SoulServer.ServerStats.SIZE);
        out.set(JAVA_INT, SoulServer.ServerStats.size, (int) SoulServer.ServerStats.SIZE);
        if (SoulServer.stats(Native.plugin, out) != SoulCore.status.OK) {
            return 0;
        }
        return (int) out.get(JAVA_LONG, SoulServer.ServerStats.tick);
    }

    @Override
    public boolean isPrimaryThread() {
        return Ctx.primary();
    }

    @Override
    public void shutdown() {
        var s = Native.scratch();
        SoulCommands.run_console(Native.plugin, s.str("stop"));
    }

    // ----- Players

    @Override
    public Collection<? extends Player> getOnlinePlayers() {
        return Collections.unmodifiableList(joinOrder);
    }

    @Override
    public Player getPlayer(UUID id) {
        if (id == null) {
            throw new IllegalArgumentException("UUID id cannot be null");
        }
        return players.get(id);
    }

    /** A loot table of the loaded data packs; unknown ones roll nothing, like Vanilla's empty table. */
    @Override
    public org.bukkit.loot.LootTable getLootTable(org.bukkit.NamespacedKey key) {
        if (key == null) {
            throw new IllegalArgumentException("NamespacedKey cannot be null");
        }
        return VLootTable.exists(key) ? new VLootTable(key) : null;
    }

    @Override
    public org.bukkit.entity.Entity getEntity(UUID id) {
        VPlayer player = players.get(id);
        if (player != null) {
            return player;
        }
        for (VWorld w : worlds) {
            org.bukkit.entity.Entity e = w == null ? null : w.getEntity(id);
            if (e != null) {
                return e;
            }
        }
        return null;
    }

    @Override
    public Player getPlayerExact(String name) {
        for (VPlayer p : players.values()) {
            if (p.getName().equalsIgnoreCase(name)) {
                return p;
            }
        }
        return null;
    }

    @Override
    public Player getPlayer(String name) {
        if (name == null) {
            throw new IllegalArgumentException("Name cannot be null");
        }
        Player exact = getPlayerExact(name);
        if (exact != null) {
            return exact;
        }
        String lower = name.toLowerCase(Locale.ROOT);
        Player found = null;
        int delta = Integer.MAX_VALUE;
        for (VPlayer p : players.values()) {
            String n = p.getName().toLowerCase(Locale.ROOT);
            if (n.startsWith(lower) && n.length() - lower.length() < delta) {
                found = p;
                delta = n.length() - lower.length();
            }
        }
        return found;
    }

    @Override
    public List<Player> matchPlayer(String name) {
        List<Player> out = new ArrayList<>();
        String lower = name.toLowerCase(Locale.ROOT);
        for (VPlayer p : players.values()) {
            if (p.getName().equalsIgnoreCase(name)) {
                return List.of(p);
            }
            if (p.getName().toLowerCase(Locale.ROOT).contains(lower)) {
                out.add(p);
            }
        }
        return out;
    }

    @Override
    public OfflinePlayer getOfflinePlayer(UUID id) {
        Player p = players.get(id);
        if (p != null) {
            return p;
        }
        // Not stored: lookups of any UUID must not grow the server's memory.
        VOfflinePlayer o = offline.get(id);
        return o != null ? o : VOfflinePlayer.create(id, null);
    }

    @Override
    public OfflinePlayer getOfflinePlayer(String name) {
        Player p = getPlayerExact(name);
        if (p != null) {
            return p;
        }
        VOfflinePlayer o = seen(name);
        if (o != null) {
            return o;
        }
        UUID id = UUID.nameUUIDFromBytes(("OfflinePlayer:" + name).getBytes(java.nio.charset.StandardCharsets.UTF_8));
        return VOfflinePlayer.create(id, name);
    }

    @Override
    public OfflinePlayer getOfflinePlayerIfCached(String name) {
        Player p = getPlayerExact(name);
        if (p != null) {
            return p;
        }
        return seen(name);
    }

    /** A player who joined while the server runs, by name. */
    private VOfflinePlayer seen(String name) {
        synchronized (offline) {
            for (VOfflinePlayer o : offline.values()) {
                if (name.equalsIgnoreCase(o.getName())) {
                    return o;
                }
            }
        }
        return null;
    }

    @Override
    public OfflinePlayer[] getOfflinePlayers() {
        // Everyone who played here (their saved data), as Paper lists them; else who joined since the start.
        Map<UUID, String> known = NativeBatch.known();
        Map<UUID, OfflinePlayer> out = new java.util.LinkedHashMap<>();
        synchronized (offline) {
            if (known != null) {
                known.forEach((id, name) -> {
                    VOfflinePlayer o = offline.get(id);
                    out.put(id, o != null ? o : VOfflinePlayer.create(id, name));
                });
            }
            offline.forEach(out::putIfAbsent);
        }
        return out.values().toArray(OfflinePlayer[]::new);
    }

    @Override
    public Set<String> getIPBans() {
        // The server's own list (banned-ips.json in the server folder).
        Set<String> ips = new java.util.LinkedHashSet<>();
        try {
            Path file = Path.of("banned-ips.json");
            if (Files.isRegularFile(file)) {
                for (var e : com.google.gson.JsonParser.parseString(Files.readString(file))
                        .getAsJsonArray()) {
                    if (e.isJsonObject() && e.getAsJsonObject().get("ip") != null) {
                        ips.add(e.getAsJsonObject().get("ip").getAsString());
                    }
                }
            }
        } catch (java.io.IOException | RuntimeException e) {
            // unreadable: as if empty
        }
        return ips;
    }

    @Override
    public Set<OfflinePlayer> getOperators() {
        // The server's own list (ops.json in the server folder), as offline players like on Paper.
        Set<OfflinePlayer> ops = new java.util.LinkedHashSet<>();
        try {
            Path file = Path.of("ops.json");
            if (Files.isRegularFile(file)) {
                for (var e : com.google.gson.JsonParser.parseString(Files.readString(file))
                        .getAsJsonArray()) {
                    var o = e.isJsonObject() ? e.getAsJsonObject() : null;
                    if (o != null && o.get("uuid") != null) {
                        UUID id = UUID.fromString(o.get("uuid").getAsString());
                        VOfflinePlayer known = offline.get(id);
                        ops.add(
                                known != null
                                        ? known
                                        : VOfflinePlayer.create(
                                                id,
                                                o.get("name") != null
                                                        ? o.get("name").getAsString()
                                                        : null));
                    }
                }
            }
        } catch (java.io.IOException | RuntimeException e) {
            logger.fine("ops.json: " + e);
        }
        return ops;
    }
    // ----- Commands and messages

    @Override
    public PluginCommand getPluginCommand(String name) {
        return commandMap.getCommand(name) instanceof PluginCommand pc ? pc : null;
    }

    @Override
    public int broadcastMessage(String message) {
        // as Paper: the component broadcast to the players and the console
        return broadcast(Texts.legacy(message));
    }

    @Override
    public int broadcast(Component message) {
        if (Events.listens(org.bukkit.event.server.BroadcastMessageEvent.class)) {
            // Paper: listeners may change, cancel or narrow the broadcast (players and console).
            Set<CommandSender> all = new java.util.HashSet<>(players.values());
            all.add(console);
            Set<CommandSender> to = new java.util.HashSet<>(all);
            var event = new org.bukkit.event.server.BroadcastMessageEvent(!isPrimaryThread(), message, to);
            if (!event.callEvent()) {
                return 0;
            }
            message = event.message();
            if (!to.equals(all)) {
                for (CommandSender r : to) {
                    r.sendMessage(message);
                }
                return to.size();
            }
        }
        var s = Native.scratch();
        SoulServer.broadcast(Native.plugin, s.text(Texts.json(message), SoulCore.text_format.JSON));
        // Paper counts every recipient: the players and the console.
        return players.size() + 1;
    }

    @Override
    public int broadcast(String message, String permission) {
        return broadcast(Texts.legacy(message), permission);
    }

    /** As Paper: to the senders subscribed to the permission that have it; their count. */
    @Override
    public int broadcast(Component message, String permission) {
        Set<CommandSender> to = new java.util.LinkedHashSet<>();
        for (org.bukkit.permissions.Permissible p : getPluginManager().getPermissionSubscriptions(permission)) {
            if (p instanceof CommandSender sender && p.hasPermission(permission)) {
                to.add(sender);
            }
        }
        if (Events.listens(org.bukkit.event.server.BroadcastMessageEvent.class)) {
            var event = new org.bukkit.event.server.BroadcastMessageEvent(!isPrimaryThread(), message, to);
            if (!event.callEvent()) {
                return 0;
            }
            message = event.message();
        }
        for (CommandSender r : to) {
            r.sendMessage(message);
        }
        return to.size();
    }

    @Override
    public boolean dispatchCommand(CommandSender sender, String line) {
        if (Commands.dispatch(sender, line)) {
            return true;
        }
        return VanillaDispatch.run(sender, line);
    }

    /**
     * Bukkit's {@code /reload}: every plugin disabled, loaded anew from its jar and enabled, the
     * data packs reloaded, then {@code ServerLoadEvent} of type {@code RELOAD}.
     */
    @Override
    public void reload() {
        PluginAdmin.reloadAll(getConsoleSender());
        reloadData();
        getPluginManager()
                .callEvent(new org.bukkit.event.server.ServerLoadEvent(
                        org.bukkit.event.server.ServerLoadEvent.LoadType.RELOAD));
    }

    /**
     * Reloads the data packs as {@code /reload} does and fires the plugins' {@code COMMANDS}
     * lifecycle handlers again (CraftServer.reloadData).
     */
    @Override
    public void reloadData() {
        var s = Native.scratch();
        SoulCommands.run_console(Native.plugin, s.str("reload"));
        PaperCommands.reload();
    }

    private static final File COMMANDS_YML = new File("commands.yml");

    /** CraftBukkit's {@code commands.yml}, written with its defaults when missing (plugins add aliases to it). */
    static void writeCommandsYml() {
        if (COMMANDS_YML.exists()) {
            return;
        }
        try {
            Files.writeString(COMMANDS_YML.toPath(), """
                # Command aliases of the Open Bukkit Layer: an alias runs the command lines in its list
                # ($1, $2-, ... are its arguments). Read at the start.
                command-block-overrides: []
                ignore-vanilla-permissions: false
                aliases:
                  icanhasbukkit:
                  - version $1-
                """);
        } catch (java.io.IOException e) {
            Native.log(SoulCore.log_level.WARN, "Could not write commands.yml: " + e);
        }
    }

    static final File BUKKIT_YML = new File("bukkit.yml");

    /**
     * CraftBukkit's {@code bukkit.yml}, written when missing: plugins read it from the server's
     * folder (Multiverse's default world generators under {@code worlds:}). It has Bukkit's
     * defaults (the spawn limits are Vanilla's); the server's own settings stay in its configuration.
     */
    static void writeBukkitYml() {
        if (BUKKIT_YML.exists()) {
            return;
        }
        try {
            Files.writeString(BUKKIT_YML.toPath(), """
                # Bukkit's settings file, for plugins that read it. Soulshale's own settings are in
                # server.properties and soulshale.toml.
                settings:
                  allow-end: true
                  warn-on-overload: true
                  permissions-file: permissions.yml
                  update-folder: update
                  plugin-profiling: false
                  connection-throttle: 4000
                  query-plugins: true
                  deprecated-verbose: default
                  shutdown-message: Server closed
                  minimum-api: none
                  use-map-color-cache: true
                spawn-limits:
                  monsters: 70
                  animals: 10
                  water-animals: 5
                  water-ambient: 20
                  water-underground-creature: 5
                  axolotls: 5
                  ambient: 15
                chunk-gc:
                  period-in-ticks: 600
                ticks-per:
                  animal-spawns: 400
                  monster-spawns: 1
                  water-spawns: 1
                  water-ambient-spawns: 1
                  water-underground-creature-spawns: 1
                  axolotl-spawns: 1
                  ambient-spawns: 1
                  autosave: 6000
                aliases: now-in-commands.yml
                """);
        } catch (java.io.IOException e) {
            Native.log(SoulCore.log_level.WARN, "Could not write bukkit.yml: " + e);
        }
    }

    /** The aliases of {@code commands.yml}. */
    @Override
    public Map<String, String[]> getCommandAliases() {
        var yml = ConfigFiles.load(COMMANDS_YML);
        var section = yml.getConfigurationSection("aliases");
        Map<String, String[]> out = new java.util.LinkedHashMap<>();
        if (section == null && !yml.contains("aliases")) {
            // the default commands.yml's alias, as Paper writes it
            out.put("icanhasbukkit", new String[] {"version $1-"});
        }
        if (section != null) {
            for (String alias : section.getKeys(false)) {
                List<String> lines =
                        section.isList(alias) ? section.getStringList(alias) : List.of(section.getString(alias, ""));
                List<String> commands = lines.stream().filter(l -> !l.isBlank()).toList();
                if (!commands.isEmpty()) {
                    out.put(alias, commands.toArray(String[]::new));
                }
            }
        }
        return out;
    }

    // ----- Paper's region schedulers (one region: the layer's main thread)

    @Override
    public io.papermc.paper.threadedregions.scheduler.GlobalRegionScheduler getGlobalRegionScheduler() {
        return VFolia.GLOBAL;
    }

    @Override
    public io.papermc.paper.threadedregions.scheduler.RegionScheduler getRegionScheduler() {
        return VFolia.REGION;
    }

    @Override
    public io.papermc.paper.threadedregions.scheduler.AsyncScheduler getAsyncScheduler() {
        return VFolia.ASYNC;
    }

    @Override
    public boolean isGlobalTickThread() {
        return isPrimaryThread();
    }

    @Override
    public boolean isOwnedByCurrentRegion(World world, io.papermc.paper.math.Position position) {
        return isPrimaryThread();
    }

    @Override
    public boolean isOwnedByCurrentRegion(
            World world, io.papermc.paper.math.Position position, int squareRadiusChunks) {
        return isPrimaryThread();
    }

    @Override
    public boolean isOwnedByCurrentRegion(org.bukkit.Location location) {
        return isPrimaryThread();
    }

    @Override
    public boolean isOwnedByCurrentRegion(org.bukkit.Location location, int squareRadiusChunks) {
        return isPrimaryThread();
    }

    @Override
    public boolean isOwnedByCurrentRegion(World world, int chunkX, int chunkZ) {
        return isPrimaryThread();
    }

    @Override
    public boolean isOwnedByCurrentRegion(World world, int chunkX, int chunkZ, int squareRadiusChunks) {
        return isPrimaryThread();
    }

    @Override
    public boolean isOwnedByCurrentRegion(World world, int minChunkX, int minChunkZ, int maxChunkX, int maxChunkZ) {
        return isPrimaryThread();
    }

    @Override
    public boolean isOwnedByCurrentRegion(org.bukkit.entity.Entity entity) {
        return isPrimaryThread();
    }

    @Override
    public <T extends org.bukkit.Keyed> org.bukkit.Registry<T> getRegistry(Class<T> type) {
        return io.papermc.paper.registry.RegistryAccess.registryAccess().getRegistry(type);
    }

    // ----- Settings plugins read

    /** Paper's default text for a missing command permission. */
    private static final Component NO_PERMISSION = Component.text(
            "I'm sorry, but you do not have permission to perform this command. "
                    + "Please contact the server administrators if you believe that this is in error.",
            net.kyori.adventure.text.format.NamedTextColor.RED);

    @Override
    public Component permissionMessage() {
        return NO_PERMISSION;
    }

    @Override
    @SuppressWarnings("deprecation")
    public String getPermissionMessage() {
        // as Paper: spigot.yml's message with its ampersand colour codes
        return net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer.legacyAmpersand()
                .serialize(NO_PERMISSION);
    }

    @Override
    public org.bukkit.GameMode getDefaultGameMode() {
        String mode = property("gamemode", "survival").toLowerCase(Locale.ROOT);
        return switch (mode) {
            case "creative", "1" -> org.bukkit.GameMode.CREATIVE;
            case "adventure", "2" -> org.bukkit.GameMode.ADVENTURE;
            case "spectator", "3" -> org.bukkit.GameMode.SPECTATOR;
            default -> org.bukkit.GameMode.SURVIVAL;
        };
    }

    @Override
    public boolean forcesDefaultGameMode() {
        return Boolean.parseBoolean(property("force-gamemode", "false"));
    }

    @Override
    public int getPauseWhenEmptyTime() {
        int set = PAUSE_WHEN_EMPTY.get();
        if (set >= 0) {
            return set;
        }
        try {
            return Integer.parseInt(property("pause-when-empty-seconds", "60"));
        } catch (NumberFormatException e) {
            return 60;
        }
    }

    @Override
    public org.bukkit.profile.PlayerProfile createPlayerProfile(UUID uniqueId, String name) {
        if (uniqueId == null && (name == null || name.isBlank())) {
            throw new IllegalArgumentException("UUID or name must not be null/blank");
        }
        return VProfile.create(uniqueId, name);
    }

    @Override
    public org.bukkit.profile.PlayerProfile createPlayerProfile(UUID uniqueId) {
        return createPlayerProfile(uniqueId, null);
    }

    @Override
    public org.bukkit.profile.PlayerProfile createPlayerProfile(String name) {
        return createPlayerProfile(null, name);
    }

    @Override
    public com.destroystokyo.paper.profile.PlayerProfile createProfile(UUID uniqueId) {
        return createProfile(uniqueId, null);
    }

    @Override
    public com.destroystokyo.paper.profile.PlayerProfile createProfile(String name) {
        return createProfile(null, name);
    }

    @Override
    public com.destroystokyo.paper.profile.PlayerProfile createProfile(UUID uniqueId, String name) {
        if (uniqueId == null && (name == null || name.isBlank())) {
            throw new IllegalArgumentException("UUID or name must not be null/blank");
        }
        if (name != null && name.length() > 16) {
            throw new IllegalArgumentException("The name of the profile is longer than 16 characters");
        }
        Player online = uniqueId != null ? getPlayer(uniqueId) : null;
        if (online != null && (name == null || name.equals(online.getName()))) {
            return VProfile.create(uniqueId, online.getName());
        }
        return VProfile.create(uniqueId, name);
    }

    @Override
    public com.destroystokyo.paper.profile.PlayerProfile createProfileExact(UUID uniqueId, String name) {
        return VProfile.create(uniqueId, name);
    }

    private final Spigot spigot = new Spigot() {
        private org.bukkit.configuration.file.YamlConfiguration load(String file) {
            return ConfigFiles.load(new File(file));
        }

        @Override
        public org.bukkit.configuration.file.YamlConfiguration getConfig() {
            return load("spigot.yml");
        }

        @Override
        public org.bukkit.configuration.file.YamlConfiguration getSpigotConfig() {
            return load("spigot.yml");
        }

        @Override
        public org.bukkit.configuration.file.YamlConfiguration getBukkitConfig() {
            return load("bukkit.yml");
        }

        @Override
        public org.bukkit.configuration.file.YamlConfiguration getPaperConfig() {
            return load("paper.yml");
        }

        @Override
        public void broadcast(net.md_5.bungee.api.chat.BaseComponent component) {
            VServer.this.broadcast(Texts.bungee(component));
        }

        @Override
        public void broadcast(net.md_5.bungee.api.chat.BaseComponent... components) {
            VServer.this.broadcast(Texts.bungee(components));
        }
    };

    @Override
    public Spigot spigot() {
        return spigot;
    }

    // ----- Plugin messages: through every online player, as on CraftBukkit

    @Override
    public void sendPluginMessage(org.bukkit.plugin.Plugin source, String channel, byte[] message) {
        VPlayer.validateOutgoing(source, channel, message);
        String id = StandardMessenger.validateAndCorrectChannel(channel);
        for (VPlayer p : players.values()) {
            p.sendPayload(id, message);
        }
    }

    @Override
    public java.util.Set<String> getListeningPluginChannels() {
        java.util.Set<String> out = new java.util.HashSet<>();
        for (VPlayer p : players.values()) {
            out.addAll(p.getListeningPluginChannels());
        }
        return out;
    }
}
