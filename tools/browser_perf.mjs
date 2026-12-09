// usage: node tools/browser_perf.mjs <map url> [--chrome PATH] [--launcher FILE] [--layer ID] [--seconds N]
// Frame times of the BlueMap webapp with a highlight layer hidden, then shown, while the camera turns over 0,0; meant
// for `e2e_paper.py --serve` plus tools/perf/synth_layer.py. Long tasks (>50 ms, e.g. building meshes) and JS heap
// are reported per phase. Without a GPU (SwiftShader) only the comparison between phases means anything.
import { openBrowser, takeOption } from "./lib/chrome.mjs";
import { READY, aim, setVisible } from "./lib/page.mjs";

const args = process.argv.slice(2);
const chrome = takeOption(args, "--chrome");
const launcher = takeOption(args, "--launcher", process.env.BMH_CHROME_LAUNCHER);
const layer = takeOption(args, "--layer", "chests");
const seconds = Number(takeOption(args, "--seconds", "6"));
const [url] = args;
if (!url) throw new Error("usage: browser_perf.mjs <map url>");
const log = (m) => process.stderr.write(`${m}\n`);

const LONG_TASKS = `window.__longTasks = [];
new PerformanceObserver((l) => l.getEntries().forEach((e) => window.__longTasks.push(e.duration)))
  .observe({ type: "longtask", buffered: true });`;

// turns the camera a little every frame for `seconds`, then reports frame-time stats
const FRAMES = `new Promise((resolve) => {
  const v = window.bluemap.mapViewer, cm = v.controlsManager, dt = [];
  let last = performance.now();
  const t0 = last;
  const step = (now) => {
    dt.push(now - last);
    last = now;
    cm.rotation += 0.004;
    v.redraw();
    if (now - t0 < ${seconds * 1000}) return requestAnimationFrame(step);
    dt.shift();
    dt.sort((a, b) => a - b);
    const q = (f) => dt[Math.min(dt.length - 1, Math.floor(dt.length * f))];
    resolve({ frames: dt.length, avg: dt.reduce((s, x) => s + x, 0) / dt.length, p50: q(0.5), p95: q(0.95),
      max: dt.at(-1) });
  };
  requestAnimationFrame(step);
})`;

const STATE = `(() => {
  let meshes = 0, visible = 0, boxes = 0;
  window.bluemap.mapViewer.markers.traverse((o) => {
    if (!o.isMesh || !o.userData?.markerSet) return;
    meshes++;
    let shown = o.visible;
    for (let p = o.parent; p && shown; p = p.parent) shown = p.visible;
    if (shown) visible++;
    boxes += (o.geometry.index?.count ?? 0) / 36;
  });
  const lt = window.__longTasks.splice(0);
  return { meshes, visible, boxes: boxes / 2, heapMB: performance.memory.usedJSHeapSize / 1e6,
    longTasks: lt.length, longTaskMs: lt.reduce((s, x) => s + x, 0), longestMs: Math.max(0, ...lt) };
})()`;

const fmt = (n) => (typeof n === "number" ? n.toFixed(1) : n);
const browser = await openBrowser({ chrome, launcher, log });
try {
  const { send, evaluate } = browser;
  await send("Page.addScriptToEvaluateOnNewDocument", { source: LONG_TASKS });
  await send("Page.navigate", { url });
  if (!(await evaluate(READY))) throw new Error("map never loaded");
  await evaluate(aim([0, 70, 0], { distance: 350, angle: 0.9 }));
  await new Promise((r) => setTimeout(r, 5000));
  const rows = [];
  for (const [name, on] of [["hidden", false], ["visible", true]]) {
    await evaluate(setVisible(`bluemap-highlight-${layer}`, on));
    await new Promise((r) => setTimeout(r, 3000));
    const frames = await evaluate(FRAMES);
    rows.push({ phase: name, ...frames, ...(await evaluate(STATE)) });
  }
  for (const r of rows) console.log(Object.entries(r).map(([k, v]) => `${k}=${fmt(v)}`).join(" "));
} finally {
  browser.close();
}
