# SPDX-License-Identifier: Apache-2.0
"""The scenarios of scripts/scenario_test.py: per plugin its core features as players and admins
use them. Step syntax: see scenario_test.py. Bot a (pt00000) is op, bot b (pt00001) is not; both
are in creative mode on a smooth stone platform at y 199 from (-4, -4) to (8, 4), a at
(0.5, 200, 0.5), b at (3.5, 200, 0.5). Plugin names as on Hangar or Modrinth (catalogue titles).
"mask": regular expressions replaced by "#" in recorded texts (random or timing values).
"drop": regular expressions of chat and console lines left out (lines only timing produces).
"reference_gap": why a plugin of the scenario cannot run on the Paper reference (the plugin's own
incompatibility with that Minecraft version, or a Paper bug, see gap_when). Only while Paper really leaves a plugin disabled or
unloaded: then the Soulshale side runs alone (it must start, its bots join, every plugin enables,
no probe answers an error, no errors only it logs), status no-reference. Otherwise the scenario
compares as usual.
"gap_when": [<label>, <regex>]: the reference_gap holds while Paper's recorded result of <label>
(as JSON) matches <regex>, instead of while Paper leaves a plugin disabled (Paper runs the plugin
but does something wrong).
"unsupported": {"why", "log"}: the plugin refuses this Minecraft version on every server (its own
version check). While both servers leave it disabled and both logs match "log", nothing can be
compared: status unsupported.
"deviations": {<label>: {"why", "expect": [<regex>, ...]}}: results where Soulshale deliberately
differs from Paper (Paper's behaviour is a bug there): the label is not compared with Paper, its
Soulshale result (as JSON) must match every regex instead.
The suite re-tests every scenario with a reference_gap or unsupported against the newest Paper
build and plugin versions when they are newer than the pins (scenario_test.py --suite; only the
hangar and modrinth pins are looked up, url and build pins are renewed by hand); it fails once the
marker no longer holds there.
"""

NUMBERS = [r"\d+(\.\d+)?"]

SKRIPT = """command /sktest [<text>]:
\ttrigger:
\t\tsend "hello %player% arg %arg-1%" to player
\t\tadd 1 to {scen::count}
\t\tsend "count %{scen::count}%" to player
\t\tgive player 3 diamond
\t\tset block at location(5, 205, 0, world "world") to gold block

on break of stone:
\tsend "no breaking %event-block%" to player
\tcancel event
"""

PANEL = """title: '&3Scenario Menu'
type: inventory
rows: 3
layout:
  11:
    - prize
  15:
    - info
items:
  prize:
    material: DIAMOND
    name: '&bPrize'
    left-click:
      commands:
        - '[console] say clicked in the menu'
        - '[give] DIAMOND 2'
        - '[close]'
  info:
    material: PAPER
    name: '&7Info'
"""

