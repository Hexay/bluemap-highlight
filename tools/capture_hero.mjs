// usage: node tools/capture_hero.mjs <map url> [out dir] [--chrome PATH] [--launcher FILE] [--width 720] [--fps 12]
//        [--quality 70] [--frames DIR]  (gifski quality; keeps the GIF's frames in DIR)
// Renders the README images from `e2e_paper.py --serve`: hero.png (outlines on) and hero.gif (orbit, layers toggled
// on, zoom out to the region dots). Frames are captured one by one, so slow software rendering still plays smoothly.
// Encodes with gifski when it is on PATH, else ffmpeg (about twice the size). Chrome options: see lib/chrome.mjs.
import { spawnSync } from "node:child_process";
import { mkdirSync, mkdtempSync, readdirSync, rmSync, statSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { openBrowser, takeOption } from "./lib/chrome.mjs";
import { READY, aim, frame, sceneCenter, setVisible } from "./lib/page.mjs";

const args = process.argv.slice(2);
const chrome = takeOption(args, "--chrome");
const launcher = takeOption(args, "--launcher", process.env.BMH_CHROME_LAUNCHER);
const width = Number(takeOption(args, "--width", 720));
const fps = Number(takeOption(args, "--fps", 12));
const quality = Number(takeOption(args, "--quality", 70));
const keptFrames = takeOption(args, "--frames");
const [url, outDir = join(import.meta.dirname, "../docs/images")] = args;
if (!url) throw new Error("usage: capture_hero.mjs <map url> [out dir]");
const log = (m) => process.stderr.write(`${m}\n`);

const CHESTS = "bluemap-highlight-chests";
const DIAMONDS = "bluemap-highlight-diamonds";
const NEAR = { distance: 24, angle: 1.18 };
const WIDE = { distance: 120, angle: 0.85 };
// well past outline-distance: the region dots fade in over the first few hundred blocks
const FAR = { distance: 750, angle: 0.65 };
const STILL = { distance: 32, angle: 1.13, rotation: 0.6 };
// a narrow arc: the test scene's icebergs hide the chests from most other directions
const ORBIT_FROM = 0.64;
const ORBIT_PER_SECOND = -0.02;
// [seconds, camera at the end of the shot, marker set shown at its start]
const SHOTS = [
  [1.2, NEAR],
  [2.6, NEAR, CHESTS],
  [2.4, WIDE, DIAMONDS],
  [1.4, WIDE],
  [2.2, FAR],
  [1.6, FAR],
];

// in the page: resolves once every hires tile in view has its model
const TILES = `new Promise((resolve) => {
  const t0 = performance.now();
  const poll = () => {
    const m = window.bluemap.mapViewer.map.hiresTileManager;
    const tiles = [...m.tiles.values()];
    if ((tiles.length && tiles.every((t) => t.model) && !m.currentlyLoading) || performance.now() - t0 > 60000)
      return resolve(tiles.length);
    setTimeout(poll, 250);
  };
  poll();
})`;

const ease = (t) => t * t * (3 - 2 * t);
// zooming is multiplicative: interpolate the distance in log space
const between = (a, b, t) => ({ distance: Math.exp(Math.log(a.distance) + (Math.log(b.distance) - Math.log(a.distance)) * t),
  angle: a.angle + (b.angle - a.angle) * t });

function encodeGif(framesDir, file) {
  const input = join(framesDir, "%04d.png");
  if (spawnSync("gifski", ["--version"], { stdio: "ignore" }).status === 0) {
    const frames = readdirSync(framesDir).filter((f) => f.endsWith(".png")).sort().map((f) => join(framesDir, f));
    return spawnSync("gifski", ["--quiet", "--fps", String(fps), "--width", String(width), "--quality", String(quality),
      "-o", file, ...frames], { stdio: "inherit" }).status === 0;
  }
  const filter = `scale=${width}:-1:flags=lanczos,split[a][b];[a]palettegen=max_colors=160:stats_mode=diff[p];`
    + "[b][p]paletteuse=dither=bayer:bayer_scale=4:diff_mode=rectangle";
  return spawnSync("ffmpeg", ["-y", "-loglevel", "error", "-framerate", String(fps), "-i", input, "-vf", filter, file],
    { stdio: "inherit" }).status === 0;
}

const center = await sceneCenter(url);
mkdirSync(outDir, { recursive: true });
const framesDir = keptFrames ?? mkdtempSync(join(tmpdir(), "bm-highlight-frames-"));
mkdirSync(framesDir, { recursive: true });
const browser = await openBrowser({ chrome, launcher, log, viewport: [1280, 720], maxSeconds: 900 });
try {
  const { send, evaluate } = browser;
  await send("Page.navigate", { url });
  if (!(await evaluate(READY))) throw new Error("the map did not load");
  // visit every shot once so its tiles are loaded before recording
  for (const camera of [FAR, WIDE, STILL, NEAR]) {
    await evaluate(aim(center, camera));
    await evaluate(TILES);
  }

  await evaluate(setVisible(CHESTS, true));
  await evaluate(setVisible(DIAMONDS, true));
  await evaluate(aim(center, STILL));
  writeFileSync(join(outDir, "hero.png"), await browser.screenshot());
  await evaluate(setVisible(CHESTS, false));
  await evaluate(setVisible(DIAMONDS, false));

  let count = 0, from = SHOTS[0][1];
  for (const [seconds, to, show] of SHOTS) {
    if (show) await evaluate(setVisible(show, true));
    const frames = Math.round(seconds * fps);
    for (let f = 1; f <= frames; f++) {
      const camera = { ...between(from, to, ease(f / frames)), rotation: ORBIT_FROM + (count / fps) * ORBIT_PER_SECOND };
      await evaluate(frame(center, camera));
      writeFileSync(join(framesDir, `${String(count++).padStart(4, "0")}.png`), await browser.screenshot());
    }
    from = to;
    log(`${count} frames`);
  }
  if (!encodeGif(framesDir, join(outDir, "hero.gif"))) throw new Error("encoding hero.gif failed");
  for (const file of ["hero.png", "hero.gif"])
    console.log(`${join(outDir, file)} ${(statSync(join(outDir, file)).size / 1024).toFixed(0)} KiB`);
} finally {
  browser.close();
  if (!keptFrames) rmSync(framesDir, { recursive: true, force: true });
}
