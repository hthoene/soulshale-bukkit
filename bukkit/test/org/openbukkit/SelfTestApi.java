// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.io.File;
import java.util.UUID;
import org.bukkit.entity.Player;

/** Self test parts: API gaps, menus, registries, structures, scoreboards and block states. */
final class SelfTestApi {
    private SelfTestApi() {}

    private static void check(boolean ok, String what) {
        if (!ok) {
            throw new AssertionError(what);
        }
        System.out.println("ok: " + what);
    }

    /** #721: a broken bukkit.yml is reported with its line and what plugins get instead. */
    static void configFiles() throws Exception {
        String report = null;
        try {
            new org.bukkit.configuration.file.YamlConfiguration()
                    .loadFromString("settings:\n  allow-end: true\naliases: x\n  : : [ broken\n\t- yaml\n");
        } catch (org.bukkit.configuration.InvalidConfigurationException e) {
            report = ConfigFiles.message("bukkit.yml", e);
        }
        check(
                report != null
                        && report.startsWith("Could not load bukkit.yml: it is no valid YAML (line 4, column ")
                        && report.contains("no world generators"),
                "broken bukkit.yml reported: " + report);
        check(
                ConfigFiles.load(new File("no-such-dir/bukkit.yml"))
                        .getKeys(false)
                        .isEmpty(),
                "missing file read as empty");
    }

    /**
     * #709: every plugin message path keeps colours, hex colours, bold/italic and click/hover in
     * the JSON sent to players; the console gets them as section-sign codes, hex as {@code §x§r§r§g§g§b§b}
     * (#711, the server log turns them into terminal colours); the default worlds have Paper's
     * names and keys (Chunky prints {@code World.getKey()}, so {@code minecraft:overworld} as on Paper).
     */
    static void messagePaths() throws Throwable {
        // sendMessage(String) / broadcastMessage with section-sign codes (Essentials, most plugins).
        String legacy = Texts.legacyJson(
                "\u00a72[P] \u00a7lbold \u00a7r\u00a7oit \u00a7x\u00a71\u00a72\u00a73\u00a74\u00a75\u00a76hex");
        check(
                legacy.contains("\"dark_green\"")
                        && legacy.contains("\"bold\":true")
                        && legacy.contains("\"italic\":true")
                        && legacy.contains("#123456"),
                "sendMessage(String) keeps colours, styles and hex: " + legacy);
        // ChatColor.translateAlternateColorCodes('&', ...) before sendMessage(String).
        String amp = Texts.legacyJson(org.bukkit.ChatColor.translateAlternateColorCodes('&', "&cred &aok"));
        check(
                amp.contains("\"red\"") && amp.contains("\"green\""),
                "&-codes translated by ChatColor keep colours: " + amp);
        check(Texts.json(Texts.legacy("\u00a7ehi")).contains("\"yellow\""), "broadcastMessage(String) keeps colours");
        // sendMessage(Component): legacy '&' with hex (Chunky), MiniMessage with click/hover (LuckPerms, WorldEdit).
        String chunky = Texts.json(net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer.builder()
                .character('&')
                .hexColors()
                .build()
                .deserialize("&2chunky &#abcdefhex"));
        check(
                chunky.contains("\"dark_green\"") && chunky.contains("#ABCDEF"),
                "sendMessage(Component) from &-codes: " + chunky);
        String mini = Texts.json(net.kyori.adventure.text.minimessage.MiniMessage.miniMessage()
                .deserialize("<click:run_command:'/help'><hover:show_text:'<red>tip'><b>click</b></hover></click>"
                        + " <#abcdef>hex"));
        check(
                mini.contains("\"click_event\"")
                        && mini.contains("\"run_command\"")
                        && mini.contains("\"hover_event\"")
                        && mini.contains("\"bold\":true")
                        && mini.contains("#ABCDEF"),
                "sendMessage(Component) MiniMessage: " + mini);
        // spigot().sendMessage(BaseComponent) (Bungee chat).
        var bungee = new net.md_5.bungee.api.chat.TextComponent("b");
        bungee.setColor(net.md_5.bungee.api.ChatColor.of("#FF8800"));
        bungee.setItalic(true);
        bungee.setClickEvent(new net.md_5.bungee.api.chat.ClickEvent(
                net.md_5.bungee.api.chat.ClickEvent.Action.OPEN_URL, "https://example.org"));
        bungee.setHoverEvent(new net.md_5.bungee.api.chat.HoverEvent(
                net.md_5.bungee.api.chat.HoverEvent.Action.SHOW_TEXT,
                new net.md_5.bungee.api.chat.hover.content.Text("tip")));
        String bj = Texts.json(Texts.bungee(bungee));
        check(
                bj.contains("#FF8800")
                        && bj.contains("\"italic\":true")
                        && bj.contains("\"open_url\"")
                        && bj.contains("\"hover_event\""),
                "spigot().sendMessage(BaseComponent) keeps style and events: " + bj);
        // Console (#711): colours and hex as section-sign codes, also through ComponentLogger.
        String console = Texts.console(net.kyori.adventure.text.minimessage.MiniMessage.miniMessage()
                .deserialize("<dark_green>[P] <b>bold</b> <#abcdef>hex"));
        check(
                console.contains("\u00a72[P] ")
                        && console.contains("\u00a7lbold")
                        && console.contains("\u00a7x\u00a7a\u00a7b\u00a7c\u00a7d\u00a7e\u00a7fhex"),
                "console colours: " + console);
        Class<?> loggers = net.kyori.adventure.text.logger.slf4j.ComponentLoggerProvider.class;
        check(
                java.util.ServiceLoader.load(
                                        net.kyori.adventure.text.logger.slf4j.ComponentLoggerProvider.class,
                                        loggers.getClassLoader())
                                .findFirst()
                                .orElse(null)
                        instanceof Texts.ConsoleLoggers,
                "ComponentLogger serializes through the layer's console serializer");
        // Default world names and keys as on Paper.
        String[][] worlds = {
            {"minecraft:overworld", "world"},
            {"minecraft:the_nether", "world_nether"},
            {"minecraft:the_end", "world_the_end"},
            {"minecraft:mining", "mining"}
        };
        for (String[] w : worlds) {
            // mining: an extra world of its own folder
            VWorld world = (VWorld) VWorld.NEW.invokeExact(0, w[0], VWorld.defaultName(w[0], w[1].equals("mining")));
            check(
                    world.getName().equals(w[1]) && world.getKey().toString().equals(w[0]),
                    "world " + w[0] + " is named " + w[1]);
        }
    }

