# SPDX-License-Identifier: Apache-2.0
"""Scenario test: the core features of the most used plugins, the same steps on Paper and on
Soulshale, and what players and admins would see compared.

Started by scripts/scenario-test.sh (which builds the layer and the probe plugin and downloads
Paper). Per scenario (scripts/scenarios.py) two servers start at the same time, one Paper (the
build of nms/paper.txt, the Minecraft version the load bot speaks) and one Soulshale with the layer, each with the scenario's plugins, the probe plugin and the same world
seed. Bots (the Soulshale load bot with --log-chat) join, the steps run in both, and every
recorded result is compared: the chat, titles, action bar, tab list and kicks the bots got, and
the probe's answers (player state, blocks, entities, permissions, balances, placeholders, the
output of console commands). Report in <out>/report.md and report.json.

A side whose server does not start or whose bots do not join makes the scenario broken and the
run fail (exit 1), as does a Paper side that leaves a plugin of the scenario disabled or unloaded
(no reference to compare with) unless the scenario names that as its reference_gap (or the plugin
refuses the Minecraft version on both servers: unsupported, see scripts/scenarios.py). With --suite
the scenarios whose marker held run once more with Paper's newest build and their plugins' newest
versions where these are newer than the pins; the run fails when a marker no longer holds there.

Step syntax (strings):
  con <command>            a console command (server stdin)
  a <text> / b <text>      bot a (pt00000, op) or b (pt00001) says <text>: chat, /command, or
                           !dig x y z, !use x y z [face], !slot n, !click slot [button], !close
                           (load bot actions; the clicks go to the menu opened last)
  wait <seconds>
  until <a|b> <regex> [s]  waits until the bot got a matching chat line (at most s seconds, 20)
  chat <label>             records the chat the bots got since the last chat step (and the
                           titles of the menus they opened: "screen: <title>")
  view <label>             like chat, after the bots printed what they see of the per-player
                           views (boss bars, scoreboard, teams, own border), the one-shot effects
                           they got since the last view step and what the vanilla client would
                           refuse ("view: violation ...")
  probe <label> <query>    records a probe answer (ssprobe queries: player, perm, blocks, ...)
  run <label> <command>    records what a console command prints to the log
  motd <label>             records the server list entries of 8 requests (description, players)
"""

import argparse
import concurrent.futures
import copy
import json
import os
import re
import shlex
import shutil
import socket
import struct
import subprocess
import sys
import threading
import time

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import plugin_lock  # noqa: E402
import plugin_test as pt  # noqa: E402
import scenarios as sc  # noqa: E402

BOTS = {"a": "pt00000", "b": "pt00001"}
STEP_PAUSE = 1.2
PAPER_PROPERTIES_EXTRA = ""
PAPER_BUILDS = "https://fill.papermc.io/v3/projects/paper/versions/{}/builds"
# The statuses of a scenario whose marker (reference_gap, unsupported) holds.
GAP_STATUSES = ("no-reference", "unsupported")


def log(*a):
    print(*a, file=sys.stderr, flush=True)


# ---------------------------------------------------------------- text

def render(c):
    """Plain text of a component in JSON form; translatable parts as key(args)."""
    if c is None:
        return ""
    if isinstance(c, str):
        return c
    if isinstance(c, list):
        return "".join(render(x) for x in c)
    if not isinstance(c, dict):
        return str(c)
    out = c.get("text", "")
    if "translate" in c:
        args = c.get("with") or c.get("args") or []
        out += c["translate"] + ("(" + ", ".join(render(a) for a in args) + ")" if args else "")
    elif "selector" in c:
        out += c["selector"]
    elif "keybind" in c:
        out += c["keybind"]
    return out + "".join(render(x) for x in c.get("extra", []))


MASKS = [
    (re.compile(r"[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"), "<uuid>"),
    (re.compile(r"\b\d{4}-\d\d-\d\d\b"), "<date>"),
    (re.compile(r"\b\d\d?:\d\d(:\d\d)?( ?[AP]M)?\b"), "<time>"),
    (re.compile(r"\b\d+(\.\d+)?\s?(ms|milliseconds?)\b"), "<ms>"),
    (re.compile(r"§[0-9a-fk-orx]", re.I), ""),
    (re.compile(r"[ \t]+"), " "),
]


def mask(text, extra=()):
    for rx, to in MASKS:
        text = rx.sub(to, text)
    for rx in extra:
        text = re.sub(rx, "#", text)
    return text.strip()


# ---------------------------------------------------------------- servers and bots

