# BlueMapHighlight

[![Build](https://github.com/Hexay/bluemap-highlight/actions/workflows/build.yml/badge.svg)](https://github.com/Hexay/bluemap-highlight/actions/workflows/build.yml)
[![License: MIT](https://img.shields.io/badge/license-MIT-blue.svg)](LICENSE)

![Chest and diamond ore outlines on a BlueMap map, then region dots when zoomed out](docs/images/hero.gif)

A Paper plugin that highlights the blocks you choose (chests, spawners, ores, any block id) on your
[BlueMap](https://bluemap.bluecolored.de) web map. Each group of blocks is a layer that viewers switch on and off in
BlueMap's marker menu. The plugin finds the blocks itself, in saved chunks and as the world changes, and needs nothing
but BlueMap.

> [!WARNING]
> **Every enabled layer is public.** Block positions are written as static files into BlueMap's webroot. Anyone who
> can open the map can download them, whether or not the layer is switched on in the menu. Don't enable a layer
> (chests, spawners, ores on a survival server) whose positions you wouldn't publish.

## Features

- **3D outlines near the camera**: every highlighted block gets a glowing box in its layer's color. Parts hidden behind
  terrain stay faintly visible, so buried chests and ores show through the ground.
- **Region dots when zoomed out**: beyond `outline-distance`, each 512×512 region shows one dot per layer, labelled
  with its block count.
- **One toggle per layer** in BlueMap's marker menu, hidden or shown by default as you configure.
- **Whole world, kept current**: existing chunks are read straight from the region files in the background, without
  loading them. Changes on the running server show up a few seconds later.
- **Any block**: a layer is a list of block ids with a name and a color, not a fixed set.

![Chest outlines on the surface and diamond ore showing through the ground](docs/images/hero.png)

## Requirements

| | |
|---|---|
| Server | Paper 1.21 or newer, including 26.x (tested on 26.3). Not Folia. |
| Java | 21 or newer |
| BlueMap | 5.x as a plugin on the same server (tested with 5.29) |

## Install

1. Get `BlueMapHighlight-<version>.jar` from [Releases](https://github.com/Hexay/bluemap-highlight/releases), or
   [build it](#development).
2. Put it into `plugins/` next to BlueMap and start the server.
3. In `plugins/BlueMapHighlight/config.yml`, set `enabled: true` on the layers you want (all are off out of the box,
   because enabled layers are public), then run `/bmhighlight reload`.
4. Open the map, open the marker menu and switch the layer on. Zoom in to see outlines.

The first start scans every region file; `/bmhighlight status` shows how many are left. Later starts only scan files
that changed while the server was down.

## Configuration

`plugins/BlueMapHighlight/config.yml`, as shipped. Changes apply after `/bmhighlight reload` or a restart. Changing a layer's `blocks`
or `max-blocks`, or adding or removing a layer, rescans all region files.

```yaml
# Camera distance (blocks) below which blocks are drawn as 3D outlines; farther out, each 512x512 region shows one dot
# with its count.
outline-distance: 400

# Outlines are only drawn within this many blocks (horizontally) of the point the camera looks at, which keeps large
# layers fast in the browser.
draw-distance: 256

# Seconds a changed chunk waits before it is rescanned (batches bursts of block updates).
rescan-delay: 2

# Worlds to skip entirely (Bukkit world names).
excluded-worlds: []

layers:
  chests:
    enabled: false
    name: Chests
    # Block ids (namespace optional). Block states are ignored: every chest matches regardless of facing/type.
    blocks: [chest, trapped_chest, barrel]
    color: "#ffb020"
    # Shown when a viewer opens the map for the first time; viewers toggle it in the marker menu after that.
    default-visible: false
    # Stop recording this layer in a world once it holds this many blocks (logged once).
    max-blocks: 200000

  spawners:
    enabled: false
    name: Spawners
    blocks: [spawner, trial_spawner]
    color: "#ff3060"
    default-visible: false
    max-blocks: 50000

  diamonds:
    enabled: false
    name: Diamond ore
    blocks: [diamond_ore, deepslate_diamond_ore]
    color: "#40e0ff"
    default-visible: false
    max-blocks: 500000
```

| Key | Default | Notes |
|---|---|---|
| `outline-distance` | `400` | Minimum 16. Larger values make browsers load and draw more blocks at once. |
| `draw-distance` | `256` | Minimum 32. Outlines are drawn in 64×64-block cells; a cell is drawn when any part of it is within this radius of the camera's target. |
| `rescan-delay` | `2` | Seconds; 0 rescans on the next tick. |
| `excluded-worlds` | `[]` | Bukkit world names, e.g. `[world_the_end]`. |
| `layers.<id>` | | The id may use `a-z`, `0-9`, `_` and `-`. Add as many layers as you like, up to 64 enabled. |
| `layers.<id>.enabled` | `true` | A disabled layer is neither scanned nor published. |
| `layers.<id>.name` | the id | Label in the marker menu and on region dots. |
| `layers.<id>.blocks` | required | Block ids; `chest` means `minecraft:chest`. Ids the server doesn't know are reported at startup. |
| `layers.<id>.color` | `#ffb020` | `#rrggbb`. |
| `layers.<id>.default-visible` | `false` | Whether first-time viewers see the layer without switching it on. |
| `layers.<id>.max-blocks` | `200000` | Per world. |

An invalid config turns highlighting off and names the problem in the server log; fix it and run
`/bmhighlight reload`.

## Commands and permissions

| Command | Permission | What it does |
|---|---|---|
| `/bmhighlight status` | `bluemaphighlight.admin` | Region files still waiting to be scanned, live-update cost on the server thread, and blocks found per world and layer. |
| `/bmhighlight scan` | `bluemaphighlight.admin` | Rescans every region file, e.g. after editing a world while the server was off. |
| `/bmhighlight reload` | `bluemaphighlight.admin` | Re-reads `config.yml`. Layers that were removed disappear from the map; changed layers rescan all region files. |

`bluemaphighlight.admin` defaults to ops.

## How it works

| Source | When | Notes |
|---|---|---|
| Region files (`.mca`) | Startup, `/bmhighlight scan` | Read on a background thread; chunks are never loaded. Only files changed since their last scan are read. |
| Region files (`.mca`) | Every 20 s, for files the server wrote since | Only chunks saved since (per-chunk save time in the file header). Catches everything that reaches disk: new chunks, WorldEdit, `/fill`, other plugins, with the same delay as BlueMap's own map updates. |
| Chunk snapshot | A few seconds (`rescan-delay`) after a block event that places, breaks or moves a highlighted block | Shows player changes before the chunk is saved. Events that don't touch a highlighted block cost a lookup and nothing else. |

Results go to `<webroot>/assets/bluemap-highlight/`:

- `config.json`: layers, outline distance, map id → world folder
- `worlds/<world>/index.json`: region → version, for cache busting
- `worlds/<world>/r.<x>.<z>.json`: `{"<layer>": [x, y, z, x, y, z, …]}`
- `highlight.js`, `dot-<layer>.svg`

`highlight.js` is registered with BlueMap's web app through BlueMapAPI. It loads the region files near the camera and
draws one merged mesh per 64×64-block cell and layer inside the layer's marker set, which is why the marker menu
toggle hides the outlines too. Only cells within `draw-distance` of the camera's target are drawn. The region dots
are ordinary BlueMap POI markers. Scan bookkeeping lives in `plugins/BlueMapHighlight/state/`, outside the webroot.

## FAQ and limits

**I enabled a layer but see nothing.** Check that `/bmhighlight reload` (or a restart) ran after the edit. Layers are
hidden until switched on in the marker menu unless
`default-visible: true`. Outlines only appear closer than `outline-distance`. On a first start, wait for
`/bmhighlight status` to reach 0 waiting region files.

**Can I restrict a layer to staff?** No. The data is static files next to the map. Protect the whole map (reverse proxy
with a login) if the positions are sensitive.

**A change made with WorldEdit or `/fill` isn't showing.** Changes without block events show up once the server saves
the chunk: when it unloads, or at the next autosave. The map's own tiles update at the same moment.

**What does it cost the server?** The server thread only handles block events (a table lookup each) and copies a
chunk (tens of µs) when a highlighted block changed; region files are read on a background thread.
`/bmhighlight status` shows the totals.

**Can I highlight stone or water?** Keep layers to rare blocks. Every block is a line in a file that browsers
download and a box they draw; `max-blocks` caps each layer per world and logs once when it is reached.

**A world added by Multiverse is missing.** Worlds loaded after BlueMap starts are picked up on the next
`/bluemap reload` or server restart.

**Old chunks are missing.** Chunks last saved before Minecraft 1.13 are skipped until the server upgrades them.

**Which platforms?** Paper only. The plugin is not Folia-safe, and there is no Spigot, Fabric or Forge build.

**How do I remove it?** Delete the jar, `plugins/BlueMapHighlight/` and `<webroot>/assets/bluemap-highlight/`.

## Development

Needs JDK 21 or newer.

- Build and unit tests: `./gradlew build` → `build/libs/BlueMapHighlight-<version>.jar`
- End-to-end on a real Paper 26.3 + BlueMap 5.29 server (downloads both into `run/cache`; the server needs JDK 25):
  `JAVA_HOME=<jdk 25> python3 tools/e2e_paper.py [--client minecraft-client-26.3.jar] [--bluemap JAR]`
- Web client in headless Chrome (Node 22+): start a rendered test scene with `python3 tools/e2e_paper.py --serve`
  (prints `SERVING` when ready), then `node tools/browser_check.mjs "http://127.0.0.1:8199/#world" <screenshot dir>`.
  `--no-client` blocks `highlight.js` for a control screenshot.
- README images, from the same scene (needs gifski or ffmpeg):
  `node tools/capture_hero.mjs "http://127.0.0.1:8199/#world"`
- Performance:
  - Server thread under load (new chunks, unload storms, fluids/sand/TNT), JFR at 1 ms:
    `JAVA_HOME=<jdk 25> python3 tools/perf_paper.py [--label NAME] [--jar JAR]` → `run/perf/<label>.txt`
  - Region-file throughput: `./gradlew bench -Pbench.dir=<world>/region`
  - Browser frame times with a heavy layer: on the `--serve` scene run
    `python3 tools/perf/synth_layer.py run/server/bluemap/web --count 50000`, then
    `node tools/browser_perf.mjs "http://127.0.0.1:8199/#world"`
- The Node tools find Chrome on `PATH`, or take `--chrome PATH` / `$CHROME`. `--launcher FILE` /
  `$BMH_CHROME_LAUNCHER` starts it through your own wrapper module instead (see `tools/lib/chrome.mjs`).
- Release: set `version` in `build.gradle.kts`, commit, then push a matching tag (`git tag v0.1.0 && git push origin
  v0.1.0`). `.github/workflows/release.yml` builds the jar and publishes a GitHub release with it.

## License

[MIT](LICENSE)