    /**
     * #730: compost chances from Vanilla's providers, item JSON, registry key sets and tags, the
     * scheduler's refused BukkitRunnable overloads, effects of a type, and that the other new
     * methods are implemented (they read the server's data).
     */
    static void apiGaps730() throws Throwable {
        String provider =
                "{\"type\":\"minecraft:number_dispatcher\",\"cases\":[{\"condition\":{\"type\":\"minecraft:match_block\","
                    + "\"blocks\":\"minecraft:composter\",\"state\":{\"level\":\"0\"}},\"value\":1}],\"default\":{\"type\":"
                    + "\"minecraft:weighted_list\",\"distribution\":[{\"data\":1,\"weight\":30},{\"data\":0,\"weight\":70}]}}";
        check(
                Math.abs(ItemDefaults.chance(com.google.gson.JsonParser.parseString(provider)) - 0.3f) < 1e-6
                        && ItemDefaults.chance(com.google.gson.JsonParser.parseString("1")) == 1f
                        && ItemDefaults.chance(
                                        com.google.gson.JsonParser.parseString("{\"type\":\"constant\",\"value\":0}"))
                                == 0f,
                "compost chance of Vanilla's providers (low: 0.3, always_add_one: 1)");
        Object nbt = Snbt.parse(
                "{id:\"minecraft:stone\",count:2,components:{\"minecraft:custom_data\":{u:[I;1,2,3,4],f:1.5d,b:1b}}}");
        com.google.gson.JsonElement json = Snbt.json(nbt);
        check(
                json.getAsJsonObject()
                                .getAsJsonObject("components")
                                .getAsJsonObject("minecraft:custom_data")
                                .getAsJsonArray("u")
                                .size()
                        == 4,
                "int arrays as JSON arrays: " + json);
        check(
                Snbt.write(Snbt.fromJson(json))
                        .equals(
                                "{id:\"minecraft:stone\",count:2,components:{\"minecraft:custom_data\":{u:[1,2,3,4],f:1.5d,b:true}}}"),
                "item JSON back to SNBT: " + Snbt.write(Snbt.fromJson(json)));
        var keys = io.papermc.paper.registry.set.RegistrySet.keySet(
                io.papermc.paper.registry.RegistryKey.ITEM,
                io.papermc.paper.registry.TypedKey.create(
                        io.papermc.paper.registry.RegistryKey.ITEM, net.kyori.adventure.key.Key.key("stick")));
        var tagCtor = Class.forName("org.openbukkit.registry.VRegistry$RegistryTag")
                .getDeclaredConstructor(
                        io.papermc.paper.registry.RegistryKey.class,
                        io.papermc.paper.registry.tag.TagKey.class,
                        java.util.List.class);
        tagCtor.setAccessible(true);
        var tag = (io.papermc.paper.registry.tag.Tag<?>) tagCtor.newInstance(
                io.papermc.paper.registry.RegistryKey.ITEM,
                io.papermc.paper.registry.tag.TagKey.create(
                        io.papermc.paper.registry.RegistryKey.ITEM, "minecraft:test"),
                java.util.List.copyOf(keys.values()));
        @SuppressWarnings({"unchecked", "rawtypes"})
        boolean holds = ((io.papermc.paper.registry.tag.Tag) tag)
                .contains(keys.values().iterator().next());
        check(
                holds && tag.tagKey().key().asString().equals("minecraft:test") && tag.size() == 1,
                "registry tags hold their entries' keys");
        org.bukkit.scheduler.BukkitRunnable runnable = new org.bukkit.scheduler.BukkitRunnable() {
            @Override
            public void run() {}
        };
        boolean refused;
        try {
            Layer.server.getScheduler().runTaskTimer(null, runnable, 0L, 1L);
            refused = false;
        } catch (UnsupportedOperationException e) {
            refused = "Use BukkitRunnable#runTaskTimer(Plugin, long, long)".equals(e.getMessage());
        }
        check(refused, "BukkitScheduler's BukkitRunnable overloads refuse as on Paper");
        Class<?> effect = Impl.of(Class.forName("org.openbukkit.registry.KeyedClasses$Effect"));
        var ctor = effect.getDeclaredConstructor(org.bukkit.NamespacedKey.class, String.class);
        ctor.setAccessible(true);
        var speed = (org.bukkit.potion.PotionEffectType)
                ctor.newInstance(org.bukkit.NamespacedKey.minecraft("speed"), "effect.minecraft.speed");
        var heal = (org.bukkit.potion.PotionEffectType) ctor.newInstance(
                org.bukkit.NamespacedKey.minecraft("instant_health"), "effect.minecraft.instant_health");
        check(
                speed.createEffect(200, 1).getDuration() == 200
                        && speed.createEffect(200, 1).getAmplifier() == 1
                        && heal.createEffect(200, 0).getDuration() == 1,
                "PotionEffectType.createEffect (instant effects: 1 tick)");
        String[][] implemented = {
            {
                "org.openbukkit.registry.VItemType",
                "isFuel",
                "getBurnDuration",
                "getCompostChance",
                "getDefaultData",
                "hasDefaultData",
                "getDefaultDataTypes",
                "getItemMetaClass",
                "getCreativeCategory"
            },
            {"org.openbukkit.registry.VBlockType", "isInteractable"},
            {
                "org.openbukkit.registry.KeyedClasses$Ench",
                "displayName",
                "description",
                "getSupportedItems",
                "getPrimaryItems",
                "getExclusiveWith"
            },
            {"org.openbukkit.registry.KeyedClasses$Instrument", "getDuration", "getRange", "getSound", "description"},
            {"org.openbukkit.registry.KeyedClasses$Struct", "getStructureType"},
            {"org.openbukkit.VInventoryView", "setProperty"},
            {"org.openbukkit.VUnsafe", "serializeItemAsJson", "deserializeItemFromJson"},
            {"org.openbukkit.VTileMachines$VSpawner", "getCreatureTypeName", "setCreatureTypeByName"},
        };
        for (String[] c : implemented) {
            Class<?> type = Class.forName(c[0]);
            for (int i = 1; i < c.length; i++) {
                String name = c[i];
                // Declared methods only: the supertypes of block states reference Mojang's classes, absent here.
                check(
                        java.util.Arrays.stream(type.getDeclaredMethods())
                                .anyMatch(m -> m.getName().equals(name)
                                        && !java.lang.reflect.Modifier.isAbstract(m.getModifiers())),
                        c[0] + "." + name + " is implemented");
            }
        }
        for (String name : new String[] {"restart", "reloadPermissions"}) {
            check(
                    !java.lang.reflect.Modifier.isAbstract(
                            VServerPaper.class.getDeclaredMethod(name).getModifiers()),
                    "Server." + name + " is implemented");
        }
        check(
                !java.lang.reflect.Modifier.isAbstract(VPlayerGaps.class
                        .getDeclaredMethod("setSendViewDistance", int.class)
                        .getModifiers()),
                "Player.setSendViewDistance is implemented");
    }