class Bots:
    """The load bot with --log-chat: two bots, their chat lines by bot name."""

    def __init__(self, binary, port, logpath, count):
        self.lines = []
        self.joined = 0
        self.lock = threading.Lock()
        self.err = open(logpath, "w")
        self.proc = subprocess.Popen([binary, "--host", "127.0.0.1", "--port", str(port), "--prefix", "pt",
                                      "--movement", "still", "--chat-interval", "0", "--view-distance", "3",
                                      "--log-chat", "--join-rate", "1"],
                                     stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=self.err, text=True)
        threading.Thread(target=self._read, daemon=True).start()
        self.send(f"target {count}")

    def _read(self):
        for line in self.proc.stdout:
            try:
                m = json.loads(line)
            except ValueError:
                continue
            if "kind" in m:
                with self.lock:
                    self.lines.append(m)
            else:
                self.joined = max(self.joined, m.get("joined", 0))

    def send(self, line):
        try:
            self.proc.stdin.write(line + "\n")
            self.proc.stdin.flush()
        except (BrokenPipeError, OSError):
            pass

    def take(self):
        with self.lock:
            out, self.lines = self.lines, []
        return out

    def quit(self):
        self.send("quit")
        try:
            self.proc.wait(10)
        except subprocess.TimeoutExpired:
            self.proc.kill()
        self.err.close()


def chat_text(m):
    text = render(m.get("json"))
    if m["kind"] == "player":
        text = f"<{render(m.get('name'))}> {text}"
    elif m["kind"] == "tablist":
        text = f"{text} || {render(m.get('name'))}"
    return f"{m['kind']}: {text}"


def server_list(port):
    """The server list entry (status request) as {description, max, online}."""
    try:
        with socket.create_connection(("127.0.0.1", port), timeout=10) as s:
            def varint(v):
                out = b""
                while True:
                    b = v & 0x7F
                    v >>= 7
                    out += bytes([b | (0x80 if v else 0)])
                    if not v:
                        return out

            def packet(body):
                return varint(len(body)) + body

            host = b"127.0.0.1"
            s.sendall(packet(b"\x00" + varint(775) + varint(len(host)) + host + struct.pack(">H", port) + b"\x01"))
            s.sendall(packet(b"\x00"))
            f = s.makefile("rb")

            def read_varint():
                v, shift = 0, 0
                while True:
                    b = f.read(1)[0]
                    v |= (b & 0x7F) << shift
                    shift += 7
                    if not b & 0x80:
                        return v
            read_varint()
            read_varint()
            n = read_varint()
            d = json.loads(f.read(n))
            return {"description": render(d.get("description")), "max": d.get("players", {}).get("max"),
                    "online": d.get("players", {}).get("online")}
    except (OSError, ValueError, IndexError) as e:
        return {"error": str(e)}