SCENARIOS = [
    {"name": "Baseline (no plugins)", "plugins": [], "steps": [
        "a /give pt00001 diamond 5", "a /tp pt00001 6.5 200 2.5", "wait 1",
        "probe give player pt00001", "b hello from b", "chat chat",
        "con setblock 2 200 2 stone", "b !dig 2 200 2", "wait 1", "probe dig blocks world 2 200 2 2 200 2",
        # Paper lists the players newest first, Vanilla (and Soulshale) in join order.
        "run list list", "chat end",
        # A plugin's own thread reads positions (voice chat plugins on their UDP thread).
        "probe near thread_pos pt00001", "con tp pt00001 300.5 200 0.5", "wait 1", "probe far thread_pos pt00001",
    ], "mask": [r"(?<=online: ).*"]},
    {"name": "EssentialsX", "plugins": ["EssentialsX", "Vault"], "mask": [r"\d+ seconds?"], "steps": [
        "a /sethome base", "con tp pt00000 20.5 200 20.5", "a /home base", "wait 2",
        "probe home player pt00000", "chat homes",
        "con eco give pt00001 100", "wait 1", "probe bal_b bal pt00001",
        "b /pay pt00000 25", "wait 1", "probe bal_a bal pt00000", "probe bal_b2 bal pt00001",
        "run balance balance pt00001", "chat pay",
        "a /give pt00001 diamond 5", "a /i iron_ingot 3", "wait 1",
        "probe inv_b player pt00001", "probe inv_a player pt00000", "chat give",
        "b /msg pt00000 hello there", "a /r back to you", "chat msg",
        "a /gamemode survival", "a /fly", "a /heal", "wait 1", "probe gm player pt00000", "chat gm",
        "a /tphere pt00001", "wait 1", "probe tphere player pt00001", "chat tphere",
        "b /sethome", "b /balance", "chat nonop",
        "a /nick Tester", "wait 1", "probe nick player pt00000", "chat nick",
        "a /broadcast Hello everyone", "chat broadcast",
        "run seen seen pt00001",
        # /top reads the height map of generated terrain away from the platform.
        "con tp pt00000 40.5 120 40.5", "wait 2", "a /top", "wait 2", "probe top player pt00000", "chat top",
    ]},
    {"name": "EssentialsX Chat", "plugins": ["EssentialsX", "EssentialsX Chat", "Vault", "LuckPerms"], "steps": [
        "con lp group default meta setprefix 1 [Member]", "wait 2",
        "b hello world", "wait 1", "chat format",
        "a /me waves", "chat me",
    ]},
    {"name": "LuckPerms", "plugins": ["LuckPerms"], "steps": [
        "con lp creategroup vip", "con lp group vip permission set scen.node true",
        "con lp user pt00001 parent add vip", "wait 2",
        "probe perm_node perm pt00001 scen.node", "probe perm_other perm pt00001 scen.other",
        "con lp group vip permission set scen.other true", "wait 2", "probe perm_other2 perm pt00001 scen.other",
        "con lp user pt00001 permission set scen.denied false", "wait 1",
        "probe perm_denied perm pt00001 scen.denied",
        "con lp group default permission set scen.wild.* true", "wait 2", "probe perm_wild perm pt00001 scen.wild.x",
        "run groups lp listgroups", "run info lp user pt00001 permission info",
        "b /lp", "chat nonop",
        "a /lp user pt00001 meta setprefix 10 [VIP]", "wait 2", "chat op_lp",
        "run meta lp user pt00001 meta info",
    ]},
    {"name": "WorldEdit", "plugins": ["WorldEdit"], "steps": [
        "a //pos1 0,205,5", "a //pos2 2,207,7", "a //set stone", "wait 1",
        "probe set blocks world 0 205 5 2 207 7",
        "a //replace stone oak_planks", "wait 1", "probe replace blocks world 0 205 5 2 207 7",
        "a //walls glass", "wait 1", "probe walls blocks world 0 205 5 2 207 7",
        "a //undo", "a //undo", "wait 1", "probe undo blocks world 0 205 5 2 207 7",
        "a //size", "a //count stone", "chat edits",
        "a //copy", "con tp pt00000 10.5 200 0.5", "a //paste", "wait 1",
        "probe paste blocks world 10 205 5 12 207 7", "chat paste",
        "a //sphere stone 2", "wait 1", "probe sphere blocks world 8 198 -2 12 202 2",
        "a //wand", "wait 1", "probe wand player pt00000", "chat sphere",
        # A chest with its items copied and pasted (block entity data read and written).
        "con setblock 0 205 -3 chest[facing=south]", "con item replace block 0 205 -3 container.4 with diamond 9",
        "con tp pt00000 0.5 200 0.5", "a //pos1 0,205,-3", "a //pos2 0,205,-3", "a //copy",
        "con tp pt00000 0.5 200 3.5", "a //paste", "wait 1",
        "probe chest blocks world 0 205 0 0 205 0", "run chest_items data get block 0 205 0 Items",
    ]},
    {"name": "FastAsyncWorldEdit", "plugins": ["FastAsyncWorldEdit"], "drop": [r"[\d.]+s elapsed"], "steps": [
        "a //pos1 0,205,5", "a //pos2 2,207,7", "a //set stone", "wait 6",
        "probe set blocks world 0 205 5 2 207 7",
        "a //replace stone oak_planks", "wait 6", "probe replace blocks world 0 205 5 2 207 7",
        "a //undo", "wait 6", "probe undo blocks world 0 205 5 2 207 7",
        "a //size", "chat edits",
        "a //copy", "wait 3", "con tp pt00000 10.5 200 0.5", "a //paste", "wait 6",
        "probe paste blocks world 10 205 5 12 207 7", "chat paste",
    ]},
    {"name": "WorldGuard", "plugins": ["WorldEdit", "WorldGuard"], "drop": [r"background saved"], "steps": [
        "con fill 10 200 10 14 200 14 stone",
        "a //pos1 10,190,10", "a //pos2 14,220,14", "a /rg define scenregion", "wait 1",
        "con tp pt00001 12.5 201 12.5", "wait 1", "b !dig 11 200 11", "wait 1",
        "probe denied blocks world 11 200 11 11 200 11", "chat denied",
        "a /rg addmember scenregion pt00001", "wait 1", "b !dig 13 200 13", "wait 1",
        "probe member blocks world 13 200 13 13 200 13", "chat member",
        "a /rg flag scenregion greeting Welcome to the region", "con tp pt00001 20.5 201 20.5", "wait 1",
        "con tp pt00001 12.5 201 12.5", "wait 2", "chat greeting",
        "a /rg list", "run info rg info scenregion -w world", "chat list",
    ]},
    # The spawn of the default world is set on the platform first: Vanilla's own spawn height
    # varies from start to start (trees of neighbouring chunks decorate in thread order).
    {"name": "Multiverse-Core", "plugins": ["Multiverse-Core"], "steps": [
        "a /mv setspawn", "wait 1",
        "con mv create scenworld normal -s 7", "wait 30", "probe worlds worlds",
        "con mv tp pt00000 scenworld", "wait 3", "probe tp player pt00000",
        "run list mv list", "a /mv tp world", "wait 2", "probe back player pt00000", "chat tp_chat",
    ]},
    # Worlds creates its worlds through Paper's ServerLevel constructor and the server's level
    # methods (Mojang's classes); a world of its key worlds:scen is named worlds_scen, and the
    # list shows the loaded worlds by their dimension folders (World.getWorldPath).
    {"name": "Worlds", "plugins": ["Worlds"], "steps": [
        "run create world create scen type flat", "wait 20", "probe worlds worlds",
        "run list world list", "a /world teleport worlds:scen", "wait 3", "probe tp player pt00000", "chat tp",
    ]},
    {"name": "PlaceholderAPI", "plugins": ["PlaceholderAPI"], "steps": [
        "con papi ecloud download Player", "wait 10", "con papi reload", "wait 5",
        "probe player papi pt00000 %player_name%|%player_gamemode%|%player_world%|%player_x%|%player_y%|"
        "%player_health%|%player_is_op%|%player_food_level%",
        "run parse papi parse pt00000 %player_name% is in %player_world%", "run list papi list",
    ]},
    {"name": "Skript", "plugins": ["Skript"], "files": {"plugins/Skript/scripts/scenario.sk": SKRIPT}, "steps": [
        "wait 3", "a /sktest foo", "wait 1", "a /sktest bar", "wait 1",
        "probe inv player pt00000", "probe gold blocks world 5 205 0 5 205 0", "chat command",
        "con setblock 3 201 2 stone", "b !dig 3 201 2", "wait 1",
        "probe stone blocks world 3 201 2 3 201 2", "chat event",
    ]},
    {"name": "Chunky", "plugins": ["Chunky"], "mask": [r"\d+(\.\d+)?%", r"\d+(\.\d+)? cps", r"ETA: .*"], "steps": [
        "run world chunky world world", "run center chunky center 1000 1000", "run radius chunky radius 40",
        "probe before generated world 60 60 64 64", "con chunky start", "wait 45", "probe generated generated world 60 60 64 64",
        "run selection chunky selection",
    ]},
    {"name": "GSit", "plugins": ["GSit"], "steps": [
        "a /sit", "wait 1", "probe sit player pt00000", "chat sit",
        "b /sit", "wait 1", "probe sit_b player pt00001", "chat sit_b",
        "a /lay", "wait 1", "probe lay player pt00000", "chat lay",
    ]},
    # The default header animates (a typed greeting, time and date in turn): those parts are masked.
    {"name": "TAB", "plugins": ["TAB"], "mask": NUMBERS + [r">>.*<<", r"\|\| .*"], "steps": [
        "con tab reload", "wait 5", "chat tab", "view tab", "probe list player pt00000",
    ]},
    {"name": "GriefPrevention", "plugins": ["GriefPrevention"], "steps": [
        "con fill 15 199 -6 27 199 6 stone", "con acb pt00000 2000",
        "con tp pt00000 21.5 200 0.5", "wait 1", "a /claim 5", "wait 1",
        "con tp pt00001 22.5 200 2.5", "wait 1", "b !dig 21 199 1", "wait 1",
        "probe denied blocks world 21 199 1 21 199 1", "chat denied",
        "a /trust pt00001", "wait 1", "b !dig 23 199 3", "wait 1",
        "probe trusted blocks world 23 199 3 23 199 3", "a /claimslist", "chat trusted",
    ]},
    {"name": "DecentHolograms", "plugins": ["DecentHolograms"],
     # 2.10.2 has NMS modules up to 26.3 only.
     "unsupported": {"why": "DecentHolograms 2.10.2 has no support for Minecraft 26.4 and disables itself",
                     "log": r"Unsupported server version"},
     "steps": [
        "a /dh create scenholo &aHello World", "wait 1", "a /dh line add scenholo 1 Second line", "wait 1",
        "run list dh list", "chat out",
    ]},
    {"name": "FancyNpcs", "plugins": ["FancyNpcs"], "steps": [
        "a /npc create scennpc", "wait 1", "a /npc list", "a /npc info scennpc", "chat out",
        "a /give pt00000 diamond_chestplate", "wait 1", "a /npc equipment scennpc set chest @hand", "wait 1",
        "con tp pt00000 2.5 200 2.5", "wait 1", "a /npc move_here scennpc", "wait 1",
        "a /npc rotate scennpc 90 10", "a /npc turn_to_player scennpc true", "wait 2", "chat edit",
    ]},
    {"name": "HuskHomes", "plugins": ["HuskHomes"], "steps": [
        "wait 3", "a /sethome h1", "wait 4", "con tp pt00000 30.5 200 0.5", "wait 1", "a /home h1", "wait 6",
        "probe home player pt00000", "chat home",
        "a /setwarp w1", "wait 1", "a /warplist", "chat warp",
        "a /tpa pt00001", "wait 1", "b /tpaccept", "wait 5", "probe tpa player pt00000", "chat tpa",
    ]},
    {"name": "ViaVersion", "plugins": ["ViaVersion"], "steps": [
        "run list viaversion list", "a /viaversion list", "chat out",
    ]},
    {"name": "Maintenance", "plugins": ["Maintenance"], "steps": [
        "con maintenance on", "wait 3", "chat kicked", "motd motd", "run status maintenance status",
        "con maintenance off",
    ]},
    {"name": "LibertyBans", "plugins": ["LibertyBans"], "mask": NUMBERS, "steps": [
        "wait 3", "con ban pt00001 1h Scenario reason", "wait 3", "chat ban", "run banlist banlist",
        "run history history pt00001",
    ]},
    {"name": "MiniMOTD", "plugins": ["MiniMOTD"], "steps": ["motd motd"]},
    # A menu: open it, click the item that runs a console command, gives an item and closes the
    # menu; open it again and close it.
    {"name": "CommandPanels", "plugins": ["CommandPanels"], "files": {"plugins/CommandPanels/panels/scen.yml": PANEL},
     "steps": [
        "a /pa open scen", "wait 2", "probe open player pt00000", "chat open",
        "a !click 11", "wait 2", "probe clicked player pt00000", "chat clicked",
        "a /pa open scen", "wait 2", "a !close", "wait 1", "probe closed player pt00000", "chat closed",
    ]},
    {"name": "SimpleTPA", "plugins": ["SimpleTPA"], "steps": [
        "b /tpa pt00000", "wait 1", "chat request", "a /tpaccept pt00001", "wait 5",
        "probe tpa player pt00001", "chat accept",
        "a /tpahere pt00001", "wait 1", "b /tpdeny pt00000", "wait 1", "chat deny",
    ]},
    {"name": "AxGraves", "plugins": ["AxGraves"], "steps": [
        "con gamemode survival pt00001", "con give pt00001 diamond 3", "wait 1", "con kill pt00001",
        "wait 3", "probe grave entities world 3.5 200 0.5 4", "chat death",
    ]},
    {"name": "LevelledMobs", "plugins": ["LevelledMobs"], "mask": NUMBERS, "steps": [
        "wait 3", "con summon zombie 5 200 -2 {NoAI:1b}", "wait 3", "probe mob entities world 5 200 -2 2",
    ]},
    # More of the most used plugins.
    {"name": "EssentialsX Spawn", "plugins": ["EssentialsX Spawn", "EssentialsX"], "steps": [
        "con tp pt00000 6.5 200 -2.5", "wait 1", "a /setspawn", "wait 1", "con tp pt00000 0.5 200 3.5", "wait 1",
        "a /spawn", "wait 3", "probe spawn player pt00000", "b /spawn", "wait 3", "probe spawn_b player pt00001",
        "chat spawn",
    ]},
    {"name": "InvSee++", "plugins": ["InvSee++"], "steps": [
        "con give pt00001 iron_ingot 7", "wait 1", "a /invsee pt00001", "wait 2", "probe open player pt00000",
        "chat open", "a !close", "wait 1", "b /invsee pt00000", "wait 1", "chat nonop",
    ]},
    {"name": "Vanish", "plugins": ["Vanish"], "steps": [
        "a /vanish", "wait 2", "chat vanish", "a /vanish", "wait 2", "chat unvanish", "b /vanish", "wait 1", "chat nonop",
    ]},
    {"name": "Just TPA", "plugins": ["Just TPA"], "mask": NUMBERS, "steps": [
        "b /tpa pt00000", "wait 1", "chat request", "a /tpaccept", "wait 6", "probe tpa player pt00001", "chat accept",
    ]},
    {"name": "SetHome", "plugins": ["SetHome"], "steps": [
        "a /sethome h1", "wait 1", "con tp pt00000 20.5 200 0.5", "wait 1", "a /home h1", "wait 5",
        "probe home player pt00000", "chat home", "a /listhomes pt00000", "wait 1", "chat list",
    ]},
    {"name": "AuthMe", "plugins": ["AuthMe ReReloaded(Fork)"], "drop": [r"Please, register"], "steps": [
        "b /register Scen4rio!pw Scen4rio!pw", "wait 3", "chat register", "b hello", "wait 1", "chat after",
        "probe b player pt00001",
    ]},
    {"name": "ItemEdit", "plugins": ["ItemEdit"], "steps": [
        "con give pt00000 diamond_sword 1", "wait 1", "a /ie rename &bScenario Blade", "wait 1",
        "a /ie lore add &7first line", "wait 1", "probe item player pt00000", "chat edit",
    ]},
    {"name": "PlayerKits 2", "plugins": ["PlayerKits 2"], "steps": [
        "wait 3", "a /kit create scen", "wait 2", "chat create", "b /kit claim scen", "wait 2", "chat claim",
        "probe kit player pt00001",
    ]},
    {"name": "SmartSpawner", "plugins": ["SmartSpawner"], "steps": [
        "wait 3", "con ss give spawner pt00000 zombie 1", "wait 2", "probe given player pt00000", "chat give",
    ]},
    {"name": "ClearLag++", "plugins": ["ClearLag++"], "mask": NUMBERS, "steps": [
        "con summon item 2 200 -2 {Item:{id:\"minecraft:stone\",count:3}}", "wait 1",
        "con clearlag clear items", "wait 3", "probe items entities world 2 200 -2 3", "chat clear",
    ]},
    {"name": "LifeStealZ", "plugins": ["LifeStealZ"], "steps": [
        "wait 3", "con gamemode survival pt00001", "con kill pt00001", "wait 3", "chat death",
        "a /hearts pt00001", "wait 1", "chat hearts",
    ]},
    # A plugin's bootstrap raises Sharpness to level 10 (RegistryEntryAddEvent) and adds a pot pattern.
    {"name": "Registry entries", "plugins": ["local:registries"], "steps": [
        "probe sharpness registry enchantment minecraft:sharpness",
        "probe pattern registry decorated_pot_pattern openbukkit:probe",
        "a /give pt00000 diamond_sword", "wait 1", "a /enchant pt00000 minecraft:sharpness 10", "wait 1",
        "a /enchant pt00000 minecraft:sharpness 11", "wait 1", "chat enchant",
        "probe sword player pt00000",
    ]},
    # Paper's Player.loadData and saveData: the saved data file read again over the online player.
    {"name": "Player.loadData", "plugins": [], "steps": [
        "con give pt00000 diamond 5", "con give pt00000 iron_sword 1", "con effect give pt00000 speed 600 1",
        "wait 1", "con save-all", "wait 3",
        "con clear pt00000", "con effect clear pt00000", "con tp pt00000 5.5 200 -2.5", "wait 2",
        "probe changed player pt00000",
        "probe load loaddata pt00000", "wait 3", "probe loaded player pt00000",
        "probe none loaddata pt00001", "wait 2", "probe none_b player pt00001",
        # saveData writes the live state at once: cleared after it, loadData brings it back.
        "con give pt00000 gold_ingot 3", "wait 1", "probe saveload saveload pt00000", "wait 3",
        "probe reloaded player pt00000", "chat chat",
    ]},
    # Paper's StructuresLocateEvent around /locate and World.locateNearestStructure: the searches
    # as listeners see them, then cancelled, answered by the listener and narrowed by it.
    {"name": "StructuresLocateEvent", "plugins": [], "steps": [
        "probe mode_pass locate_mode pass",
        "run pass execute positioned 0 200 0 run locate structure minecraft:village_plains",
        "probe api_pass locate world 0 200 0 minecraft:desert_pyramid 50 false",
        "probe seen_pass locate_seen",
        "probe mode_cancel locate_mode cancel",
        "run cancel execute positioned 0 200 0 run locate structure #minecraft:village",
        "probe api_cancel locate world 0 200 0 minecraft:desert_pyramid 50 true",
        "probe seen_cancel locate_seen",
        "probe mode_result locate_mode result",
        "run result execute positioned 0 200 0 run locate structure minecraft:village_plains",
        "probe api_result locate world 0 200 0 minecraft:desert_pyramid 50 false",
        "probe seen_result locate_seen",
        "probe mode_narrow locate_mode narrow",
        "probe api_narrow locate world 0 200 0 minecraft:desert_pyramid 50 false",
        "probe seen_narrow locate_seen",
        "probe mode_end locate_mode pass",
    ]},
    # A world created from a command while 16 compute threads are cold, with a parallel generator
    # that calls back into the server from its chunk steps, getDefaultPopulators and WorldInitEvent
    # inside a synchronized method (plot plugins): no deadlock, no crash, the world loads.
    {"name": "World creation reentrancy", "plugins": ["local:reentrancy"],
     "files": {"soulshale.toml": 'profile = "paper"\n\n[plugins.openbukkit]\nauto-update = false\n\n'
                                 '[performance.threads]\ncompute = 16\n'},
     "drop": [r"[Gg]enerat", r"Preparing", r"took \d+"], "steps": [
        "con reentrancy create reentrant", "wait 20", "probe worlds worlds",
        "run check reentrancy check reentrant",
    ]},
    # Block containers, merchants and block data as plugins use them (local:containers, see its
    # ContainersPlugin): what the plugin reads and what the world holds after the tick (comparator
    # output, /data get), and that nothing is duplicated or lost when a plugin writes a container in
    # the same tick as a click, a shift-click, a hopper, the block breaking or its chunk unloading.
    {"name": "Containers", "plugins": ["local:containers"],
     # Whether a chunk unloads at once differs (Paper keeps it loaded a while); what it holds after counts.
     "drop": [r"[Gg]enerat", r"Preparing", r"ct (reload|unloadwrite): unloaded"], "steps": [
        # A plugin's merchant: the player pays in the menu, takes the result, the plugin sees the use.
        "con give pt00001 emerald 3", "wait 1", "con ct merchant pt00001", "wait 2", "chat merchant",
        "b !click 30", "b !click 0", "wait 1", "b !click 2", "b !click 31", "wait 1",
        "run uses_open ct uses", "b !close", "wait 1", "probe traded player pt00001", "run uses_closed ct uses",
        "con clear pt00001",
        # A chest and its comparator: plugin writes, comparator output after the tick, /data get.
        "con setblock -2 200 -2 chest[facing=south]", "con setblock -2 200 -1 comparator[facing=north]",
        "run put ct put -2 200 -2 0 DIAMOND 64", "wait 1", "run cmp_one data get block -2 200 -1 OutputSignal",
        "run fill ct fill -2 200 -2 DIAMOND 64", "wait 1", "run cmp_full data get block -2 200 -1 OutputSignal",
        "run items_data data get block -2 200 -2 Items[0].count", "run get ct get -2 200 -2",
        "run pdc_near ct pdc -2 200 -2 owner bob",
        "run pdc_near_data data get block -2 200 -2 PublicBukkitValues.\"openbukkitcontainers:owner\"",
        "probe cmp blocks world -2 200 -1 -2 200 -1",
        # Single slots written past the size, cut to the stack size, cleared.
        "run put_big ct put -2 200 -2 1 EMERALD 99", "run put_clear ct put -2 200 -2 0 DIAMOND 0",
        "run put_out ct put -2 200 -2 27 DIAMOND 1",
        # The chest as a structure (block entity data read and written), placed 6 blocks north.
        "run struct ct struct -2 200 -2 -2 200 -2 0 0 -6", "wait 1", "run struct_get ct get -2 200 -8",
        # A double chest: the player's click and shift-click while a plugin moves the clicked stack
        # out in the click event; nothing may be doubled.
        "con setblock 5 200 -2 chest[facing=south,type=right]", "con setblock 6 200 -2 chest[facing=south,type=left]",
        "run dfill ct fill 5 200 -2 DIAMOND 4", "run dtotal ct total DIAMOND 5 200 -2 6 200 -2",
        "con ct guard 5 200 -2", "b !use 5 200 -2 3", "wait 1", "b !click 0", "wait 1", "b !shift 2", "wait 1",
        "b !click 53", "wait 1", "b !close", "con ct guard off", "wait 1",
        "run dtotal_click ct total DIAMOND 5 200 -2 6 200 -2", "run dget ct get 5 200 -2",
        # A hopper pulls from the double chest while the plugin moves an item every tick.
        "con clear pt00001", "con setblock 6 199 -2 hopper[facing=down]",
        "run churn ct churn 5 200 -2 60", "wait 5",
        "run dtotal_churn ct total DIAMOND 5 200 -2 6 200 -2 6 199 -2",
        # Written, broken and written again in one tick: the first write drops, the second is lost.
        "con setblock -2 200 2 chest[facing=north]", "run breakwrite ct breakwrite -2 200 2", "wait 2",
        "run break_diamonds ct total DIAMOND -2 200 2", "run break_emeralds ct total EMERALD -2 200 2",
        "con kill @e[type=item]",
        # Written in the tick its chunk unloads: saved once, read again after loading.
        "run far ct far", "run unloadwrite ct unloadwrite", "wait 2", "run far_get ct get 4000 200 4000",
        # A block's persistent data: set, as /data sees it, kept over unloading and saving.
        "run pdc ct pdc 4000 200 4000 owner alice", "run pdc_get ct pdcget 4000 200 4000",
        "con save-all", "wait 2",
        "run pdc_reload ct reload 4000 200 4000", "wait 2", "run pdc_get2 ct pdcget 4000 200 4000",
        "run unloadwrite2 ct unloadwrite", "wait 2", "run far_get2 ct get 4000 200 4000",
        # A villager's offers set by a plugin, as the entity saves them, changed by a command.
        "run villager ct villager 2 200 -3", "wait 1",
        "run voffers data get entity @e[type=villager,limit=1] Offers.Recipes[0].sell.count",
        "con data modify entity @e[type=villager,limit=1] Offers.Recipes[0].uses set value 2",
        "run vrecipes ct vrecipes",
        # Height maps of the platform and of generated terrain; particles and a sound; known players.
        "run top_platform ct top 0 0", "run top_terrain ct top 40 40",
        "run effects ct effects", "run offline ct offline",
    ]},
    # BlockLocker protects a container with a sign it places and marks (the sign's persistent data).
    {"name": "BlockLocker", "plugins": ["BlockLocker"], "steps": [
        "con setblock 2 200 -2 chest[facing=south]", "con give pt00000 oak_sign 1", "wait 1",
        "a !use 2 200 -2 3", "wait 2", "chat lock",
        "probe sign blocks world 2 200 -1 2 200 -1", "run sign_data data get block 2 200 -1 front_text",
        "run sign_pdc data get block 2 200 -1 PublicBukkitValues",
        "b !use 2 200 -2 3", "wait 2", "probe b_open player pt00001", "chat denied",
    ]},
    # ChestSort sorts a chest's items when a player opens it (reads and writes the container).
    {"name": "ChestSort", "plugins": ["ChestSort", "local:containers"], "steps": [
        "con setblock -2 200 2 chest[facing=north]",
        "con item replace block -2 200 2 container.0 with dirt 5",
        "con item replace block -2 200 2 container.3 with diamond 2",
        "con item replace block -2 200 2 container.7 with dirt 7",
        "con item replace block -2 200 2 container.12 with apple 3",
        "a /sort on", "wait 1", "chat toggle", "a !use -2 200 2 2", "wait 2", "a !close", "wait 1",
        "run sorted ct get -2 200 2",
    ]},
    # The per-player views plugins show through the Bukkit API (a boss bar, a plugin scoreboard
    # with teams, an own world border, one-shot effects) as bot b's client keeps them: after
    # changes, a respawn, a world change and back, hidden again, and after b quits. "view _prelude"
    # forgets what the join brought; the dropped lines are Vanilla's own (bat sounds, block
    # breaking, health and permission updates of the join, respawn and world change).
    # Server calls of Paper's API the server answers itself where it can (structure templates,
    # chat types, the server list ping, tab completion of other commands, harvest and tick events).
    {"name": "Server calls", "plugins": ["local:serverapi"], "steps": [
        "con sa build", "wait 1", "run capture sa capture", "run place sa place", "wait 1",
        "probe source blocks world 0 205 -3 2 207 -1", "probe rotated blocks world 8 205 -3 10 207 -1",
        "probe mirrored blocks world 0 205 8 2 207 10",
        "run vanilla sa vanilla", "wait 1", "probe igloo blocks world 20 205 10 26 209 17",
        "run forget sa forget",
        "con sa chat", "wait 1", "chat chat",
        "view _prelude", "a !tab /time s", "a !tab /weather c", "a !tab /gamemode cr", "wait 2", "view tab",
        "con sa berries", "wait 1", "a !use 1 200 2", "wait 1", "probe bush blocks world 1 200 2 1 200 2",
        "run seen sa seen",
        "motd motd",
    ]},
    {"name": "Client views", "plugins": ["local:clientviews"],
     "drop": [r"view: got level_event (1025|2001) ", r"view: got health 20\.0 food=20 ",
              r"view: got (entity_event (self|other) (3|15|19|22|23|24|28)|experience 0\.00 level=0 total=0)$",
              r"view: got effect( removed)? self 22"],
     "deviations": {
         **{label: {"why": "Paper shows the world's border again after a respawn or a world change while"
                           " getWorldBorder still answers the player's own border; Soulshale keeps showing it",
                    "expect": [r'"pt00001": \[[^]]*view: border center=-20\.0,5\.0 size=80\.0 warning=3 blocks 400',
                               r"view: bar 'Scenario Bar 2' p=0\.25", r"view: objective side 'Side 2'",
                               r"view: team red display='red' prefix='\[R\] ' suffix=' !'", r"^(?!.*violation)"]}
            for label in ("view:respawn", "view:nether", "view:back")},
         "console:players_quit": {"why": "Paper's BossBar.getPlayers still lists a player that quit; Soulshale"
                                          " drops it with the quit",
                                   "expect": [r"bar players: \[\], b online: false"]},
         "view:swing": {"why": "Paper 26.4 sends no animate packet for swingMainHand of a player;"
                               " Soulshale sends Vanilla's swing to the trackers and the player itself",
                        "expect": [r'"pt00000": \[[^]]*view: got animate self action=0',
                                   r'"pt00001": \[[^]]*view: got animate other action=0', r"^(?!.*violation)"]},
     },
     "steps": [
        "view _prelude",
        "con cv bar", "con cv board", "con cv border", "wait 1", "view setup",
        "con cv bar2", "con cv board2", "con cv border2", "wait 1", "view changed",
        "con cv shots", "wait 2", "view shots",
        "con cv swing", "wait 1", "view swing",
        "con kill pt00001", "wait 4", "view respawn",
        "con execute in minecraft:the_nether run tp pt00001 0.5 120 0.5", "wait 4", "view nether",
        "con execute in minecraft:overworld run tp pt00001 3.5 200 0.5", "wait 4", "view back",
        "run players cv players",
        "con cv bordernull", "con cv boardmain", "con cv barhide", "wait 1", "view hidden",
        "con cv bar", "con cv board", "con cv border", "wait 1", "con kick pt00001", "wait 3", "view quit",
        "run players_quit cv players",
    ]},
    # Plugins of their own kind that show per-player views on 26.x: a sidebar, tab list teams and
    # boss bar announcements, as the bots' clients keep them.
    {"name": "DonutScoreboard", "plugins": ["DonutScoreboard"], "mask": NUMBERS,
     "drop": [r"view: got "], "steps": ["view _prelude", "wait 6", "view board", "con kill pt00001", "wait 4", "view respawn"]},
    {"name": "LuckTAB", "plugins": ["LuckTAB"], "mask": NUMBERS + [r"Discord: dc\.gg/paperstream|Vote for rewards: /vote"],
     "drop": [r"view: got "], "steps": ["view _prelude", "wait 6", "view tab", "chat tab"]},
    {"name": "AnnounceBossBarZ", "plugins": ["AnnounceBossBarZ"], "mask": NUMBERS, "files": {
        "plugins/AnnounceBossBarZ/config.yml":
            "announcements:\n  interval: 2\n  display-time: 600\n  random-order: false\n  progress: 0.5\n"
            "  colors:\n    - \"GREEN\"\n  styles:\n    - \"SEGMENTED_10\"\n  messages:\n    - \"&aScenario announcement\"\n"},
     "drop": [r"view: got "], "steps": ["view _prelude", "wait 8", "view bars"]},
    # The fixed set (SUITE) beyond the scenarios above: plot worlds, skins, packets, NPCs and
    # block logs.
    {"name": "PlotSquared", "plugins": ["PlotSquared", "WorldEdit", "Multiverse-Core"], "mask": NUMBERS,
     "reference_gap": "Paper 26.4 ignores the ChunkGenerator of a world a plugin creates (WorldCreator.generator):"
                      " the plot world is Vanilla terrain without plots, the bots drown",
     # No road block (quartz) of PlotSquared's generator around the first plot.
     "gap_when": ["ground", r"^\{(?!.*quartz_block)"],
     "drop": [r"[Gg]enerat", r"Preparing", r"took \d+"], "steps": [
        "con mv create plots normal -s 7 -g PlotSquared", "wait 40", "probe worlds worlds",
        "con mv tp pt00000 plots", "con mv tp pt00001 plots", "wait 5", "chat _tp",
        "a /plot auto", "wait 8", "probe auto player pt00000", "chat auto",
        # The generated plot world around the first plot: plot top, wall and road.
        "probe ground blocks plots -27 60 -49 -18 66 -40",
        "a /plot info", "wait 2", "chat info",
        "b /plot auto", "wait 8", "probe auto_b player pt00001", "chat auto_b",
        "a /plot home", "wait 5", "probe home player pt00000", "chat home",
        "a /plot list mine", "wait 2", "chat list",
        "run plots plot list all",
    ]},
    {"name": "SkinsRestorer", "plugins": ["SkinsRestorer"], "steps": [
        "wait 3", "a /skin set Notch", "wait 10", "probe set skin pt00000", "chat set",
        "a /skin clear", "wait 8", "probe cleared skin pt00000", "chat clear",
        "b /skin set jeb_", "wait 10", "probe set_b skin pt00001", "chat set_b",
    ]},
    {"name": "ProtocolLib", "plugins": ["ProtocolLib", "local:packets"], "steps": [
        "b hello there", "wait 1", "b my secret word", "wait 2", "chat incoming",
        "con tellraw @a \"visible line\"", "con tellraw @a \"hidden line\"", "wait 2", "chat outgoing",
        "a /plsend", "wait 2", "chat title",
        # Every packet type ProtocolLib knows resolves to a packet of this release as on Paper.
        "a /pltypes", "wait 2", "chat types",
        "run version protocol version",
    ], "mask": [r"(?<=ProtocolLib )\d\S*"]},
    {"name": "Citizens", "plugins": ["Citizens"],
     "reference_gap": "Citizens 2.0.44 b4278 disables itself on Minecraft 26.4 (not compatible)",
     "steps": [
        "wait 3", "a /npc create ScenBob", "wait 3", "probe created entities world 0.5 200 0.5 4", "chat create",
        "a /npc type zombie", "wait 3", "probe zombie entities world 0.5 200 0.5 4", "chat type",
        "con tp pt00000 4.5 200 2.5", "wait 1", "a /npc tphere", "wait 2", "probe moved entities world 4.5 200 2.5 2",
        "a /npc list", "wait 1", "chat list",
        "a /npc remove", "wait 2", "probe removed entities world 4.5 200 2.5 4", "chat remove",
    ]},
    # Floodgate injects into the server's connections (Bedrock logins); Java players still join
    # through it, and its API answers.
    {"name": "floodgate", "plugins": ["floodgate"],
     "reference_gap": "floodgate 2.2.5 calls the login's startClientVerification, which Paper 26.4 removed",
     "steps": [
        "wait 2", "probe api floodgate pt00000", "probe api_b floodgate pt00001",
        "b hello from java", "wait 1", "chat chat",
    ]},
    {"name": "CoreProtect", "plugins": ["CoreProtect"], "mask": NUMBERS,
     "reference_gap": "CoreProtect 25.0 disables itself on Minecraft 26.4 (not supported)",
     "steps": [
        "wait 5", "con setblock 2 200 2 stone", "con setblock 3 200 2 oak_planks", "wait 1",
        "b !dig 2 200 2", "wait 1", "b !dig 3 200 2", "wait 8",
        "probe dug blocks world 2 200 2 3 200 2",
        "a /co lookup u:pt00001 t:1h", "wait 4", "chat lookup",
        "a /co rollback u:pt00001 t:1h r:20", "wait 8", "probe rolled_back blocks world 2 200 2 3 200 2", "chat rollback",
        "a /co inspect", "wait 1", "chat inspect",
    ]},
]

# The fixed set: popular plugins with their main commands, run every night (CI) with the jars
# pinned in scripts/plugins.lock.json (scripts/scenario-test.sh --suite).
SUITE = [
    "Baseline (no plugins)", "Player.loadData", "WorldEdit", "PlotSquared", "Multiverse-Core", "LuckPerms",
    "EssentialsX", "EssentialsX Chat", "SkinsRestorer", "ProtocolLib", "Citizens", "CoreProtect", "WorldGuard",
    "DecentHolograms", "CommandPanels", "PlaceholderAPI", "floodgate", "StructuresLocateEvent",
    "World creation reentrancy", "Client views", "Server calls",
]