    /**
     * #736: the mob states of entities 1.12 and the built-in registry facts of data 1.5 reach the
     * server; what the layer answers itself (guardian kinds, Paper's refused legacy setters).
     */
    @SuppressWarnings("deprecation")
    static void apiGaps736(VWorld world) throws Throwable {
        var fox = (org.bukkit.entity.Fox) VEntity.create(world, UUID.randomUUID(), org.bukkit.entity.EntityType.FOX);
        var cat = (org.bukkit.entity.Cat) VEntity.create(world, UUID.randomUUID(), org.bukkit.entity.EntityType.CAT);
        var wolf = (org.bukkit.entity.Wolf) VEntity.create(world, UUID.randomUUID(), org.bukkit.entity.EntityType.WOLF);
        var bee = (org.bukkit.entity.Bee) VEntity.create(world, UUID.randomUUID(), org.bukkit.entity.EntityType.BEE);
        var witch =
                (org.bukkit.entity.Witch) VEntity.create(world, UUID.randomUUID(), org.bukkit.entity.EntityType.WITCH);
        var panda =
                (org.bukkit.entity.Panda) VEntity.create(world, UUID.randomUUID(), org.bukkit.entity.EntityType.PANDA);
        var creaking = (org.bukkit.entity.Creaking)
                VEntity.create(world, UUID.randomUUID(), org.bukkit.entity.EntityType.CREAKING);
        var armadillo = (org.bukkit.entity.Armadillo)
                VEntity.create(world, UUID.randomUUID(), org.bukkit.entity.EntityType.ARMADILLO);
        var cod = (io.papermc.paper.entity.SchoolableFish)
                VEntity.create(world, UUID.randomUUID(), org.bukkit.entity.EntityType.COD);
        var trident = (org.bukkit.entity.Trident)
                VEntity.create(world, UUID.randomUUID(), org.bukkit.entity.EntityType.TRIDENT);
        var bolt = (org.bukkit.entity.LightningStrike)
                VEntity.create(world, UUID.randomUUID(), org.bukkit.entity.EntityType.LIGHTNING_BOLT);
        var guardian = (org.bukkit.entity.Guardian)
                VEntity.create(world, UUID.randomUUID(), org.bukkit.entity.EntityType.GUARDIAN);
        var elder = (org.bukkit.entity.Guardian)
                VEntity.create(world, UUID.randomUUID(), org.bukkit.entity.EntityType.ELDER_GUARDIAN);
        var endermite = (org.bukkit.entity.Endermite)
                VEntity.create(world, UUID.randomUUID(), org.bukkit.entity.EntityType.ENDERMITE);
        var skeleton = (org.bukkit.entity.Skeleton)
                VEntity.create(world, UUID.randomUUID(), org.bukkit.entity.EntityType.SKELETON);
        var horse =
                (org.bukkit.entity.Horse) VEntity.create(world, UUID.randomUUID(), org.bukkit.entity.EntityType.HORSE);
        check(
                SelfTest.wired(fox::isInterested)
                        && SelfTest.wired(() -> fox.setLeaping(true))
                        && SelfTest.wired(cat::isLyingDown)
                        && SelfTest.wired(wolf::isWet)
                        && SelfTest.wired(bee::isRolling)
                        && SelfTest.wired(witch::isDrinkingPotion)
                        && SelfTest.wired(panda::getUnhappyTicks)
                        && SelfTest.wired(creaking::isActive)
                        && SelfTest.wired(armadillo::rollUp)
                        && SelfTest.wired(cod::getSchoolSize)
                        && SelfTest.wired(guardian::isMoving)
                        && SelfTest.wired(trident::getLoyaltyLevel)
                        && SelfTest.wired(bolt::getFlashCount),
                "mob states reach entities 1.12");
        check(
                !guardian.isElder()
                        && elder.isElder()
                        && guardian.getLaserDuration() == 80
                        && elder.getLaserDuration() == 60
                        && SelfTest.refuses(() -> guardian.setElder(true), UnsupportedOperationException.class),
                "guardian kinds are entity types, laser durations as Vanilla");
        endermite.setPlayerSpawned(true);
        check(
                !endermite.isPlayerSpawned()
                        && SelfTest.refuses(
                                () -> skeleton.setSkeletonType(org.bukkit.entity.Skeleton.SkeletonType.WITHER),
                                UnsupportedOperationException.class)
                        && SelfTest.refuses(
                                () -> horse.setVariant(org.bukkit.entity.Horse.Variant.MULE),
                                UnsupportedOperationException.class)
                        && SelfTest.refuses(() -> trident.setLoyaltyLevel(128), IllegalArgumentException.class),
                "Paper's legacy entity setters refuse, trident loyalty range");
        Class<?> effect = Impl.of(Class.forName("org.openbukkit.registry.KeyedClasses$Effect"));
        var ctor = effect.getDeclaredConstructor(org.bukkit.NamespacedKey.class, String.class);
        ctor.setAccessible(true);
        var speed = (org.bukkit.potion.PotionEffectType)
                ctor.newInstance(org.bukkit.NamespacedKey.minecraft("speed"), "effect.minecraft.speed");
        check(
                SelfTest.wired(speed::getColor) && SelfTest.wired(speed::getEffectAttributes),
                "mob effect facts reach data 1.5");
        String[][] implemented = {
            {"org.openbukkit.VMenuViews$Loom", "getSelectablePatterns"},
            {"org.openbukkit.VMenuViews$Stonecutter", "getRecipes", "getRecipeAmount"},
            {"org.openbukkit.registry.KeyedClasses$Rule", "getDefaultValue"},
            {"org.openbukkit.registry.KeyedClasses$Event", "getRange", "getVibrationLevel"},
        };
        for (String[] c : implemented) {
            Class<?> type = Class.forName(c[0], false, SelfTest.class.getClassLoader());
            for (int i = 1; i < c.length; i++) {
                String name = c[i];
                check(
                        java.util.Arrays.stream(type.getMethods())
                                .anyMatch(m -> m.getName().equals(name)
                                        && !java.lang.reflect.Modifier.isAbstract(m.getModifiers())),
                        c[0] + "." + name + " is implemented");
            }
        }
    }

    /** Part D of #550: player borders, enchantment levels, and the new block data, boss bar and piston methods. */
    static void apiPartD() throws ReflectiveOperationException {
        var border = new VPlayerBorders.Virtual();
        check(
                border.getWorld() == null
                        && border.getSize() == border.getMaxSize()
                        && border.getWarningTimeTicks() == 300
                        && border.getWarningTime() == 15
                        && border.getDamageAmount() == 0.2,
                "a player border starts as Vanilla's");
        border.setCenter(10, -10);
        border.setSize(20);
        check(
                border.isInside(new org.bukkit.Location(null, 0, 64, -10))
                        && !border.isInside(new org.bukkit.Location(null, 20, 64, -10))
                        && border.getCenter().getX() == 10,
                "a player border: min inclusive, max exclusive, in every world");
        boolean refused = false;
        try {
            border.setSize(0.5);
        } catch (IllegalArgumentException e) {
            refused = true;
        }
        border.reset();
        check(
                refused
                        && border.getSize() == border.getMaxSize()
                        && border.getCenter().getX() == 0,
                "a player border's limits and reset");
        var json = com.google.gson.JsonParser.parseString(
                        "[{\"type\":\"minecraft:levels_squared\",\"added\":1},{\"type\":\"linear\",\"base\":2,\"per_level_above_first\":3},"
                            + "{\"type\":\"minecraft:clamped\",\"value\":{\"type\":\"linear\",\"base\":1,\"per_level_above_first\":4},\"min\":0,\"max\":6},"
                            + "{\"type\":\"minecraft:lookup\",\"values\":[1,5],\"fallback\":9},4]")
                .getAsJsonArray();
        check(
                BlockFacts.levelValue(json.get(0), 3) == 10
                        && BlockFacts.levelValue(json.get(1), 3) == 8
                        && BlockFacts.levelValue(json.get(2), 3) == 6
                        && BlockFacts.levelValue(json.get(3), 2) == 5
                        && BlockFacts.levelValue(json.get(3), 3) == 9
                        && BlockFacts.levelValue(json.get(4), 7) == 4,
                "Vanilla's level-based values (Efficiency's mining speed)");
        check(BlockFacts.destroySpeed(null, 0, true) == 1.0f, "no tool breaks at speed 1");
        Class<?> data = VBlockData.class;
        for (String m : new String[] {"isFaceSturdy", "isSupported", "getCollisionShape", "getDestroySpeed"}) {
            check(
                    java.util.Arrays.stream(data.getDeclaredMethods())
                            .anyMatch(x ->
                                    x.getName().equals(m) && !java.lang.reflect.Modifier.isAbstract(x.getModifiers())),
                    "BlockData." + m + " is implemented");
        }
        check(
                VEntityMonsters.KWither.class.getMethod("getBossBar").isDefault()
                        && VEntityState.KEnderDragon.class
                                .getMethod("getBossBar")
                                .isDefault(),
                "Boss.getBossBar of withers and dragons");
        check(
                io.papermc.paper.block.MovingPiston.class.isAssignableFrom(VMovingPiston.class)
                        && !java.lang.reflect.Modifier.isAbstract(
                                VMovingPiston.class.getMethod("getDirection").getModifiers()),
                "moving pistons are block states");
        check(
                !java.lang.reflect.Modifier.isAbstract(
                                BlockProperties.class.getMethod("getInstrument").getModifiers())
                        && !java.lang.reflect.Modifier.isAbstract(BlockProperties.class
                                .getMethod("getPotentSulfurState")
                                .getModifiers()),
                "note block instruments and potent sulfur states");
    }