class Side:
    """One server of a scenario (Paper or Soulshale), its bots and its recorded results."""

    def __init__(self, kind, args, scenario, jars, port):
        self.kind, self.args, self.scenario, self.port = kind, args, scenario, port
        # Paper refuses directories with ! or + in their path (InvSee++, ClearLag++).
        self.work = os.path.join(args.out, "run", re.sub(r"[^\w.-]", "_", scenario["name"]), kind)
        self.results = {}
        self.error = None
        self.plugin_problem = None
        self.seq = 0
        self.server = None
        self.bots = None
        self.prepare(jars)

    def prepare(self, jars):
        shutil.rmtree(self.work, ignore_errors=True)
        plugins = os.path.join(self.work, "plugins")
        os.makedirs(plugins)
        template = self.args.paper_template if self.kind == "paper" else self.args.soulshale_template
        for entry in os.listdir(template):
            src = os.path.join(template, entry)
            if entry.startswith("world"):
                shutil.copytree(src, os.path.join(self.work, entry), symlinks=True)
                # The template run's bot left its player data; the players start new, as on Paper.
                shutil.rmtree(os.path.join(self.work, entry, "players"), ignore_errors=True)
            elif entry in ("libraries", "versions", "cache", "paper.jar"):
                os.symlink(os.path.abspath(src), os.path.join(self.work, entry))
        if self.kind == "soulshale":
            layer = os.path.join(plugins, "openbukkit")
            os.makedirs(layer)
            libraries = os.path.join(layer, "libraries")
            os.makedirs(libraries)
            shared = os.path.join(template, "layer-libraries")
            if os.path.isdir(shared):
                for entry in os.listdir(shared):
                    if entry != "minecraft":
                        os.symlink(os.path.abspath(os.path.join(shared, entry)), os.path.join(libraries, entry))
            for f in os.listdir(self.args.layer):
                src = os.path.join(self.args.layer, f)
                if os.path.isdir(src):
                    shutil.copytree(src, os.path.join(layer, f))
                else:
                    shutil.copy2(src, layer)
            with open(os.path.join(self.work, "soulshale.toml"), "w") as fh:
                # Paper's rules (the default of new servers), the local layer as it is.
                fh.write('profile = "paper"\n\n[plugins.openbukkit]\nauto-update = false\n')
        shutil.copy2(self.args.probe, plugins)
        for j in jars:
            shutil.copy2(j, plugins)
        for path, content in self.scenario.get("files", {}).items():
            full = os.path.join(self.work, path)
            os.makedirs(os.path.dirname(full), exist_ok=True)
            with open(full, "w") as fh:
                fh.write(content)
        with open(os.path.join(self.work, "server.properties"), "w") as fh:
            fh.write(pt.PROPERTIES.format(port=self.port) + "gamemode=survival\nwhite-list=false\nenforce-whitelist=false\n")
        with open(os.path.join(self.work, "eula.txt"), "w") as fh:
            fh.write("eula=true\n")

    def start(self):
        if self.kind == "paper":
            cmd = [os.path.join(self.args.java_home, "bin", "java"), "-Xmx1G", "-jar", "paper.jar", "--nogui"]
        else:
            cmd = shlex.split(self.args.server)
        self.server = pt.Server.__new__(pt.Server)
        self.server.workdir, self.server.port = self.work, self.port
        self.server.logpath = os.path.join(self.work, "server.log")
        self.server.logfile = open(self.server.logpath, "w")
        self.server.proc = subprocess.Popen(cmd, cwd=self.work, stdin=subprocess.PIPE, stdout=self.server.logfile,
                                            stderr=subprocess.STDOUT, text=True)

    def ready(self):
        if not self.server.wait_for(self.args.ready if self.kind != "paper" else pt.READY, self.args.start_timeout):
            self.error = "server did not start"
            return False
        self.bots = Bots(self.args.loadbot, self.port, os.path.join(self.work, "bot.log"),
                         self.scenario.get("bots", 2))
        end = time.time() + 60
        while self.bots.joined < self.scenario.get("bots", 2) and time.time() < end:
            time.sleep(0.5)
        if self.bots.joined < self.scenario.get("bots", 2):
            self.error = f"bots did not join ({self.bots.joined})"
            return False
        self.plugin_problem = self.check_plugins()
        return True

    def check_plugins(self):
        """What keeps the plugins of this run from working: disabled ones and plugin jars that did
        not load at all (the probe's plugin list against the jars in plugins/); None if all run."""
        got = self.probe("plugins")
        if not isinstance(got, dict) or "enabled" not in got:
            return f"no plugin list from the probe ({got})"
        jars = [f for f in os.listdir(os.path.join(self.work, "plugins")) if f.endswith(".jar")]
        problems = []
        if got["disabled"]:
            problems.append("disabled: " + ", ".join(got["disabled"]))
        loaded = len(got["enabled"]) + len(got["disabled"])
        if loaded < len(jars):
            problems.append(f"{len(jars) - loaded} of {len(jars)} plugin jars not loaded")
        return "; ".join(problems) or None

    def probe(self, query, timeout=20):
        self.seq += 1
        qid = f"q{self.seq}"
        out = os.path.join(self.work, "plugins", "OpenBukkitProbe", "out.jsonl")
        self.server.send(f"ssprobe {qid} {query}")
        end = time.time() + timeout
        while time.time() < end:
            if os.path.exists(out):
                with open(out, errors="replace") as fh:
                    for line in fh:
                        try:
                            m = json.loads(line)
                        except ValueError:
                            continue
                        if m.get("id") == qid:
                            return m.get("result")
            if self.server.proc.poll() is not None:
                return {"error": "server stopped"}
            time.sleep(0.3)
        return {"error": "no probe answer"}

    def stop(self):
        if self.bots:
            self.bots.quit()
        if self.server:
            if self.server.proc.poll() is None:
                self.server.stop()
            else:
                self.server.logfile.close()


