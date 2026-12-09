// usage: node tools/browser_check.mjs <map url> <out dir> [--chrome PATH] [--launcher FILE] [--no-client]
// Drives the real BlueMap webapp in headless Chrome against `e2e_paper.py --serve` and checks the highlight layer:
// meshes loaded under their marker set, hidden by default, drawn in the layer color once toggled on, swapped for
// region dots when zoomed out, no page errors. Screenshots go to <out dir>. Chrome options: see lib/chrome.mjs.
import { mkdirSync, writeFileSync } from "node:fs";
import { join } from "node:path";
import { openBrowser, takeFlag, takeOption } from "./lib/chrome.mjs";
import { READY, aim, sceneCenter, setVisible } from "./lib/page.mjs";

const args = process.argv.slice(2);
const chrome = takeOption(args, "--chrome");
const launcher = takeOption(args, "--launcher", process.env.BMH_CHROME_LAUNCHER);
// control run: blocks highlight.js and only screenshots, to tell our effects from the map's own
const noClient = takeFlag(args, "--no-client");
const [url, outDir] = args;
if (!outDir) throw new Error("usage: browser_check.mjs <map url> <out dir>");
const log = (m) => process.stderr.write(`${m}\n`);
const results = [];
const check = (name, ok, detail = "") => {
  results.push(ok);
  console.log(`[${ok ? "PASS" : "FAIL"}] ${name} ${detail}`);
};

const center = await sceneCenter(url);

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

const SET_VISIBLE = (id) => `window.bluemap.mapViewer.markers.markerSets.get(${JSON.stringify(id)})?.visible`;

const DOTS =`[...document.querySelectorAll("img")].filter((i) => i.src.includes("bluemap-highlight/dot-")
  && i.offsetParent !== null && getComputedStyle(i.closest(".bm-marker-html") ?? i).opacity !== "0").length`;

mkdirSync(outDir, { recursive: true });
const errors = [], warnings = [];
const browser = await openBrowser({ chrome, launcher, log, onEvent: (m, p) => {
  if (m === "Runtime.exceptionThrown") errors.push(p.exceptionDetails.exception?.description ?? p.exceptionDetails.text);
  if (m === "Runtime.consoleAPICalled" && p.args.some((a) => String(a.value).includes("BlueMapHighlight")))
    warnings.push(p.args.map((a) => a.value ?? a.description).join(" "));
} });
try {
  const { send, evaluate } = browser;
  const shot = async (file) => writeFileSync(join(outDir, file), await browser.screenshot());
  if (noClient) {
    await send("Network.enable");
    await send("Network.setBlockedURLs", { urls: ["*bluemap-highlight/highlight.js*"] });
  }
  // first visit: every marker set at its default visibility
  await send("Page.navigate", { url });
  check("map and lowres loaded", await evaluate(READY));
  if (noClient) {
    await evaluate(aim(center, { distance: 140, angle: 0.7 }));
    await shot("0-control.png");
  } else {
    await checkLayer(evaluate, shot);
  }
  check("no page errors", errors.length === 0, errors.slice(0, 3).join(" | "));
  check("no client warnings", warnings.length === 0, warnings.slice(0, 3).join(" | "));
} finally {
  browser.close();
}
console.log(`\n${results.filter(Boolean).length}/${results.length} checks passed`);
process.exit(results.every(Boolean) ? 0 : 1);

async function checkLayer(evaluate, shot) {
  await evaluate(aim(center, { distance: 45, angle: 0.9 }));
  // hidden layers are downloaded but not built
  check("layer hidden by default, nothing built", (await evaluate(MESHES)).length === 0
    && (await evaluate(SET_VISIBLE("bluemap-highlight-chests"))) === false);
  const orange = [255, 176, 32];
  const before = await evaluate(PIXELS(orange, 40));
  await shot("1-hidden.png");

  check("toggle chests on", await evaluate(setVisible("bluemap-highlight-chests", true)));
  await evaluate(aim(center, { distance: 44, angle: 0.9 }));
  const meshes = await evaluate(MESHES);
  const chests = meshes.filter((m) => m.set === "bluemap-highlight-chests");
  check("chest meshes built", chests.length >= 2 && chests.some((m) => m.boxes >= 6), JSON.stringify(chests));
  check("meshes parented to their marker set", meshes.length > 0 && meshes.every((m) => m.inSet));
  const after = await evaluate(PIXELS(orange, 40));
  // a chest is ~10 px across from here; the scene has 7
  check("outlines drawn in layer color", after >= 50 && after > before * 4, `${before} → ${after} px`);
  await shot("2-chests.png");

  await evaluate(setVisible("bluemap-highlight-diamonds", true));
  await evaluate(aim(center, { distance: 140, angle: 0.7 }));
  await shot("3-diamonds-xray.png");

  await evaluate(aim(center, { distance: 2500, angle: 0.3 }));
  const far = await evaluate(MESHES);
  check("outlines hidden when zoomed out", far.every((m) => !m.visible));
  check("region dots shown when zoomed out", (await evaluate(DOTS)) > 0);
  await shot("4-far.png");

  await evaluate(aim(center, { distance: 44, angle: 0.9 }));
  check("outlines back when zooming in", (await evaluate(MESHES)).some((m) => m.visible));
}