    /** Block facts (#550): faces as the plugin ABI numbers them, collision shapes relative to the block. */
    static void blockFacts() {
        check(
                BlockFacts.face(org.bukkit.block.BlockFace.DOWN) == 0
                        && BlockFacts.face(org.bukkit.block.BlockFace.EAST) == 5
                        && BlockFacts.face(org.bukkit.block.BlockFace.SELF) == -1,
                "block faces in Vanilla's direction order");
        var shape = new BlockFacts.Shape(java.util.List.of(new org.bukkit.util.BoundingBox(0, 0, 0, 1, 0.5, 1)));
        check(
                shape.overlaps(new org.bukkit.util.BoundingBox(0.2, 0.2, 0.2, 0.4, 0.4, 0.4))
                        && !shape.overlaps(new org.bukkit.util.BoundingBox(0.2, 0.6, 0.2, 0.4, 0.9, 0.4)),
                "collision shape overlaps");
        shape.getBoundingBoxes().iterator().next().expand(1);
        check(shape.getBoundingBoxes().iterator().next().getMaxY() == 0.5, "collision shape hands out copies");
    }

    /**
     * Plugin menus (#549): the window type of each inventory type and the click types and
     * actions as Paper derives them (the inventory types themselves need the server's registries).
     */
    static void menus() {
        check(
                VCustomInventory.menuType("CHEST", 54).equals("minecraft:generic_9x6")
                        && VCustomInventory.menuType("CHEST", 9).equals("minecraft:generic_9x1")
                        && VCustomInventory.menuType("BARREL", 27).equals("minecraft:generic_9x3")
                        && VCustomInventory.menuType("ENDER_CHEST", 27).equals("minecraft:generic_9x3")
                        && VCustomInventory.menuType("PLAYER", 41).equals("minecraft:generic_9x5")
                        && VCustomInventory.menuType("HOPPER", 5).equals("minecraft:hopper")
                        && VCustomInventory.menuType("DROPPER", 9).equals("minecraft:generic_3x3")
                        && VCustomInventory.menuType("SHULKER_BOX", 27).equals("minecraft:shulker_box"),
                "window type of plugin inventories");
        check(
                WorldEvents.clickType(org.openbukkit.abi.SoulEvents.click.PICKUP, 0, 3)
                                == org.bukkit.event.inventory.ClickType.LEFT
                        && WorldEvents.clickType(org.openbukkit.abi.SoulEvents.click.PICKUP, 1, 3)
                                == org.bukkit.event.inventory.ClickType.RIGHT
                        && WorldEvents.clickType(org.openbukkit.abi.SoulEvents.click.PICKUP, 0, -999)
                                == org.bukkit.event.inventory.ClickType.WINDOW_BORDER_LEFT
                        && WorldEvents.clickType(org.openbukkit.abi.SoulEvents.click.QUICK_MOVE, 0, 3)
                                == org.bukkit.event.inventory.ClickType.SHIFT_LEFT
                        && WorldEvents.clickType(org.openbukkit.abi.SoulEvents.click.SWAP, 4, 3)
                                == org.bukkit.event.inventory.ClickType.NUMBER_KEY
                        && WorldEvents.clickType(org.openbukkit.abi.SoulEvents.click.SWAP, 40, 3)
                                == org.bukkit.event.inventory.ClickType.SWAP_OFFHAND
                        && WorldEvents.clickType(org.openbukkit.abi.SoulEvents.click.THROW, 1, 3)
                                == org.bukkit.event.inventory.ClickType.CONTROL_DROP
                        && WorldEvents.clickType(org.openbukkit.abi.SoulEvents.click.PICKUP_ALL, 0, 3)
                                == org.bukkit.event.inventory.ClickType.DOUBLE_CLICK
                        && WorldEvents.clickType(org.openbukkit.abi.SoulEvents.click.CLONE, 2, 3)
                                == org.bukkit.event.inventory.ClickType.MIDDLE,
                "click types of menu clicks");
        check(
                WorldEvents.action(org.bukkit.event.inventory.ClickType.LEFT, null, null, 3)
                                == org.bukkit.event.inventory.InventoryAction.NOTHING
                        && WorldEvents.action(org.bukkit.event.inventory.ClickType.NUMBER_KEY, null, null, 3)
                                == org.bukkit.event.inventory.InventoryAction.HOTBAR_SWAP
                        && WorldEvents.action(org.bukkit.event.inventory.ClickType.SHIFT_LEFT, null, null, 3)
                                == org.bukkit.event.inventory.InventoryAction.NOTHING
                        && WorldEvents.action(org.bukkit.event.inventory.ClickType.DOUBLE_CLICK, null, null, 3)
                                == org.bukkit.event.inventory.InventoryAction.COLLECT_TO_CURSOR,
                "click actions of empty slots");
    }

    /** Map canvases (#550): unset pixels show what earlier renderers drew; text draws pixels. */
    static void mapCanvases() {
        VMapCanvas canvas = new VMapCanvas(null);
        canvas.setPixel(1, 0, (byte) 34);
        byte[] image = new byte[128 * 128];
        image[0] = 12;
        canvas.drawOnto(image);
        check(image[0] == 12 && image[1] == 34 && canvas.getPixel(0, 0) == -1, "map canvas draws only its own pixels");
        canvas.drawText(0, 10, org.bukkit.map.MinecraftFont.Font, "Hi");
        int drawn = 0;
        for (int y = 10; y < 20; y++) {
            for (int x = 0; x < 20; x++) {
                drawn += canvas.getPixel(x, y) == org.bukkit.map.MapPalette.DARK_GRAY ? 1 : 0;
            }
        }
        check(drawn > 5, "map canvas draws text");
        java.util.Map<String, Object> components = new java.util.LinkedHashMap<>();
        components.put("minecraft:lore", java.util.List.of());
        VUnsafe.parseComponents("[custom_name='{\"text\":\"x\"}', !lore, minecraft:max_stack_size=5]", components);
        check(
                components.get("minecraft:max_stack_size").equals(5)
                        && components.containsKey("!minecraft:lore")
                        && !components.containsKey("minecraft:lore")
                        && components.containsKey("minecraft:custom_name"),
                "item components in the item argument's syntax");
    }

    /** Typed views of server menus (#550): every method of their view interface is implemented. */
    static void menuViews() {
        java.util.Map<String, Class<?>> views = java.util.Map.of(
                "minecraft:anvil",
                org.bukkit.inventory.view.AnvilView.class,
                "minecraft:beacon",
                org.bukkit.inventory.view.BeaconView.class,
                "minecraft:brewing_stand",
                org.bukkit.inventory.view.BrewingStandView.class,
                "minecraft:crafter_3x3",
                org.bukkit.inventory.view.CrafterView.class,
                "minecraft:enchantment",
                org.bukkit.inventory.view.EnchantmentView.class,
                "minecraft:smoker",
                org.bukkit.inventory.view.FurnaceView.class,
                "minecraft:lectern",
                org.bukkit.inventory.view.LecternView.class,
                "minecraft:loom",
                org.bukkit.inventory.view.LoomView.class,
                "minecraft:merchant",
                org.bukkit.inventory.view.MerchantView.class,
                "minecraft:stonecutter",
                org.bukkit.inventory.view.StonecutterView.class);
        java.util.Set<String> open = java.util.Set.of("getSelectablePatterns", "getRecipes", "getRecipeAmount");
        for (var e : views.entrySet()) {
            Class<?> c = VMenuViews.viewClass(e.getKey());
            check(c != null && e.getValue().isAssignableFrom(c), e.getKey() + " has its typed view");
            for (java.lang.reflect.Method m : e.getValue().getDeclaredMethods()) {
                if (m.isDefault() || open.contains(m.getName())) {
                    continue;
                }
                try {
                    var impl = c.getMethod(m.getName(), m.getParameterTypes());
                    check(
                            !java.lang.reflect.Modifier.isAbstract(impl.getModifiers()),
                            e.getValue().getSimpleName() + "." + m.getName() + " is implemented");
                } catch (NoSuchMethodException x) {
                    check(false, e.getValue().getSimpleName() + "." + m.getName() + " is implemented");
                }
            }
        }
        check(VMenuViews.viewClass("minecraft:generic_9x3") == null, "chests have the plain view");
        check(
                org.bukkit.inventory.AnvilInventory.class.isAssignableFrom(VMenuViews.AnvilSlots.class),
                "anvil slots are an AnvilInventory");
        check(
                Integer.valueOf(org.openbukkit.abi.SoulEvents.event.ANVIL_PREPARE)
                        .equals(Events.KINDS.get("org/bukkit/event/inventory/PrepareAnvilEvent")),
                "PrepareAnvilEvent comes from the anvil");
    }