def step(side, s, masks, drop=()):
    """Runs one step on one side; returns (label, value) for recording steps."""
    word, _, rest = s.partition(" ")
    if word == "con":
        side.server.send(rest)
        time.sleep(STEP_PAUSE)
    elif word in BOTS:
        side.bots.send(f"say @{BOTS[word]} {rest}")
        time.sleep(STEP_PAUSE)
    elif word == "wait":
        time.sleep(float(rest))
    elif word == "until":
        who, _, more = rest.partition(" ")
        m = re.match(r"(.*?)(?: (\d+))?$", more)
        rx, limit = re.compile(m.group(1)), float(m.group(2) or 20)
        end = time.time() + limit
        while time.time() < end:
            with side.bots.lock:
                if any(l["bot"] == BOTS[who] and rx.search(chat_text(l)) for l in side.bots.lines):
                    break
            time.sleep(0.3)
    elif word in ("chat", "view"):
        if word == "view":
            side.bots.send("say !view")
            time.sleep(STEP_PAUSE)
        lines = side.bots.take()
        got = {}
        for l in lines:
            if l["kind"] == "tablist":
                # Only the newest header and footer: how often they are sent is timing.
                got[l["bot"]] = [x for x in got.get(l["bot"], []) if not x.startswith("tablist:")]
            text = chat_text(l)
            if not any(re.search(rx, text) for rx in drop):
                text = mask(text, masks)
                seen = got.setdefault(l["bot"], [])
                # An action bar a plugin refreshes every few ticks: how often is timing.
                if not (text.startswith("actionbar:") and seen and seen[-1] == text):
                    seen.append(text)
        return word + ":" + rest, got
    elif word == "probe":
        label, _, query = rest.partition(" ")
        return label, side.probe(query)
    elif word == "run":
        label, _, command = rest.partition(" ")
        start = len(side.server.text())
        side.server.send(command)
        time.sleep(RUN_WAIT)
        return "console:" + label, console_lines(side.server.text()[start:], masks, drop)
    elif word == "motd":
        # Several requests: plugins may pick one of their entries at random.
        entries = [server_list(side.port) for _ in range(8)]
        return "motd:" + rest, sorted({json.dumps(e, sort_keys=True) for e in entries})
    else:
        raise ValueError(f"unknown step {s!r}")
    return None


# Console output lines: the log prefix of either server (time, thread, level, the layer's logger
# name) is cut; lines of logins, chat, commands of players, stack frames and the slow tick and task
# warnings (timing only, like Paper's "Can't keep up") are left out.
LOG_PREFIX = re.compile(r"^\[\d\d:\d\d:\d\d(?: [A-Z]+)?\](?: \[[^\]]*/[A-Z]+\])?: (?:\[(?:open)?bukkit\] )?(?:System chat: )?")
LOG_NOISE = re.compile(r"issued server command|logged in|lost connection|UUID of player|Can't keep up|\[Not Secure\]"
                       r"|^\s+at |^\s*$|moved too quickly|Disconnecting|dropped \d+s after joining"
                       r"|synchronous chunk loads blocked the tick|stopped every world (for|\d+ more times)"
                       r"|ms on the server thread; further slow ones|more slow tasks of "
                       r"|Map color cache build successfully")
RUN_WAIT = 4.0


def console_lines(text, masks, drop=()):
    out = []
    for line in pt.strip_ansi(text).splitlines():
        line = LOG_PREFIX.sub("", line)
        if not LOG_NOISE.search(line) and not any(re.search(rx, line) for rx in drop):
            out.append(mask(line, masks))
    return out


PRELUDE = [
    "con op pt00000",
    "con gamemode creative pt00000",
    "con gamemode creative pt00001",
    "con tp pt00000 0.5 200 0.5",
    "con tp pt00001 3.5 200 0.5",
    "wait 3",
    "con fill -4 199 -4 8 199 4 smooth_stone",
    "con effect give @a minecraft:saturation 1 20 true",
    "wait 5",
    "chat _prelude",
]


def run_side(side):
    """Starts the server, runs the prelude and the steps; the recorded results by label."""
    try:
        side.start()
        if not side.ready():
            return
        masks = side.scenario.get("mask", [])
        drop = side.scenario.get("drop", [])
        for s in PRELUDE + side.scenario["steps"] + ["chat _end"]:
            if side.server.proc.poll() is not None:
                side.error = "server stopped"
                return
            r = step(side, s, masks, drop)
            if r and not r[0].split(":")[-1].startswith("_"):
                side.results[r[0]] = r[1]
    except Exception as e:  # noqa: BLE001 - a broken run is reported, the others go on
        side.error = f"harness: {e}"
    finally:
        side.stop()
        text = side.server.text() if side.server else ""
        side.all_errors = [pt.strip_ansi(l).strip()[:300] for l in text.splitlines()
                           if "/ERROR]" in l or "ERROR]:" in l or l.startswith("Exception in thread")]
        side.errors = side.all_errors[:10]


def error_key(line, masks):
    """An error line without its log prefix, numbers and the logger names either server adds."""
    line = LOG_PREFIX.sub("", pt.strip_ansi(line))
    line = re.sub(r"^\[[\w .-]+\] ", "", line)
    return re.sub(r"\d+", "#", mask(line, masks))


