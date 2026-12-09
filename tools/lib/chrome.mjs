// Headless Chrome over the DevTools protocol, for the tools in this folder.
import { spawn, spawnSync } from "node:child_process";
import { mkdtempSync, readFileSync, rmSync } from "node:fs";
import { tmpdir } from "node:os";
import { join, resolve } from "node:path";
import { pathToFileURL } from "node:url";
import { setTimeout as sleep } from "node:timers/promises";

const CHROME_NAMES = ["google-chrome", "google-chrome-stable", "chromium", "chromium-browser", "chrome"];

export function takeOption(args, name, fallback) {
  const at = args.indexOf(name);
  return at >= 0 ? args.splice(at, 2)[1] : fallback;
}

export function takeFlag(args, name) {
  const at = args.indexOf(name);
  if (at >= 0) args.splice(at, 1);
  return at >= 0;
}

export function findChrome(explicit) {
  const path = explicit ?? process.env.CHROME
    ?? CHROME_NAMES.find((name) => spawnSync(name, ["--version"], { stdio: "ignore" }).status === 0);
  if (!path) throw new Error("Chrome not found: pass --chrome PATH or set $CHROME");
  return path;
}

async function pageSocket(profile) {
  for (let attempt = 0; attempt < 150; attempt++) {
    try {
      const port = readFileSync(join(profile, "DevToolsActivePort"), "utf8").split("\n")[0].trim();
      const targets = await (await fetch(`http://127.0.0.1:${port}/json/list`)).json();
      const page = targets.find((t) => t.type === "page");
      if (page) return page.webSocketDebuggerUrl;
    } catch {
      // not up yet
    }
    await sleep(200);
  }
  throw new Error("the browser's DevTools port never opened");
}

async function connect(profile, onEvent) {
  const socket = new WebSocket(await pageSocket(profile));
  await new Promise((done, fail) => ((socket.onopen = done), (socket.onerror = fail)));
  let nextId = 0;
  const pending = new Map();
  socket.onmessage = ({ data }) => {
    const m = JSON.parse(data);
    if (!m.id) return onEvent(m.method, m.params);
    const { done, fail } = pending.get(m.id);
    pending.delete(m.id);
    return m.error ? fail(new Error(m.error.message)) : done(m.result);
  };
  socket.onclose = () => {
    for (const { fail } of pending.values()) fail(new Error("the browser closed the DevTools connection"));
    pending.clear();
  };
  return (method, params = {}) =>
    new Promise((done, fail) => {
      pending.set(++nextId, { done, fail });
      socket.send(JSON.stringify({ id: nextId, method, params }));
    });
}

function spawnPlain(chrome, chromeArgs) {
  const child = spawn(chrome, chromeArgs, { stdio: "ignore" });
  const stop = () => child.kill();
  process.on("exit", stop);
  return { stop };
}

// A launcher module (--launcher FILE or $BMH_CHROME_LAUNCHER) replaces the plain spawn on machines that must run
// Chrome resource-capped: it exports launch(cmd, args, limits) → { stop() } and optionally installTeardown(log),
// waitForTurn(ms, log), preflight(maxRssMB) and QUIET_CHROME_FLAGS.
async function spawnWith(launcherPath, chrome, chromeArgs, { maxSeconds, maxRssMB, profile, log }) {
  const launcher = await import(pathToFileURL(resolve(launcherPath)).href);
  launcher.installTeardown?.(log);
  if (launcher.waitForTurn && !(await launcher.waitForTurn(10 * 60e3, log)))
    throw new Error("another browser run stayed live for 10 min");
  launcher.preflight?.(maxRssMB);
  return launcher.launch(chrome, [...chromeArgs.slice(0, -1), ...(launcher.QUIET_CHROME_FLAGS ?? []), chromeArgs.at(-1)],
    { cpus: 2, maxRssMB, maxSeconds, tag: profile, log });
}

// Returns { send, evaluate, screenshot, close }; protocol events go to onEvent(method, params).
export async function openBrowser({ chrome, launcher = process.env.BMH_CHROME_LAUNCHER, viewport = [960, 600],
  maxSeconds = 300, maxRssMB = 2500, log = () => {}, onEvent = () => {} }) {
  const profile = mkdtempSync(join(tmpdir(), "bm-highlight-"));
  const [width, height] = viewport;
  const chromeArgs = ["--headless=new", "--no-sandbox", "--remote-debugging-port=0", `--user-data-dir=${profile}`,
    "--enable-unsafe-swiftshader", `--window-size=${width},${height}`, "--no-first-run", "about:blank"];
  const limits = { maxSeconds, maxRssMB, profile, log };
  const browser = launcher ? await spawnWith(launcher, findChrome(chrome), chromeArgs, limits)
    : spawnPlain(findChrome(chrome), chromeArgs);
  const close = () => {
    browser.stop();
    rmSync(profile, { recursive: true, force: true, maxRetries: 5, retryDelay: 200 });
  };
  try {
    const send = await connect(profile, onEvent);
    const evaluate = async (expression) =>
      (await send("Runtime.evaluate", { expression, awaitPromise: true, returnByValue: true })).result.value;
    const screenshot = async () => Buffer.from((await send("Page.captureScreenshot", { format: "png" })).data, "base64");
    // --window-size includes window decorations even when headless
    await send("Emulation.setDeviceMetricsOverride", { width, height, deviceScaleFactor: 1, mobile: false });
    await send("Page.enable");
    await send("Runtime.enable");
    return { send, evaluate, screenshot, close };
  } catch (error) {
    close();
    throw error;
  }
}
