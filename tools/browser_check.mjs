// usage: node tools/browser_check.mjs <map url> <out dir> [--chrome PATH] [--webperf DIR]
// Drives the real BlueMap webapp in headless Chrome against `e2e_paper.py --serve` (a ring of chests on the
// ground near 8,8, one buried) and checks the highlight layer: meshes loaded under their marker set, hidden by default, drawn in the layer
// color once toggled on, swapped for region dots when zoomed out, no page errors. Screenshots go to <out dir>.
// Chrome is launched through bluemap-rs's tools/webperf/box.mjs (capped systemd scope; this machine requires it).
import { mkdirSync, mkdtempSync, rmSync, writeFileSync } from "node:fs";
import { homedir, tmpdir } from "node:os";
import { join, resolve } from "node:path";

const args = process.argv.slice(2);
const option = (name, fallback) => {
  const at = args.indexOf(name);
  return at >= 0 ? args.splice(at, 2)[1] : fallback;
};
const chrome = option("--chrome", join(homedir(), ".cache/ms-playwright/chromium-1248/chrome-linux64/chrome"));
const webperf = resolve(option("--webperf", join(import.meta.dirname, "../../bluemap-rs/tools/webperf")));
// control run: blocks highlight.js and only screenshots, to tell our effects from the map's own
const noClient = args.includes("--no-client") && args.splice(args.indexOf("--no-client"), 1);
const [url, outDir] = args;
if (!outDir) throw new Error("usage: browser_check.mjs <map url> <out dir>");
const { installTeardown, launch, preflight, QUIET_CHROME_FLAGS, waitForTurn } = await import(join(webperf, "box.mjs"));
const { connect } = await import(join(webperf, "../../crates/bm-wasm/bench/devtools.mjs"));
const log = (m) => process.stderr.write(`${m}\n`);
const results = [];
const check = (name, ok, detail = "") => {
  results.push(ok);
  console.log(`[${ok ? "PASS" : "FAIL"}] ${name} ${detail}`);
};

// in the page: resolves once the map and a lowres tile are loaded (the client takes three.js classes from one)
const READY = `new Promise((resolve) => {
  const t0 = performance.now();
  const poll = () => {
    const map = window.bluemap?.mapViewer?.map;
    let lowres = false;
    (map?.lowresTileManager ?? []).forEach((m) => m.scene?.traverse((o) => (lowres ||= !!o.isMesh)));
    if ((map?.isLoaded && lowres) || performance.now() - t0 > 90000) return resolve(!!(map?.isLoaded && lowres));
    setTimeout(poll, 250);
  };
  poll();
})`;

// the scene's chests as served, to aim at their real height
const chests = await fetch(new URL("assets/bluemap-highlight/worlds/world/r.0.0.json", url)).then((r) => r.json())
  .then((r) => r.chests ?? []);
if (!chests.length) throw new Error("no chests in r.0.0.json: is e2e_paper.py --serve running?");
const n = chests.length / 3;
const [cx, cy, cz] = [0, 1, 2].map((a) => chests.filter((_, i) => i % 3 === a).reduce((s, v) => s + v, 0) / n + 0.5);

// in the page: moves the camera and waits until it stops, then 1.5 s more for the client's 250 ms tick
const AIM = (distance, angle) => `new Promise((resolve) => {
  const v = window.bluemap.mapViewer, cm = v.controlsManager;
  cm.position.set(${cx}, ${cy}, ${cz}); cm.distance = ${distance}; cm.angle = ${angle}; cm.rotation = 0.4;
  let last = null, still = 0;
  const t0 = performance.now();
  const settle = () => {
    const now = v.camera.position.toArray().map((p) => p.toFixed(2)).join();
    still = now === last ? still + 1 : 0;
    last = now;
    if (still < 5 && performance.now() - t0 < 20000) return requestAnimationFrame(settle);
    setTimeout(resolve, 1500);
  };
  requestAnimationFrame(settle);
})`;

// in the page: the client's meshes and where they hang
const MESHES = `(() => {
  const out = [];
  window.bluemap.mapViewer.markers.traverse((o) => {
    if (!o.isMesh || !o.userData?.markerSet) return;
    out.push({ set: o.userData.markerSet, visible: o.visible, inSet: o.parent?.data?.id === o.userData.markerSet,
      setVisible: !!o.parent?.visible, boxes: o.geometry.attributes.position.count / 24 });
  });
  return out;
})()`;

const setVisible = (id, on) => `(() => {
  const set = window.bluemap.mapViewer.markers.markerSets.get(${JSON.stringify(id)});
  if (set) set.visible = ${on};
  window.bluemap.mapViewer.redraw();
  return !!set;
})()`;