def new_errors(paper, soul, masks):
    """The error lines of Soulshale's log that Paper's log has not (the plugin fails on both
    otherwise), without those the test setup causes (pt.ENVIRONMENT)."""
    seen = {error_key(l, masks) for l in paper.all_errors}
    out = []
    for l in soul.all_errors:
        if error_key(l, masks) not in seen and not pt.ENVIRONMENT.search(l) and l not in out:
            out.append(l)
    return out


def compare(paper, soul):
    """Labels whose results differ: {label: (paper, soulshale)}. A label the scenario names in
    "deviations" is not compared with Paper: Soulshale's result (as JSON) must match every regex
    of its "expect" instead."""
    diffs = {}
    deviations = soul.scenario.get("deviations", {})
    for label in paper.results.keys() | soul.results.keys():
        a, b = paper.results.get(label), soul.results.get(label)
        if label in deviations:
            got = json.dumps(b, sort_keys=True)
            missing = [rx for rx in deviations[label]["expect"] if not re.search(rx, got)]
            if missing:
                diffs[label] = ({"expected": missing}, b)
        elif a != b:
            diffs[label] = (a, b)
    return diffs


def run_scenario(args, scenario, jars, port):
    paper = Side("paper", args, scenario, jars, port)
    soul = Side("soulshale", args, scenario, jars, port + 1)
    threads = [threading.Thread(target=run_side, args=(s,)) for s in (paper, soul)]
    for t in threads:
        t.start()
    for t in threads:
        t.join()
    out = {"name": scenario["name"], "plugins": scenario["plugins"],
           "paper_error": paper.error,
           "soulshale_error": soul.error, "paper_errors": paper.errors, "soulshale_errors": soul.errors,
           "paper_plugins": paper.plugin_problem, "soulshale_plugins": soul.plugin_problem,
           "paper": paper.results, "soulshale": soul.results}
    # A side that did not run, or a reference that does not run the scenario's plugins, leaves
    # nothing to compare: never a pass.
    failed = [f"{name} run failed: {e}" for name, e in (("Paper", paper.error), ("Soulshale", soul.error)) if e]
    unsupported = scenario.get("unsupported")
    if unsupported and not all(s.plugin_problem and s.server and re.search(unsupported["log"], s.server.text())
                               for s in (paper, soul)):
        unsupported = None
    gap = None
    if not unsupported and scenario.get("reference_gap"):
        when = scenario.get("gap_when")
        holds = re.search(when[1], json.dumps(paper.results.get(when[0]))) if when else paper.plugin_problem
        gap = scenario["reference_gap"] if holds else None
    if paper.plugin_problem and not gap and not unsupported:
        failed.append(f"Paper (the reference) has plugins not running: {paper.plugin_problem}")
    if failed:
        out["status"] = "broken"
        out["error"] = "; ".join(failed)
        return out
    out["new_errors"] = new_errors(paper, soul, scenario.get("mask", []))
    if unsupported:
        # The plugin refuses this Minecraft version on both servers: nothing runs to compare.
        out["unsupported"] = unsupported["why"]
        out["diffs"] = {}
        out["status"] = "errors" if out["new_errors"] else "unsupported"
        return out
    if gap:
        # Soulshale alone: its plugins run, and no probe answers an error.
        out["reference_gap"] = gap
        out["diffs"] = {label: (None, v) for label, v in soul.results.items() if isinstance(v, dict) and "error" in v}
        status = "no-reference"
    else:
        out["diffs"] = compare(paper, soul)
        status = "pass"
    if soul.plugin_problem:
        out["diffs"]["_plugins"] = (paper.plugin_problem, soul.plugin_problem)
    out["status"] = "differs" if out["diffs"] else "errors" if out["new_errors"] else status
    return out


# ---------------------------------------------------------------- templates