    /** Menu types (#550): the view classes and which menus plugins may build. */
    static void menuTypes(Player player) {
        var chest = VMenuTypes.create(org.bukkit.NamespacedKey.minecraft("generic_9x3"));
        var anvil = VMenuTypes.create(org.bukkit.NamespacedKey.minecraft("anvil"));
        var furnace = VMenuTypes.create(org.bukkit.NamespacedKey.minecraft("furnace"));
        check(
                anvil.getInventoryViewClass() == org.bukkit.inventory.view.AnvilView.class
                        && chest.getInventoryViewClass() == org.bukkit.inventory.InventoryView.class
                        && anvil.typed(org.bukkit.inventory.view.AnvilView.class) == anvil
                        && chest.typed() == chest
                        && anvil.equals(VMenuTypes.create(org.bukkit.NamespacedKey.minecraft("anvil"))),
                "menu type classes");
        try {
            chest.typed(org.bukkit.inventory.view.AnvilView.class);
            check(false, "a chest is no anvil");
        } catch (IllegalArgumentException expected) {
            check(true, "a chest is no anvil");
        }
        // Building views needs InventoryType, which needs the server's registries: only the type mapping here.
        check(
                VMenuTypes.workstation("anvil").equals("container.repair")
                        && VMenuTypes.workstation("furnace") == null
                        && VMenuTypes.workstation("generic_9x3") == null,
                "workstations plugins may open");
        try {
            furnace.create(player, net.kyori.adventure.text.Component.empty());
            check(false, "plugins cannot make furnace menus");
        } catch (UnsupportedOperationException expected) {
            check(true, "plugins cannot make furnace menus");
        }
    }

    /** Registry entry builders of the data-driven registries (#550) as Vanilla's data pack JSON. */
    static void registryBuilders() {
        var painting = (io.papermc.paper.registry.data.PaintingVariantRegistryEntry.Builder)
                RegistryBuilders.of(io.papermc.paper.registry.RegistryKey.PAINTING_VARIANT);
        painting.width(2)
                .height(1)
                .assetId(net.kyori.adventure.key.Key.key("test:wave"))
                .title(net.kyori.adventure.text.Component.text("Wave"));
        check(
                ((RegistryEntries.Builder) painting)
                                .json()
                                .toString()
                                .equals("{\"width\":2,\"height\":1,\"asset_id\":\"test:wave\",\"title\":\"Wave\"}")
                        && painting.width() == 2
                        && painting.author() == null,
                "painting variant JSON: " + ((RegistryEntries.Builder) painting).json());
        var damage = (io.papermc.paper.registry.data.DamageTypeRegistryEntry.Builder)
                RegistryBuilders.of(io.papermc.paper.registry.RegistryKey.DAMAGE_TYPE);
        damage.messageId("zap")
                .exhaustion(0.1F)
                .damageScaling(org.bukkit.damage.DamageScaling.ALWAYS)
                .deathMessageType(org.bukkit.damage.DeathMessageType.FALL_VARIANTS)
                .damageEffect(org.bukkit.damage.DamageEffect.THORNS);
        check(
                ((RegistryEntries.Builder) damage)
                                .json()
                                .toString()
                                .equals(
                                        "{\"message_id\":\"zap\",\"exhaustion\":0.1,\"scaling\":\"always\",\"death_message_type\":\"fall_variants\",\"effects\":\"thorns\"}")
                        && damage.damageScaling() == org.bukkit.damage.DamageScaling.ALWAYS
                        && damage.damageEffect() == org.bukkit.damage.DamageEffect.THORNS,
                "damage type JSON");
        var wolf = (io.papermc.paper.registry.data.WolfVariantRegistryEntry.Builder)
                RegistryBuilders.of(io.papermc.paper.registry.RegistryKey.WOLF_VARIANT);
        wolf.wildClientTextureAsset(io.papermc.paper.registry.data.client.ClientTextureAsset.clientTextureAsset(
                        "test:entity/wolf/w"))
                .babyTameClientTextureAsset(io.papermc.paper.registry.data.client.ClientTextureAsset.clientTextureAsset(
                        "test:entity/wolf/t"));
        check(
                ((RegistryEntries.Builder) wolf)
                                .json()
                                .toString()
                                .equals(
                                        "{\"assets\":{\"wild\":\"test:entity/wolf/w\"},\"baby_assets\":{\"tame\":\"test:entity/wolf/t\"}}")
                        && wolf.wildClientTextureAsset().identifier().asString().equals("test:entity/wolf/w"),
                "wolf variant JSON");
        var song = (io.papermc.paper.registry.data.JukeboxSongRegistryEntry.Builder)
                RegistryBuilders.of(io.papermc.paper.registry.RegistryKey.JUKEBOX_SONG);
        song.soundEvent(io.papermc.paper.registry.TypedKey.create(
                        io.papermc.paper.registry.RegistryKey.SOUND_EVENT, "test:song"))
                .lengthInSeconds(12)
                .comparatorOutput(3);
        check(
                ((RegistryEntries.Builder) song)
                                .json()
                                .toString()
                                .equals(
                                        "{\"sound_event\":\"test:song\",\"length_in_seconds\":12.0,\"comparator_output\":3}")
                        && song.soundEvent()
                                instanceof io.papermc.paper.registry.holder.RegistryHolder.Reference<?, ?> ref
                        && ref.key().key().asString().equals("test:song"),
                "jukebox song JSON");
        var horn = (io.papermc.paper.registry.data.InstrumentRegistryEntry.Builder)
                RegistryBuilders.of(io.papermc.paper.registry.RegistryKey.INSTRUMENT);
        horn.soundEvent(f -> f.empty()
                        .location(net.kyori.adventure.key.Key.key("test:horn"))
                        .fixedRange(64.0F))
                .duration(7)
                .range(256);
        check(
                ((RegistryEntries.Builder) horn)
                        .json()
                        .toString()
                        .equals(
                                "{\"sound_event\":{\"sound_id\":\"test:horn\",\"range\":64.0},\"use_duration\":7.0,\"range\":256.0}"),
                "instrument with an inline sound event");
        var timeline = (io.papermc.paper.registry.data.TimelineRegistryEntry.Builder)
                RegistryBuilders.of(io.papermc.paper.registry.RegistryKey.TIMELINE);
        timeline.periodTicks(24000)
                .addTimeMarker(net.kyori.adventure.key.Key.key("test:dawn"), 0, false)
                .addTimeMarker(net.kyori.adventure.key.Key.key("test:noon"), 6000, true);
        check(
                timeline.timeMarkers()
                                .get(net.kyori.adventure.key.Key.key("test:noon"))
                                .showInCommands()
                        && timeline.timeMarkers()
                                        .get(net.kyori.adventure.key.Key.key("test:dawn"))
                                        .ticks()
                                == 0
                        && timeline.periodTicks().getAsInt() == 24000
                        && timeline.clearPeriodTicks().periodTicks().isEmpty(),
                "timeline markers");
        check(
                RegistryBuilders.of(io.papermc.paper.registry.RegistryKey.GAME_EVENT) == null,
                "built-in registries take no entries");
    }