// in the page: pixels of the last frame within tol of rgb (the canvas keeps it: preserveDrawingBuffer)
const PIXELS = (rgb, tol) => `new Promise((resolve) => requestAnimationFrame(() => requestAnimationFrame(() => {
  const c = window.bluemap.mapViewer.renderer.domElement;
  const g = new OffscreenCanvas(c.width, c.height).getContext("2d");
  g.drawImage(c, 0, 0);
  const d = g.getImageData(0, 0, c.width, c.height).data, [r, gr, b] = ${JSON.stringify(rgb)};
  let n = 0;
  for (let i = 0; i < d.length; i += 4)
    if (Math.abs(d[i] - r) < ${tol} && Math.abs(d[i + 1] - gr) < ${tol} && Math.abs(d[i + 2] - b) < ${tol}) n++;
  resolve(n);
})))`;

const DOTS = `[...document.querySelectorAll("img")].filter((i) => i.src.includes("bluemap-highlight/dot-")
  && i.offsetParent !== null && getComputedStyle(i.closest(".bm-marker-html") ?? i).opacity !== "0").length`;

installTeardown(log);
if (!(await waitForTurn(10 * 60e3, log))) throw new Error("another webperf run stayed live for 10 min");
mkdirSync(outDir, { recursive: true });
preflight(2500);
const profile = mkdtempSync(join(tmpdir(), "bm-highlight-"));
const browser = launch(chrome, ["--headless=new", "--no-sandbox", "--remote-debugging-port=0",
  `--user-data-dir=${profile}`, "--enable-unsafe-swiftshader", "--window-size=960,600", "--no-first-run",
  ...QUIET_CHROME_FLAGS, "about:blank"], { cpus: 2, maxRssMB: 2500, maxSeconds: 300, tag: profile, log });
try {
  const errors = [], warnings = [];
  const send = await connect(profile, (m, p) => {
    if (m === "Runtime.exceptionThrown") errors.push(p.exceptionDetails.exception?.description ?? p.exceptionDetails.text);
    if (m === "Runtime.consoleAPICalled" && p.args.some((a) => String(a.value).includes("BlueMapHighlight")))
      warnings.push(p.args.map((a) => a.value ?? a.description).join(" "));
  });
  const evaluate = async (expression) =>
    (await send("Runtime.evaluate", { expression, awaitPromise: true, returnByValue: true })).result.value;
  const shot = async (file) => writeFileSync(join(outDir, file),
    Buffer.from((await send("Page.captureScreenshot", { format: "png" })).data, "base64"));
  await send("Page.enable");
  await send("Runtime.enable");
  if (noClient) {
    await send("Network.enable");
    await send("Network.setBlockedURLs", { urls: ["*bluemap-highlight/highlight.js*"] });
  }
  // first visit: every marker set at its default visibility
  await send("Page.navigate", { url });
  check("map and lowres loaded", await evaluate(READY));
  if (noClient) {
    await evaluate(AIM(140, 0.7));
    await shot("0-control.png");
  } else {
    await checkLayer(evaluate, shot);
  }
  check("no page errors", errors.length === 0, errors.slice(0, 3).join(" | "));
  check("no client warnings", warnings.length === 0, warnings.slice(0, 3).join(" | "));
} finally {
  browser.stop();
  rmSync(profile, { recursive: true, force: true, maxRetries: 5, retryDelay: 200 });
}
console.log(`\n${results.filter(Boolean).length}/${results.length} checks passed`);
process.exit(results.every(Boolean) ? 0 : 1);

async function checkLayer(evaluate, shot) {
  await evaluate(AIM(45, 0.9));
  const meshes = await evaluate(MESHES);
  const chests = meshes.filter((m) => m.set === "bluemap-highlight-chests");
  check("chest meshes built", chests.length >= 2 && chests.some((m) => m.boxes >= 6), JSON.stringify(chests));
  check("meshes parented to their marker set", meshes.length > 0 && meshes.every((m) => m.inSet));
  check("layer hidden by default", chests.every((m) => !m.setVisible));
  const orange = [255, 176, 32];
  const before = await evaluate(PIXELS(orange, 40));
  await shot("1-hidden.png");

  check("toggle chests on", await evaluate(setVisible("bluemap-highlight-chests", true)));
  await evaluate(AIM(44, 0.9));
  const after = await evaluate(PIXELS(orange, 40));
  // a chest is ~10 px across from here; the scene has 7
  check("outlines drawn in layer color", after >= 50 && after > before * 4, `${before} → ${after} px`);
  await shot("2-chests.png");

  await evaluate(setVisible("bluemap-highlight-diamonds", true));
  await evaluate(AIM(140, 0.7));
  await shot("3-diamonds-xray.png");

  await evaluate(AIM(2500, 0.3));
  const far = await evaluate(MESHES);
  check("outlines hidden when zoomed out", far.every((m) => !m.visible));
  check("region dots shown when zoomed out", (await evaluate(DOTS)) > 0);
  await shot("4-far.png");

  await evaluate(AIM(44, 0.9));
  check("outlines back when zooming in", (await evaluate(MESHES)).some((m) => m.visible));
}