def paper_template(args, jar=None, name="paper-template"):
    """A Paper directory after one start: its libraries, patched jar and generated world."""
    jar = jar or args.paper
    template = os.path.join(args.out, name)
    # The template of another Paper jar (an earlier reference version) is made again.
    stamp = os.path.join(template, "paper.source")
    source = os.path.realpath(jar)
    if os.path.isdir(os.path.join(template, "world")) and os.path.exists(stamp):
        with open(stamp) as fh:
            if fh.read() == source:
                return template
    log("first Paper run: unpacking Paper and generating the world ...")
    shutil.rmtree(template, ignore_errors=True)
    os.makedirs(os.path.join(template, "plugins"))
    shutil.copy2(jar, os.path.join(template, "paper.jar"))
    if getattr(args, "mojang", None):
        # Mojang's server jar from the cache: Paper's launcher downloads it otherwise.
        os.makedirs(os.path.join(template, "cache"))
        shutil.copy2(args.mojang[1], os.path.join(template, "cache", f"mojang_{args.mojang[0]}.jar"))
    with open(os.path.join(template, "server.properties"), "w") as fh:
        fh.write(pt.PROPERTIES.format(port=args.port) + "gamemode=survival\nwhite-list=false\nenforce-whitelist=false\n")
    with open(os.path.join(template, "eula.txt"), "w") as fh:
        fh.write("eula=true\n")
    with open(os.path.join(template, "server.log"), "w") as logf:
        p = subprocess.Popen([os.path.join(args.java_home, "bin", "java"), "-Xmx1G", "-jar", "paper.jar", "--nogui"],
                             cwd=template, stdin=subprocess.PIPE, stdout=logf, stderr=subprocess.STDOUT, text=True)
        end = time.time() + 600
        while time.time() < end and p.poll() is None:
            with open(os.path.join(template, "server.log"), errors="replace") as fh:
                if re.search(r"Done \(", fh.read()):
                    break
            time.sleep(1)
        p.stdin.write("stop\n")
        p.stdin.flush()
        p.wait(120)
    if not os.path.isdir(os.path.join(template, "world")):
        sys.exit(f"the Paper template run failed, see {template}/server.log")
    with open(stamp, "w") as fh:
        fh.write(source)
    return template


def soulshale_template(args):
    """The plugin test's template (world, Vanilla data, layer libraries) in this layout."""
    ns = argparse.Namespace(server=args.server, ready=args.ready, loadbot=args.loadbot, layer=args.layer, probe=args.probe,
                            out=os.path.join(args.out, "soulshale"), port=args.port, start_timeout=args.start_timeout,
                            max_commands=0)
    os.makedirs(ns.out, exist_ok=True)
    pt.prepare_template(ns)
    template = os.path.join(args.out, "soulshale-template")
    if not os.path.isdir(template):
        os.makedirs(template)
        os.symlink(os.path.abspath(ns.world), os.path.join(template, "world"))
        os.symlink(os.path.abspath(ns.server_cache), os.path.join(template, "cache"))
        os.symlink(os.path.abspath(ns.libraries), os.path.join(template, "layer-libraries"))
    return template


# ---------------------------------------------------------------- re-test of the known gaps

def newest_paper(args):
    """Paper's newest build of --paper-version if it is newer than --paper-build: (build, verified jar)."""
    builds = [b for b in pt.http_json(PAPER_BUILDS.format(args.paper_version)) if isinstance(b.get("id"), int)]
    newest = max(builds, key=lambda b: b["id"], default=None)
    if newest is None or newest["id"] <= args.paper_build:
        return None
    download = newest["downloads"]["server:default"]
    digest = download["checksums"]["sha256"]
    jar = plugin_lock.fetch_verified(download["url"], digest, os.path.join(args.cache, "paper", f"paper-{digest}.jar"))
    return newest["id"], jar


def retests(args, catalogue, gaps, results):
    """The scenarios whose reference_gap or unsupported marker held, once more with Paper's newest
    build and their plugins' newest versions (the hangar and modrinth pins, as --pin would renew
    them) where these are newer than the pins: [(scenario, jars, args)]. What cannot be looked up
    becomes a broken result."""
    if not gaps:
        return []
    ns = args
    try:
        paper = newest_paper(args)
    except Exception as e:  # noqa: BLE001 - reported as a broken result, the plugin re-tests go on
        results.append({"name": "Re-test with the newest Paper build", "plugins": [], "status": "broken",
                        "error": f"Paper {args.paper_version}: {e}"})
        paper = None
    if paper:
        ns = argparse.Namespace(**vars(args))
        ns.paper_template = paper_template(args, paper[1], "paper-template-newest")
    lock = plugin_lock.load(args.lock)
    out = []
    for s in gaps:
        row = next(r for r in results if r["name"] == s["name"])
        names = [p for p in s["plugins"] if ":" not in p]
        try:
            newer = plugin_lock.pin(copy.deepcopy(lock), names)
        except Exception as e:  # noqa: BLE001 - reported, the other scenarios go on
            results.append({"name": f"{s['name']} (newest)", "plugins": s["plugins"], "status": "broken",
                            "retest_of": s["name"], "error": f"newest plugin versions: {e}"})
            continue
        what = ([f"Paper build {paper[0]}"] if paper else []) + [
            f"{k} {e.get('version', '')}" for k, e in sorted(newer.items()) if e.get("url") != lock.get(k, {}).get("url")]
        if not what:
            row["retest"] = "nothing newer than the pins"
            continue
        row["retest"] = "re-tested with " + ", ".join(what)
        retest = dict(s, name=f"{s['name']} (newest: {', '.join(what)})", retest_of=s["name"])
        jars, why = resolve_jars(ns, plugin_lock.LockedStore(args.cache, newer, args.java_home), catalogue, s["plugins"])
        if why:
            results.append({"name": retest["name"], "plugins": s["plugins"], "status": "broken",
                            "retest_of": s["name"], "error": why})
        else:
            out.append((retest, jars, ns))
    return out


