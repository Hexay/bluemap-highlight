# BlueMapHighlight

Paper plugin that highlights configurable blocks (chests, spawners, ores, …) on [BlueMap](https://bluemap.bluecolored.de)
as a toggleable 3D layer. Works with Java BlueMap and with bluemap-rs; it only uses BlueMapAPI and the webroot.

- **Near the camera:** glowing block outlines, shown faintly through terrain.
- **Zoomed out:** one dot per 512×512 region with its block count.
- **One toggle per layer** in BlueMap's marker menu.

> **Every enabled layer is public.** Block positions are static files in BlueMap's webroot; anyone who can open the map
> can download them, toggled on or not. Don't enable layers (e.g. chests) you wouldn't publish.

## Install

1. Build: `./gradlew build` → `build/libs/BlueMapHighlight-<version>.jar` (needs JDK 21+).
2. Drop it into `plugins/` next to BlueMap and start the server.
3. Edit `plugins/BlueMapHighlight/config.yml` (layers, colors, outline distance) and restart.

Commands (`bluemaphighlight.admin`, op by default): `/bmhighlight status`, `/bmhighlight scan` (rescan every region
file, e.g. after editing the world offline).

## How it finds blocks

| Source | When | Notes |
|---|---|---|
| Region files (`.mca`) | Startup, `/bmhighlight scan` | Async, never loads chunks. Only files changed since their last scan; any config change to layers rescans all. Sections whose palette lacks a target block are skipped without unpacking. |
| Chunk snapshot | Block events (place, break, explode, pistons, fluids, growth, …), after `rescan-delay` | The whole chunk is rescanned, so missed details self-correct. |
| Chunk snapshot | Chunk unload, new chunks | Catches changes that fire no event (WorldEdit, `/fill`, other plugins). |

A chunk scanned live is never overwritten by older region-file data in the same session.

Supported chunk formats: 1.13+ (palette-based) including 26.3's `{id}`/bare-name palettes. Pre-1.13 chunks are
ignored; they get picked up once the server upgrades them.

## Output

Under `<webroot>/assets/bluemap-highlight/`:

- `config.json`: layers, outline distance, map id → world folder
- `worlds/<world>/index.json`: region → version (cache-busting)
- `worlds/<world>/r.<x>.<z>.json`: `{"<layer>": [x, y, z, x, y, z, …]}`
- `highlight.js`, `dot-<layer>.svg`

Scan bookkeeping (region file mtimes, config fingerprint) lives in `plugins/BlueMapHighlight/state/`, not the webroot.

## Web client

`highlight.js` is registered through `WebApp.registerScript`. It takes three.js classes from the webapp's own lowres tiles
(three is bundled, not global), loads region files within reach of the camera, and builds one merged mesh per region and
layer (two passes: x-ray and depth-tested). The meshes are children of the layer's BlueMap marker set, so the marker
menu toggle hides them. The region dots are ordinary POI markers with `minDistance = outline-distance`.

## Limits

- `max-blocks` caps each layer per world. Common blocks (stone, water) make huge files: keep layers to rare blocks.
- Worlds loaded after BlueMap starts (e.g. Multiverse) are picked up on the next BlueMap reload or server restart.
- Paper only; not Folia-safe.

## Development

- Unit tests: `./gradlew test`
- End-to-end on a real Paper 26.3 + BlueMap 5.29 server (downloads both into `run/cache`, needs JDK 25):
  `JAVA_HOME=~/.jdks/temurin-25 python3 tools/e2e_paper.py [--client minecraft-client-26.3.jar] [--bluemap JAR]`
- Web client in headless Chrome: start a rendered test scene with `e2e_paper.py --serve` (prints `SERVING` when
  ready), then `node tools/browser_check.mjs "http://127.0.0.1:8199/#world" <screenshot dir>`. It launches Chrome
  through bluemap-rs's `tools/webperf/box.mjs` (`--webperf DIR` if bluemap-rs isn't a sibling checkout);
  `--no-client` blocks `highlight.js` for a control screenshot.
