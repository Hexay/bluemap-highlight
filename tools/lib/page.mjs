// Expressions evaluated in the BlueMap webapp page, and the test scene they aim at.

// resolves once the map and a lowres tile are loaded (the client takes three.js classes from one)
export const READY = `new Promise((resolve) => {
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

// the chests of `e2e_paper.py --serve` as served: their centre, to aim at their real height
export async function sceneCenter(url) {
  const chests = await fetch(new URL("assets/bluemap-highlight/worlds/world/r.0.0.json", url)).then((r) => r.json())
    .then((r) => r.chests ?? []);
  if (!chests.length) throw new Error("no chests in r.0.0.json: is e2e_paper.py --serve running?");
  const n = chests.length / 3;
  return [0, 1, 2].map((a) => chests.filter((_, i) => i % 3 === a).reduce((s, v) => s + v, 0) / n + 0.5);
}

const place = ([x, y, z], { distance, angle, rotation = 0.4 }) =>
  `cm.position.set(${x}, ${y}, ${z}); cm.distance = ${distance}; cm.angle = ${angle}; cm.rotation = ${rotation};`;

// moves the camera and waits until it stops, then 1.5 s more for the client's 250 ms tick
export const aim = (center, camera) => `new Promise((resolve) => {
  const v = window.bluemap.mapViewer, cm = v.controlsManager;
  ${place(center, camera)}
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

// moves the camera and resolves once that frame is drawn: for frame-by-frame capture
export const frame = (center, camera) => `new Promise((resolve) => {
  const v = window.bluemap.mapViewer, cm = v.controlsManager;
  ${place(center, camera)}
  v.redraw();
  requestAnimationFrame(() => requestAnimationFrame(resolve));
})`;

export const setVisible = (markerSet, on) => `(() => {
  const set = window.bluemap.mapViewer.markers.markerSets.get(${JSON.stringify(markerSet)});
  if (set) set.visible = ${on};
  window.bluemap.mapViewer.redraw();
  return !!set;
})()`;
