# Open Bukkit Layer

**Run Paper and Spigot plugins on any Minecraft Java server through a stable C interface.** The
Open Bukkit Layer implements the Bukkit, Spigot and Paper API on top of a plain C plugin
interface. A server that offers this interface loads the layer as a native library, and the
layer runs the plugin jars as they are, inside the server process, in a Java virtual machine it
starts there. No Paper server runs alongside it.

Not affiliated with Mojang, Microsoft or the Bukkit project. "Bukkit" only describes the plugin
API the layer is compatible with.

> **Beta.** Not every plugin runs yet. Back up your server and report problems in the
> [issues](https://github.com/hthoene/open-bukkit-layer/issues).

## Use it

1. Run a server that hosts the layer (see [Servers that host it](#servers-that-host-it)).
2. Put your Paper or Spigot plugin jars into the server's `plugins/` folder.
3. Start the server.

The layer lives in `plugins/openbukkit/` (settings in `plugins/openbukkit/config.toml`). It needs
a Java runtime of the release `java` in `package/plugin.toml` names, or newer; hosts can install
one by themselves. Without plugin jars there is no Java and no extra cost.

## What works

- **Tested plugins:** EssentialsX (with Chat and Spawn), LuckPerms, Vault, WorldEdit,
  FastAsyncWorldEdit, Citizens, Multiverse, GrimAC and more.
- Commands with tab completion, permissions, the common events, plugin world generators and
  plugins built for older API versions.
- API methods that are not done yet fail with a clear message that names them.
- Made for the newest Minecraft release. Servers on older versions (checked: 1.21.11) can run
  plugins that use only the Bukkit, Spigot and Paper API; plugins that use Minecraft's
  internals need the newest release. See [Minecraft versions](docs/hosting.md#minecraft-versions).
- Proximity voice chat (Simple Voice Chat, Plasmo Voice): open the plugin's UDP port (Simple
  Voice Chat: `24454`; Plasmo Voice: the server's port number) in the firewall, in Docker
  publish it as UDP (`-p 24454:24454/udp`).

Some plugins reach into a server's internals. For those the layer ships its own compatibility
adapters (`plugins/openbukkit/compat/openbukkit-compat-<plugin>.jar`). They are made by the Open
Bukkit Layer, not by the plugins' authors: please report problems with them here, not to the plugin.

## Embed it in your server

The layer is a native library behind a plain C interface, so a server in any language with a C
foreign function interface can host it. [`embedding/`](embedding/) has the generated C header and
bindings with an example host for each of these languages:

- C and Rust
- Go (cgo)
- C# (.NET 10)
- Java (Java 25+, FFM via jextract)
- Python (cffi)
- TypeScript (Node, koffi)

How a host loads the layer and what it must provide: [Embedding in other languages](docs/embedding.md).

## Servers that host it

- [Soulshale](https://github.com/hthoene/soulshale): downloads the layer and, if needed, a Java
  runtime by itself as soon as `plugins/` holds Paper or Spigot plugins. See
  [Spigot and Paper plugins](https://docs.soulshale.org/guides/spigot-paper-plugins) in its
  documentation.

## Build a host

The layer talks to the server only through a C interface. The interface is defined in the
[`soulshale-abi`](https://github.com/hthoene/soulshale/tree/dev/crates/soulshale-abi) crate: the
header [`soulshale.h`](https://github.com/hthoene/soulshale/blob/dev/crates/soulshale-abi/include/soulshale.h)
and the docs of each function. Its names (`soulshale.*` interfaces, `Soul*` types) are part of the
interface. Any server that implements it can load the layer and run Paper and Spigot plugins
with it:

- [Host the layer](docs/hosting.md): what the layer needs first, the events to fire first, the
  JVM inside your process (threads, signals, memory) and the smoke test with real plugins;
- [Capability matrix](docs/capabilities.md): interface functions → Bukkit API → plugins;
- [Embedding in other languages](docs/embedding.md): the generated C header, bindings for Go,
  C#, Java, Python and TypeScript, and a small example host in each;
- the [host guide](https://github.com/hthoene/soulshale/blob/dev/docs/plugins-host.md) of the
  interface, and `soulshale-plugin-host`, which does most of the work for a Rust server.

**Stability:** the interface only changes in backward-compatible ways. Hosts and embedders built
against it keep working with newer layer versions: new versions only add (functions at the end
of a table, fields at the end of a record, new constants and event kinds); nothing is removed,
reordered or changes its signature, layout or value. The quick check compares the interface with
its released layout (`embedding/abi/`) and fails on any removal or change.

## Build from source

Needs Rust (stable) and a JDK of the Java release `java` in `package/plugin.toml` names, or newer.

```sh
scripts/build.sh            # output in build/dist/plugins/
scripts/api-coverage.sh     # share of the Paper API implemented, per package (build/api-coverage/)
EULA=true SERVER_CMD=<host> LOADBOT_BIN=<loadbot> scripts/plugin-test.sh
                            # runs the most used plugins on a host (build/plugin-test/report.md)
scripts/capabilities.sh     # capability matrix (docs/capabilities.md)
scripts/embedding.sh        # bindings of other languages, runs each example host
python3 scripts/provenance.py headers   # no foreign licence headers or Minecraft files
python3 scripts/provenance.py clones    # clone detection against related projects (slow)
```

## License

The JVM host (`openbukkit-jvm/`), the embedding kit (`embedding/`) and `scripts/` are
Apache-2.0; everything else, including the Bukkit/Paper API implementation, is GPL-3.0. See [LICENSE](LICENSE) and [NOTICE](NOTICE). No code is copied from CraftBukkit,
Spigot, Paper or Folia.