# ---------------------------------------------------------------- main

def resolve_jars(args, store, catalogue, names):
    jars = []
    for n in names:
        if n.startswith("local:"):
            jar = os.path.join(args.local, n[len("local:"):] + ".jar")
            if not os.path.exists(jar):
                return None, f"{n}: not built"
            jars.append(jar)
            continue
        if isinstance(store, plugin_lock.LockedStore):
            got = store.lookup(n)
        else:
            entry = next((c for c in catalogue if pt.norm(c["title"]) == pt.norm(n) or pt.norm(c["slug"]) == pt.norm(n)),
                         None) or pt.find_by_name(n)
            got = store.fetch(entry) if entry else {"skip": "not found"}
        if "jar" not in got:
            return None, f"{n}: {got['skip']}"
        more, why = store.closure(got)
        if why:
            return None, f"{n}: {why}"
        jars += [j for j in more if j not in jars]
    return jars, None


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--server", required=True, help="the command that starts the host in the current directory")
    ap.add_argument("--ready", default=pt.READY, help="regular expression of the host's log line once it runs")
    ap.add_argument("--loadbot", required=True)
    ap.add_argument("--layer", required=True)
    ap.add_argument("--probe", required=True)
    ap.add_argument("--local", default="", help="folder of the local test plugins (local:<name>.jar)")
    ap.add_argument("--paper", required=True, help="the Paper server jar")
    ap.add_argument("--paper-version", default="", help="its Minecraft version (for the report)")
    ap.add_argument("--paper-build", type=int, default=0, help="its build (the suite re-tests the known gaps on newer ones)")
    ap.add_argument("--java-home", required=True)
    ap.add_argument("--out", required=True)
    ap.add_argument("--cache", required=True)
    ap.add_argument("--catalogue", default="", help="catalogue.json of the plugin test (else searched by name)")
    ap.add_argument("--jobs", type=int, default=3, help="scenarios at the same time (two servers each)")
    ap.add_argument("--port", type=int, default=30900)
    ap.add_argument("--only", default="", help="comma separated scenario names")
    ap.add_argument("--start-timeout", type=int, default=240)
    ap.add_argument("--suite", action="store_true",
                    help="the fixed set (scenarios.SUITE) with the pinned jars of --lock only; exit 1 unless all pass")
    ap.add_argument("--lock", default=os.path.join(os.path.dirname(os.path.abspath(__file__)), "plugins.lock.json"))
    ap.add_argument("--pin", action="store_true", help="renew --lock for the fixed set (see plugin_lock.py) and stop")
    args = ap.parse_args()
    if args.pin:
        names = sorted({p for s in sc.SCENARIOS if s["name"] in sc.SUITE for p in s["plugins"] if ":" not in p})
        lock = plugin_lock.load(args.lock) if os.path.exists(args.lock) else {}
        plugin_lock.save(args.lock, plugin_lock.pin(lock, names))
        return
    pt.CACHE_DIR = args.cache
    os.makedirs(args.out, exist_ok=True)
    catalogue = []
    if args.catalogue and os.path.exists(args.catalogue):
        with open(args.catalogue) as fh:
            catalogue = json.load(fh)
    scenarios = sc.SCENARIOS
    if args.suite:
        scenarios = [s for s in scenarios if s["name"] in sc.SUITE]
    if args.only:
        wanted = {pt.norm(x) for x in args.only.split(",")}
        scenarios = [s for s in scenarios if pt.norm(s["name"]) in wanted]
    args.paper_template = paper_template(args)
    args.soulshale_template = soulshale_template(args)
    if args.suite:
        store = plugin_lock.LockedStore(args.cache, plugin_lock.load(args.lock), args.java_home)
    else:
        store = pt.Store(os.path.join(args.cache, "plugin-test"))
    results = []
    todo = []
    for s in scenarios:
        jars, why = resolve_jars(args, store, catalogue, s["plugins"])
        if why:
            results.append({"name": s["name"], "plugins": s["plugins"], "status": "skip", "skip": why})
        else:
            todo.append((s, jars, args))
    log(f"running {len(todo)} scenarios, {args.jobs} at a time ...")
    ports = [args.port + 2 + 2 * i for i in range(args.jobs)]
    lock = threading.Lock()

    def one(item):
        s, jars, a = item
        with lock:
            port = ports.pop()
        try:
            r = run_scenario(a, s, jars, port)
        finally:
            with lock:
                ports.append(port)
        if "retest_of" in s:
            r["retest_of"] = s["retest_of"]
        log(f"{r['status']:>10}  {s['name']}")
        return r

    with concurrent.futures.ThreadPoolExecutor(args.jobs) as ex:
        results += list(ex.map(one, todo))
        if args.suite:
            held = {r["name"] for r in results if r["status"] in GAP_STATUSES}
            results += list(ex.map(one, retests(args, catalogue, [s for s, _, _ in todo if s["name"] in held], results)))
    order = {s["name"]: i for i, s in enumerate(sc.SCENARIOS)}
    results.sort(key=lambda r: (order.get(r.get("retest_of", r["name"]), 999), "retest_of" in r))
    report(args, results)
    broken = [r for r in results if r["status"] == "broken"]
    for r in broken:
        log(f"FAILED {r['name']}: {r['error']}")
    for r in results:
        if r["status"] == "no-reference":
            log(f"no reference for {r['name']} ({r['reference_gap']}): Soulshale side checked alone")
        elif r["status"] == "unsupported":
            log(f"unsupported: {r['name']} ({r['unsupported']}): nothing to compare")
    # A marker that no longer holds with newer versions: renew the pins, then adjust the marker.
    closed = [r for r in results if "retest_of" in r and r["status"] not in GAP_STATUSES]
    for r in closed:
        log(f"FAILED {r['name']}: the known gap of {r['retest_of']} no longer holds ({r['status']}): renew the pins "
            "(scripts/scenario-test.sh --pin, nms/paper.txt) and adjust its marker in scripts/scenarios.py")
    if broken or closed or args.suite and any(r["status"] not in ("pass",) + GAP_STATUSES for r in results):
        sys.exit(1)