    /** Structure templates (#550): Vanilla's transforms, binary NBT and the template file format. */
    static void structures() throws java.io.IOException {
        var cw = org.bukkit.block.structure.StructureRotation.CLOCKWISE_90;
        var none = org.bukkit.block.structure.Mirror.NONE;
        check(
                java.util.Arrays.equals(VStructures.transform(2, 5, none, cw), new int[] {-5, 2})
                        && java.util.Arrays.equals(
                                VStructures.transform(
                                        2,
                                        5,
                                        org.bukkit.block.structure.Mirror.LEFT_RIGHT,
                                        org.bukkit.block.structure.StructureRotation.NONE),
                                new int[] {2, -5})
                        && java.util.Arrays.equals(
                                VStructures.transform(
                                        2,
                                        5,
                                        org.bukkit.block.structure.Mirror.FRONT_BACK,
                                        org.bukkit.block.structure.StructureRotation.COUNTERCLOCKWISE_90),
                                new int[] {5, 2})
                        && java.util.Arrays.equals(
                                VStructures.transform(0.25, 0.5, none, cw), new double[] {0.5, 0.25}),
                "structure transforms as Vanilla's");
        java.util.Map<String, Object> nbt = new java.util.LinkedHashMap<>(Snbt.compound(
                "{a:1b,b:2s,c:3,d:4L,e:1.5f,f:2.5d,g:\"x\",h:[1,2],i:{j:[B;1b,2b]},k:[I;7],l:[L;8L],m:[]}"));
        check(
                Snbt.write(BinaryNbt.read(BinaryNbt.write(nbt))).equals(Snbt.write(nbt)),
                "binary NBT written and read back");
        var manager = Layer.server.getStructureManager();
        org.bukkit.structure.Structure s = manager.createStructure();
        check(
                s.getSize().equals(new org.bukkit.util.BlockVector(0, 0, 0))
                        && s.getPaletteCount() == 0
                        && s.getEntityCount() == 0,
                "a new structure is empty");
        var key = new org.bukkit.NamespacedKey("test", "pdc");
        s.getPersistentDataContainer().set(key, org.bukkit.persistence.PersistentDataType.STRING, "v");
        var bytes = new java.io.ByteArrayOutputStream();
        manager.saveStructure(bytes, s);
        org.bukkit.structure.Structure back =
                manager.loadStructure(new java.io.ByteArrayInputStream(bytes.toByteArray()));
        check(
                "v".equals(back.getPersistentDataContainer().get(key, org.bukkit.persistence.PersistentDataType.STRING))
                        && back.getPaletteCount() == 1
                        && back.getPalettes().get(0).getBlockCount() == 0,
                "structure files keep the persistent data");
        java.util.Map<String, Object> file = Snbt.compound("{size:[2,1,3],palette:[],blocks:[],"
                + "entities:[{pos:[0.5d,0.0d,1.5d],blockPos:[0,0,1],nbt:{id:\"minecraft:pig\"}}],DataVersion:1}");
        var loaded = VStructures.load(file);
        check(
                loaded.getSize().equals(new org.bukkit.util.BlockVector(2, 1, 3))
                        && loaded.getEntityCount() == 1
                        && Snbt.write(VStructures.save(loaded).get("entities"))
                                .equals(Snbt.write(file.get("entities"))),
                "structure template entities as Vanilla saves them");
        check(
                manager.registerStructure(key, s) == null
                        && manager.getStructure(key) == s
                        && manager.unregisterStructure(key) == s
                        && manager.getStructures().isEmpty(),
                "registered structures");
        check(
                manager.getStructureFile(key)
                        .getPath()
                        .endsWith(java.nio.file.Path.of("generated", "test", "structures", "pdc.nbt")
                                .toString()),
                "structure files under generated/<namespace>/structures");
    }

    /**
     * The server's structures, ping, tab completion, cookie and chat type calls (events 1.30,
     * structures 1.0, players 1.16): without a server every path stays the layer's own, and the
     * values handed to the server are as it reads them.
     */
    static void serverCalls() throws NoSuchMethodException {
        check(
                !StructuresApi.on()
                        && !ServerStateEvents.NATIVE
                        && !ServerPing.supported()
                        && !TabCompletes.subscribe()
                        && !VPlayerGaps.Cookies.NATIVE,
                "without the server's calls the layer keeps its own paths");
        check(
                TabCompletes.start("/give @p di") == "/give @p ".length()
                        && TabCompletes.start("/msg \u00e4\u00f6 x") == 10
                        && TabCompletes.start("/gi") == 0,
                "tab completions replace the last word, in bytes");
        var plain = com.destroystokyo.paper.event.server.AsyncTabCompleteEvent.Completion.completion("a");
        var tip = com.destroystokyo.paper.event.server.AsyncTabCompleteEvent.Completion.completion(
                "b", net.kyori.adventure.text.Component.text("tip"));
        check(
                TabCompletes.json(java.util.List.of(plain, tip)).startsWith("[\"a\",{\"text\":\"b\",\"tooltip\":")
                        && TabCompletes.json(java.util.List.of(plain, tip)).contains("tip"),
                "tab completions as the server reads them");
        var host = ServerPing.virtualHost("play.example:25566");
        check(
                host != null
                        && host.getHostString().equals("play.example")
                        && host.getPort() == 25566
                        && ServerPing.virtualHost("") == null
                        && ServerPing.virtualHost("nohost") == null,
                "ping virtual host from host:port");
        check(
                !java.lang.reflect.Modifier.isAbstract(VPlayerDisplay.class
                                .getMethod(
                                        "sendMessage",
                                        net.kyori.adventure.text.Component.class,
                                        net.kyori.adventure.chat.ChatType.Bound.class)
                                .getModifiers())
                        && VPlayerDisplay.class
                                        .getMethod(
                                                "deleteMessage", net.kyori.adventure.chat.SignedMessage.Signature.class)
                                        .getDeclaringClass()
                                == VPlayerDisplay.class,
                "players send chat of a chat type and delete signed messages");
    }

    /** Per-player features (#543): the Player methods of players 1.4 are implemented, none left to the stub. */
    static void playerFeatures() throws NoSuchMethodException {
        check(VPlayerFakes.class.isAssignableFrom(VPlayer.class), "players implement the per-player features");
        Class<?> p = VPlayerFakes.class;
        java.util.List<java.lang.reflect.Method> methods = java.util.List.of(
                p.getMethod("sendBlockChange", org.bukkit.Location.class, org.bukkit.block.data.BlockData.class),
                p.getMethod("sendMultiBlockChange", java.util.Map.class),
                p.getMethod(
                        "sendSignChange",
                        org.bukkit.Location.class,
                        java.util.List.class,
                        org.bukkit.DyeColor.class,
                        boolean.class),
                p.getMethod(
                        "sendSignChange",
                        org.bukkit.Location.class,
                        String[].class,
                        org.bukkit.DyeColor.class,
                        boolean.class),
                p.getMethod("sendEquipmentChange", org.bukkit.entity.LivingEntity.class, java.util.Map.class),
                p.getMethod("getCooldown", org.bukkit.Material.class),
                p.getMethod("setCooldown", org.bukkit.inventory.ItemStack.class, int.class),
                p.getMethod("getCooldown", net.kyori.adventure.key.Key.class),
                p.getMethod("openBook", org.bukkit.inventory.ItemStack.class),
                p.getMethod("openSign", org.bukkit.block.Sign.class, org.bukkit.block.sign.Side.class),
                p.getMethod("openVirtualSign", io.papermc.paper.math.Position.class, org.bukkit.block.sign.Side.class),
                VPlayerMore.class.getMethod(
                        "addResourcePack",
                        java.util.UUID.class,
                        String.class,
                        byte[].class,
                        String.class,
                        boolean.class));
        for (java.lang.reflect.Method m : methods) {
            check(
                    !java.lang.reflect.Modifier.isAbstract(m.getModifiers()),
                    "Player." + m.getName() + " is implemented");
        }
    }

