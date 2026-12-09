// BlueMapHighlight web client: draws highlighted blocks as 3D outlines near the camera (README "How it works").
(() => {
  "use strict";
  const BASE = "assets/bluemap-highlight/";
  const REGION = 512;
  const TICK_MS = 250;
  const INDEX_REFRESH_MS = 15000;
  const EXPAND = 0.02;
  const CELL = 64;

  const VERTEX = `
#include <common>
#include <logdepthbuf_pars_vertex>
varying vec2 vUv;
void main() {
  vUv = uv;
  gl_Position = projectionMatrix * modelViewMatrix * vec4(position, 1.0);
  #include <logdepthbuf_vertex>
}`;
  const FRAGMENT = `
#include <logdepthbuf_pars_fragment>
uniform vec3 color;
uniform float opacity;
uniform float fill;
varying vec2 vUv;
void main() {
  #include <logdepthbuf_fragment>
  vec2 d = min(vUv, 1.0 - vUv);
  float e = min(d.x, d.y);
  float w = max(fwidth(e) * 1.5, 0.04);
  float edge = 1.0 - smoothstep(w * 0.5, w, e);
  gl_FragColor = vec4(color, mix(fill, 1.0, edge) * opacity);
}`;
  // [corner xyz] ×4 per face; uv runs 0→1 around each quad so the shader finds its edges
  const FACES = [
    [[1, 0, 0], [1, 1, 0], [1, 1, 1], [1, 0, 1]],
    [[0, 0, 1], [0, 1, 1], [0, 1, 0], [0, 0, 0]],
    [[0, 1, 0], [0, 1, 1], [1, 1, 1], [1, 1, 0]],
    [[0, 0, 0], [1, 0, 0], [1, 0, 1], [0, 0, 1]],
    [[1, 0, 1], [1, 1, 1], [0, 1, 1], [0, 0, 1]],
    [[0, 0, 0], [0, 1, 0], [1, 1, 0], [1, 0, 0]],
  ];
  const UVS = [[0, 0], [0, 1], [1, 1], [1, 0]];
  // occluded parts show faintly (x-ray), visible parts at full strength
  const PASSES = [
    { depthTest: false, opacity: 0.35, fill: 0.06, renderOrder: 1000 },
    { depthTest: true, opacity: 1.0, fill: 0.18, renderOrder: 1001 },
  ];

  let config = null;
  let three = null;
  let materials = null; // layer id → [material per pass]
  let view = null; // the current map: { mapId, dir, versions, indexAt, regions: Map<key, region> }

  // config.json from plugin versions before draw-distance has none
  const drawDistance = () => config.drawDistance ?? Math.max(config.outlineDistance * 1.5, 256);

  const fetchJson = (url) =>
    fetch(url, { cache: "no-cache" }).then((r) => (r.ok ? r.json() : null)).catch(() => null);

  // three.js is bundled into the webapp, not global: take its classes from a lowres tile, the topmost class in each
  // chain that still passes the check (PlaneGeometry → BufferGeometry, Float32BufferAttribute → BufferAttribute)
  function topmost(ctor, check) {
    let found = null;
    for (let c = ctor; c && c !== Function.prototype; c = Object.getPrototypeOf(c)) {
      try {
        if (check(c)) found = c;
      } catch {
        // constructor needs arguments: not the base class we want
      }
    }
    return found;
  }

  function findThree(map) {
    let mesh = null;
    (map.lowresTileManager ?? []).forEach((m) => m.scene?.traverse((o) => (mesh ??= o.isMesh ? o : null)));
    if (!mesh?.geometry?.attributes?.position || !mesh.material?.isShaderMaterial) return null;
    const t = {
      Mesh: topmost(mesh.constructor, (c) => new c().isMesh),
      BufferGeometry: topmost(mesh.geometry.constructor, (c) => new c().isBufferGeometry),
      BufferAttribute: topmost(mesh.geometry.attributes.position.constructor,
        (c) => new c(new Float32Array(3), 3).isBufferAttribute),
      ShaderMaterial: topmost(mesh.material.constructor, (c) => new c().isShaderMaterial),
    };
    return Object.values(t).every(Boolean) ? t : null;
  }

  const rgb = (hex) => [1, 3, 5].map((i) => parseInt(hex.slice(i, i + 2), 16) / 255);

  function createMaterials() {
    const out = new Map();
    for (const layer of config.layers) {
      out.set(layer.id, PASSES.map((p) => new three.ShaderMaterial({
        vertexShader: VERTEX,
        fragmentShader: FRAGMENT,
        uniforms: { color: { value: rgb(layer.color) }, opacity: { value: p.opacity }, fill: { value: p.fill } },
        transparent: true,
        depthWrite: false,
        depthTest: p.depthTest,
        side: 2, // DoubleSide
      })));
    }
    return out;
  }

  function boxGeometry(xyz, originX, originZ) {
    const n = xyz.length / 3;
    const positions = new Float32Array(n * 72);
    const uvs = new Float32Array(n * 48);
    const index = new Uint32Array(n * 36);
    let p = 0, u = 0, i = 0, v = 0;
    for (let b = 0; b < xyz.length; b += 3) {
      const x = xyz[b] - originX, y = xyz[b + 1], z = xyz[b + 2] - originZ;
      for (const face of FACES) {
        face.forEach((c, k) => {
          positions[p++] = x + (c[0] ? 1 + EXPAND : -EXPAND);
          positions[p++] = y + (c[1] ? 1 + EXPAND : -EXPAND);
          positions[p++] = z + (c[2] ? 1 + EXPAND : -EXPAND);
          uvs[u++] = UVS[k][0];
          uvs[u++] = UVS[k][1];
        });
        index.set([v, v + 1, v + 2, v, v + 2, v + 3], i);
        i += 6;
        v += 4;
      }
    }
    const g = new three.BufferGeometry();
    g.setAttribute("position", new three.BufferAttribute(positions, 3));
    g.setAttribute("uv", new three.BufferAttribute(uvs, 2));
    g.setIndex(new three.BufferAttribute(index, 1));
    g.computeBoundingSphere();
    return g;
  }

  // one geometry per CELL×CELL column of the region, so only cells within draw distance are drawn
  function buildLayer(layer, xyz) {
    const cells = new Map();
    for (let b = 0; b < xyz.length; b += 3) {
      const key = `${Math.floor(xyz[b] / CELL)},${Math.floor(xyz[b + 2] / CELL)}`;
      const cell = cells.get(key) ?? [];
      cell.push(xyz[b], xyz[b + 1], xyz[b + 2]);
      cells.set(key, cell);
    }
    const meshes = [];
    for (const [key, cellXyz] of cells) {
      const [x0, z0] = key.split(",").map((c) => Number(c) * CELL);
      const geometry = boxGeometry(cellXyz, x0, z0);
      materials.get(layer.id).forEach((material, pass) => {
        const mesh = new three.Mesh(geometry, material);
        mesh.position.set(x0, 0, z0);
        mesh.renderOrder = PASSES[pass].renderOrder;
        mesh.raycast = () => {}; // keep clicks for the map and markers
        mesh.userData.markerSet = layer.markerSet;
        meshes.push(mesh);
      });
    }
    return meshes;
  }

  // horizontal distance from (cx, cz) to the nearest point of the mesh's cell
  function cellDistance(mesh, cx, cz) {
    const { x, z } = mesh.position;
    const dx = Math.max(x - cx, 0, cx - (x + CELL));
    const dz = Math.max(z - cz, 0, cz - (z + CELL));
    return Math.hypot(dx, dz);
  }

  // a layer's meshes are built the first time its marker set is shown: hidden layers cost a download, nothing more
  function buildShown(region, root) {
    for (const layer of config.layers) {
      if (region.built.has(layer.id) || !root?.markerSets?.get(layer.markerSet)?.visible) continue;
      region.built.add(layer.id);
      const xyz = region.data?.[layer.id];
      if (xyz?.length) region.meshes.push(...buildLayer(layer, xyz));
    }
  }

  function disposeRegion(region) {
    const geometries = new Set();
    for (const mesh of region.meshes ?? []) {
      mesh.parent?.remove(mesh);
      geometries.add(mesh.geometry);
    }
    geometries.forEach((g) => g.dispose());
    region.meshes = [];
    region.built = new Set();
  }

  function resetView() {
    view?.regions.forEach(disposeRegion);
    view = null;
  }

  async function refreshIndex(v) {
    v.indexAt = Date.now();
    const index = await fetchJson(`${BASE}worlds/${v.dir}/index.json`);
    if (index?.regions && view === v) v.versions = index.regions;
  }

  async function loadRegion(v, key, version) {
    const region = v.regions.get(key) ?? { key, version: null, data: null, meshes: [], built: new Set() };
    region.loading = true;
    v.regions.set(key, region);
    const [rx, rz] = key.split(",");
    const data = await fetchJson(`${BASE}worlds/${v.dir}/r.${rx}.${rz}.json?v=${version}`);
    region.loading = false;
    if (view !== v || !data) return;
    disposeRegion(region);
    region.data = data;
    region.version = version;
  }

  // regions within reach of the camera target are loaded (with a margin against pop-in while panning), farther dropped
  function syncRegions(v, cx, cz, near) {
    const reach = drawDistance() + 2 * CELL;
    for (const [key, version] of Object.entries(near ? v.versions : {})) {
      const [rx, rz] = key.split(",").map(Number);
      const dx = Math.max(rx * REGION - cx, 0, cx - (rx + 1) * REGION);
      const dz = Math.max(rz * REGION - cz, 0, cz - (rz + 1) * REGION);
      if (Math.max(dx, dz) > reach) continue;
      const region = v.regions.get(key);
      if (!region || (!region.loading && region.version !== version)) loadRegion(v, key, version);
    }
    for (const [key, region] of v.regions) {
      const [rx, rz] = key.split(",").map(Number);
      const far = Math.abs((rx + 0.5) * REGION - cx) > reach + REGION || Math.abs((rz + 0.5) * REGION - cz) > reach + REGION;
      if (!region.loading && (far || !(key in v.versions))) {
        disposeRegion(region);
        v.regions.delete(key);
      }
    }
  }

  // outlines live inside their layer's marker set, so the webapp's marker toggle shows and hides them
  function attachMeshes(v, root, near, cx, cz) {
    let changed = false;
    const limit = drawDistance();
    for (const region of v.regions.values()) {
      if (near) buildShown(region, root);
      for (const mesh of region.meshes) {
        const set = root?.markerSets?.get(mesh.userData.markerSet);
        if (set && mesh.parent !== set) {
          mesh.parent?.remove(mesh);
          set.add(mesh);
          changed = true;
        }
        const visible = near && cellDistance(mesh, cx, cz) <= limit;
        if (mesh.visible !== visible) {
          mesh.visible = visible;
          changed = true;
        }
      }
    }
    return changed;
  }

  function tick() {
    const viewer = globalThis.bluemap?.mapViewer;
    const map = viewer?.map;
    if (!config || !map?.isLoaded) return;
    const mapId = map.data?.id;
    if (view?.mapId !== mapId) {
      resetView();
      const dir = config.maps?.[mapId];
      if (!dir) return;
      view = { mapId, dir, versions: {}, indexAt: 0, regions: new Map() };
    }
    if (!three) {
      three = findThree(map);
      if (!three) return;
      materials = createMaterials();
    }
    if (Date.now() - view.indexAt > INDEX_REFRESH_MS) refreshIndex(view);
    const controls = viewer.controlsManager;
    const near = controls.distance < config.outlineDistance;
    const { x, z } = controls.position;
    syncRegions(view, x, z, near);
    if (attachMeshes(view, viewer.markers, near, x, z)) viewer.redraw?.();
  }

  fetchJson(`${BASE}config.json`).then((c) => {
    if (!c?.layers?.length) return;
    config = c;
    setInterval(() => {
      try {
        tick();
      } catch (error) {
        console.warn("BlueMapHighlight:", error);
      }
    }, TICK_MS);
  });
})();