def short(v, n=300):
    s = json.dumps(v, ensure_ascii=False) if not isinstance(v, str) else v
    return (s if len(s) <= n else s[:n] + " ...").replace("|", "\\|").replace("\n", " ")


def report(args, results):
    with open(os.path.join(args.out, "report.json"), "w") as fh:
        json.dump(results, fh, indent=1, ensure_ascii=False)
    count = {}
    for r in results:
        count[r["status"]] = count.get(r["status"], 0) + 1
    lines = [f"# Scenario test (Paper {args.paper_version} vs. Soulshale)" + (": fixed set" if args.suite else ""), "",
             ", ".join(f"{v} {k}" for k, v in sorted(count.items())), "",
             "| Scenario | Plugins | Status | Differences |", "|---|---|---|---|"]
    for r in results:
        if r["status"] == "skip":
            detail = r["skip"]
        elif r["status"] == "broken":
            detail = r["error"]
        else:
            detail = ", ".join(sorted(r.get("diffs", {})))
            if r.get("new_errors"):
                detail = (detail + "; " if detail else "") + f"{len(r['new_errors'])} errors only on Soulshale"
            if r.get("reference_gap"):
                detail = f"no reference: {r['reference_gap']}" + ("; " + detail if detail else "")
            if r.get("unsupported"):
                detail = f"unsupported: {r['unsupported']}" + ("; " + detail if detail else "")
            if r.get("retest"):
                detail += f" ({r['retest']})"
        lines.append(f"| {r['name']} | {', '.join(r['plugins'])} | {r['status']} | {short(detail)} |")
    errors = [r for r in results if r.get("new_errors")]
    if errors:
        lines += ["", "## Errors only Soulshale logged", ""]
        for r in errors:
            lines += [f"### {r['name']}", ""] + [f"- `{short(e, 300)}`" for e in r["new_errors"][:15]] + [""]
    if args.suite:
        lock = plugin_lock.load(args.lock)
        lines += ["", "## Pinned plugins", "", "| Plugin | Version | SHA-256 |", "|---|---|---|"]
        lines += [f"| {k} | {e.get('version', '')} | `{e.get('sha256', '')[:16]}` |" for k, e in sorted(lock.items())]
    lines += ["", "## Differences", ""]
    for r in results:
        for label, (a, b) in sorted(r.get("diffs", {}).items()):
            lines += [f"### {r['name']}: {label}", "", f"- Paper: `{short(a, 1500)}`",
                      f"- Soulshale: `{short(b, 1500)}`", ""]
    with open(os.path.join(args.out, "report.md"), "w") as fh:
        fh.write("\n".join(lines) + "\n")
    print("\n".join(lines[:3]))
    print(f"report: {os.path.join(args.out, 'report.md')}")


if __name__ == "__main__":
    main()