    /** Plugin scoreboards (#529): objectives, scores, display slots, teams; text as network NBT. */
    static void scoreboards() {
        check(
                org.bukkit.scoreboard.Criteria.DUMMY.getName().equals("dummy")
                        && org.bukkit.scoreboard.Criteria.HEALTH.isReadOnly()
                        && org.bukkit.scoreboard.Criteria.HEALTH.getDefaultRenderType()
                                == org.bukkit.scoreboard.RenderType.HEARTS
                        && org.bukkit.scoreboard.Criteria.create("dummy") == org.bukkit.scoreboard.Criteria.DUMMY,
                "scoreboard criteria");
        org.bukkit.scoreboard.Scoreboard board =
                Layer.server.getScoreboardManager().getNewScoreboard();
        check(
                board != Layer.server.getScoreboardManager().getMainScoreboard()
                        && board != Layer.server.getScoreboardManager().getNewScoreboard(),
                "new scoreboards are their own");
        var side = board.registerNewObjective(
                "side", org.bukkit.scoreboard.Criteria.DUMMY, net.kyori.adventure.text.Component.text("Title"));
        try {
            board.registerNewObjective("side", "dummy", "again");
            check(false, "duplicate objective is rejected");
        } catch (IllegalArgumentException e) {
            check(true, "duplicate objective is rejected");
        }
        side.setDisplaySlot(org.bukkit.scoreboard.DisplaySlot.SIDEBAR);
        side.getScore("line").setScore(7);
        side.getScore("other").customName(net.kyori.adventure.text.Component.text("x"));
        check(
                board.getObjective(org.bukkit.scoreboard.DisplaySlot.SIDEBAR) == side
                        && side.getDisplaySlot() == org.bukkit.scoreboard.DisplaySlot.SIDEBAR
                        && side.getScore("line").getScore() == 7
                        && side.getScore("line").isScoreSet()
                        && !side.getScore("none").isScoreSet()
                        && side.getScore("other").getScore() == 0
                        && board.getEntries().equals(java.util.Set.of("line", "other"))
                        && board.getScores("line").size() == 1
                        && board.getObjectivesByCriteria("dummy").contains(side),
                "objective scores and display slot");
        side.setDisplaySlot(org.bukkit.scoreboard.DisplaySlot.BELOW_NAME);
        board.resetScores("line");
        check(
                board.getObjective(org.bukkit.scoreboard.DisplaySlot.SIDEBAR) == null
                        && board.getObjective(org.bukkit.scoreboard.DisplaySlot.BELOW_NAME) == side
                        && !side.getScore("line").isScoreSet(),
                "display slot moves, scores reset");
        side.unregister();
        try {
            side.getName();
            check(false, "unregistered objective throws");
        } catch (IllegalStateException e) {
            check(
                    board.getObjectives().isEmpty()
                            && board.getObjective(org.bukkit.scoreboard.DisplaySlot.BELOW_NAME) == null,
                    "unregistered objective throws and leaves its slot");
        }
        var red = board.registerNewTeam("red");
        var blue = board.registerNewTeam("blue");
        red.addEntry("Alex");
        blue.addEntry("Alex");
        red.setOption(
                org.bukkit.scoreboard.Team.Option.NAME_TAG_VISIBILITY,
                org.bukkit.scoreboard.Team.OptionStatus.FOR_OTHER_TEAMS);
        red.setColor(org.bukkit.ChatColor.RED);
        check(
                board.getEntryTeam("Alex") == blue
                        && !red.hasEntry("Alex")
                        && blue.getSize() == 1
                        && red.getColor() == org.bukkit.ChatColor.RED
                        && red.getNameTagVisibility() == org.bukkit.scoreboard.NameTagVisibility.HIDE_FOR_OWN_TEAM,
                "team entries move between teams, options");
        check(
                blue.removeEntry("Alex") && !blue.removeEntry("Alex") && board.getEntryTeam("Alex") == null,
                "team entry removal");
        ClientPackets.Buf b = new ClientPackets.Buf().component(net.kyori.adventure.text.Component.text("a"));
        check(java.util.Arrays.equals(b.out.toByteArray(), new byte[] {8, 0, 1, 'a'}), "plain text as an NBT string");
        b = new ClientPackets.Buf()
                .component(
                        net.kyori.adventure.text.Component.text("a", net.kyori.adventure.text.format.NamedTextColor.RED)
                                .append(net.kyori.adventure.text.Component.text("b")));
        byte[] nbt = b.out.toByteArray();
        check(
                nbt[0] == 10
                        && nbt[nbt.length - 1] == 0
                        && new String(nbt, java.nio.charset.StandardCharsets.UTF_8).contains("red"),
                "styled text as an NBT compound");
    }

    /** Block states of block entities (#529): the kind by block entity type, its data as the snapshot. */
    static void blockStates() throws Throwable {
        VWorld world = (VWorld) VWorld.NEW.invokeExact(0, "minecraft:overworld", "world");
        java.util.function.Function<String, java.util.Map<String, Object>> nbt = s -> Snbt.compound(s);
        var sign = VTileKinds.of(
                world,
                0,
                64,
                0,
                1,
                nbt.apply(
                        "{id:\"minecraft:sign\",front_text:{messages:[\"a\",{text:\"b\"},\"\",\"\"],color:\"red\",has_glowing_text:1b},is_waxed:0b}"));
        check(
                sign instanceof org.bukkit.block.Sign s
                        && !(sign instanceof org.bukkit.block.HangingSign)
                        && s.getSide(org.bukkit.block.sign.Side.FRONT)
                                .getLine(1)
                                .equals("b")
                        && s.getSide(org.bukkit.block.sign.Side.FRONT).isGlowingText()
                        && s.getSide(org.bukkit.block.sign.Side.FRONT).getColor() == org.bukkit.DyeColor.RED
                        && s.getSide(org.bukkit.block.sign.Side.BACK).getLine(0).isEmpty()
                        && !s.isWaxed(),
                "sign state reads both sides");
        var front = ((org.bukkit.block.Sign) sign).getSide(org.bukkit.block.sign.Side.FRONT);
        front.line(3, net.kyori.adventure.text.Component.text("d"));
        check(front.getLine(3).equals("d") && front.getLine(0).equals("a"), "sign line change keeps the other lines");
        check(
                VTileKinds.of(world, 0, 64, 0, 1, nbt.apply("{id:\"minecraft:hanging_sign\"}"))
                        instanceof org.bukkit.block.HangingSign,
                "hanging sign state");
        var spawner = (org.bukkit.block.CreatureSpawner)
                VTileKinds.of(
                        world,
                        0,
                        64,
                        0,
                        1,
                        nbt.apply(
                                "{id:\"minecraft:mob_spawner\",Delay:20s,MinSpawnDelay:200s,MaxSpawnDelay:800s,SpawnCount:4s}"));
        spawner.setMaxSpawnDelay(400);
        spawner.setSpawnCount(2);
        check(
                spawner.getMaxSpawnDelay() == 400 && spawner.getSpawnCount() == 2 && spawner.getMinSpawnDelay() == 200,
                "spawner timing");
        try {
            spawner.setMinSpawnDelay(500);
            check(false, "spawner rejects a minimum above the maximum");
        } catch (IllegalArgumentException e) {
            check(true, "spawner rejects a minimum above the maximum");
        }
        var chest = VTileKinds.of(world, 0, 64, 0, 1, nbt.apply("{id:\"minecraft:chest\",Items:[]}"));
        var barrel = VTileKinds.of(world, 0, 64, 0, 1, nbt.apply("{id:\"minecraft:barrel\",Items:[]}"));
        var furnace = VTileKinds.of(
                world, 0, 64, 0, 1, nbt.apply("{id:\"minecraft:blast_furnace\",cooking_total_time:100s}"));
        check(
                chest instanceof org.bukkit.block.Chest
                        && barrel instanceof org.bukkit.block.Barrel
                        && furnace instanceof org.bukkit.block.BlastFurnace f
                        && f.getCookTimeTotal() == 100,
                "container states");
        // The inventories' types need the server's registries (InventoryType names menu types): their
        // classes are generated here, with each kind's slots.
        check(
                org.bukkit.inventory.FurnaceInventory.class.isAssignableFrom(
                                Impl.of(VBlockInventory.class, InventorySlots.Furnace.class))
                        && org.bukkit.inventory.BrewerInventory.class.isAssignableFrom(
                                Impl.of(VBlockInventory.class, InventorySlots.Brewer.class))
                        && org.bukkit.inventory.DoubleChestInventory.class.isAssignableFrom(
                                Impl.of(VContainerState.VDoubleChest.class))
                        && org.bukkit.inventory.CraftingInventory.class.isAssignableFrom(
                                Impl.of(VMenuInventory.class, InventorySlots.Crafting.class)),
                "block and menu inventory classes");
        check(
                org.bukkit.inventory.view.AnvilView.class.isAssignableFrom(Impl.of(VMenuViews.Anvil.class))
                        && org.bukkit.inventory.view.EnchantmentView.class.isAssignableFrom(
                                Impl.of(VMenuViews.Enchanting.class))
                        && org.bukkit.inventory.view.MerchantView.class.isAssignableFrom(
                                Impl.of(VMenuViews.Merchants.class))
                        && org.bukkit.inventory.CraftingInventory.class.isAssignableFrom(
                                Impl.of(VMenuViews.PreparedCrafting.class))
                        && VMenuViews.resultSlot(org.bukkit.event.inventory.InventoryType.SMITHING) == 3,
                "typed menu views (#581)");
        var hopper = (org.bukkit.block.Hopper)
                VTileKinds.of(world, 0, 64, 0, 1, nbt.apply("{id:\"minecraft:hopper\",TransferCooldown:3}"));
        hopper.setLock("key");
        check(
                hopper.getTransferCooldown() == 3
                        && hopper.isLocked()
                        && hopper.getLock().equals("key"),
                "hopper cooldown and lock");
        var structure = (org.bukkit.block.Structure)
                VTileKinds.of(
                        world,
                        0,
                        64,
                        0,
                        1,
                        nbt.apply(
                                "{id:\"minecraft:structure_block\",name:\"a:b\",sizeX:3,sizeY:4,sizeZ:5,mode:\"SAVE\",integrity:0.5f}"));
        check(
                structure.getStructureName().equals("a:b")
                        && structure.getStructureSize().getBlockY() == 4
                        && structure.getUsageMode() == org.bukkit.block.structure.UsageMode.SAVE
                        && structure.getIntegrity() == 0.5f,
                "structure block state");
        var campfire = (org.bukkit.block.Campfire) VTileKinds.of(
                world,
                0,
                64,
                0,
                1,
                nbt.apply("{id:\"minecraft:campfire\",CookingTimes:[I;1,2,3,4],CookingTotalTimes:[I;5,6,7,8]}"));
        campfire.setCookTime(0, 9);
        check(
                campfire.getCookTime(0) == 9 && campfire.getCookTime(3) == 4 && campfire.getCookTimeTotal(1) == 6,
                "campfire cooking times");
        var command = (org.bukkit.block.CommandBlock) VTileKinds.of(
                world, 0, 64, 0, 1, nbt.apply("{id:\"minecraft:command_block\",Command:\"say hi\",SuccessCount:2}"));
        check(
                command.getCommand().equals("say hi")
                        && command.getName().equals("@")
                        && command.getSuccessCount() == 2,
                "command block state");
        check(
                VTileKinds.of(world, 0, 64, 0, 1, nbt.apply("{id:\"minecraft:ender_chest\"}"))
                                instanceof org.bukkit.block.EnderChest
                        && !(VTileKinds.of(world, 0, 64, 0, 1, nbt.apply("{id:\"minecraft:unknown\"}"))
                                instanceof org.bukkit.block.Container),
                "other block entities");
    }

    /** Vaults, trial spawners and conduits over their block entity data (#529). */
    static void trialBlocks() throws Throwable {
        VWorld world = (VWorld) VWorld.NEW.invokeExact(0, "minecraft:overworld", "world");
        var vault = (org.bukkit.block.Vault) VTileKinds.of(
                world,
                0,
                64,
                0,
                1,
                Snbt.compound(
                        "{id:\"minecraft:vault\",config:{activation_range:3.0d,deactivation_range:5.0d,loot_table:\"minecraft:a\"},"
                            + "server_data:{rewarded_players:[[I;1,2,3,4]],state_updating_resumes_at:7L}}"));
        java.util.UUID alex = new java.util.UUID(5, 6);
        check(
                vault.getActivationRange() == 3
                        && vault.getDeactivationRange() == 5
                        && vault.getNextStateUpdateTime() == 7
                        && vault.hasRewardedPlayer(new java.util.UUID(1L << 32 | 2, 3L << 32 | 4)),
                "vault config and server data");
        check(
                vault.addRewardedPlayer(alex)
                        && !vault.addRewardedPlayer(alex)
                        && vault.getRewardedPlayers().size() == 2
                        && vault.removeRewardedPlayer(alex)
                        && !vault.hasRewardedPlayer(alex),
                "vault rewarded players");
        vault.setDeactivationRange(6);
        try {
            vault.setActivationRange(7);
            check(false, "vault activation range above the deactivation range throws");
        } catch (IllegalArgumentException e) {
            check(vault.getActivationRange() == 3 && vault.getDeactivationRange() == 6, "vault ranges stay ordered");
        }
        var plain =
                (org.bukkit.block.Vault) VTileKinds.of(world, 0, 64, 0, 1, Snbt.compound("{id:\"minecraft:vault\"}"));
        check(
                plain.getActivationRange() == 4
                        && plain.getDeactivationRange() == 4.5
                        && plain.getConnectedPlayers().isEmpty(),
                "vault without config has Vanilla's default");
        var copy = vault.copy();
        check(
                copy instanceof org.bukkit.block.Vault v
                        && v.getDeactivationRange() == 6
                        && !copy.isPlaced()
                        && !copy.update(true),
                "a copied state is unplaced");
        var spawner = (org.bukkit.block.TrialSpawner)
                VTileKinds.of(
                        world,
                        0,
                        64,
                        0,
                        1,
                        Snbt.compound(
                                "{id:\"minecraft:trial_spawner\",normal_config:{total_mobs:10.0f,ticks_between_spawn:20},cooldown_ends_at:5L}"));
        var normal = spawner.getNormalConfiguration();
        normal.setBaseSimultaneousEntities(3);
        check(
                spawner.getCooldownEnd() == 5
                        && spawner.getRequiredPlayerRange() == 14
                        && spawner.getCooldownLength() == 36000
                        && normal.getBaseSpawnsBeforeCooldown() == 10
                        && normal.getBaseSimultaneousEntities() == 3
                        && normal.getAdditionalSimultaneousEntities() == 1
                        && normal.getDelay() == 20,
                "trial spawner timing and inline configuration");
        var conduit = (org.bukkit.block.Conduit)
                VTileKinds.of(world, 0, 64, 0, 1, Snbt.compound("{id:\"minecraft:conduit\"}"));
        check(
                !conduit.setTarget(null)
                        && conduit.getHuntingArea().getMinY() == 56
                        && conduit.getHuntingArea().getMaxX() == 9,
                "conduit target and hunting area");
        check(
                VTrialBlocks.nbtOf(com.google.gson.JsonParser.parseString("{\"a\":1,\"b\":1.5,\"c\":[2.0]}"))
                        .equals(java.util.Map.of("a", 1, "b", 1.5, "c", java.util.List.of(2.0))),
                "data pack JSON as NBT");
    }
}
