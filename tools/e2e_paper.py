"""End-to-end check of BlueMapHighlight on a real Paper server with BlueMap.

    python3 tools/e2e_paper.py [--jar JAR] [--bluemap JAR] [--client JAR] [--keep] [--serve]

Downloads Paper and BlueMap into run/cache, starts a fresh server in run/server (JDK 25: $JAVA_HOME or ~/.jdks/temurin-25)
and checks: region-file backfill (diamond ore of the generated world), live place/break, a change without events
(/fill) read from the region file once the chunk unloads, restore after restart, and the files and markers the webapp reads.
`--serve` instead keeps a rendered test scene up for tools/browser_check.mjs and tools/capture_hero.mjs.
"""
import argparse
import hashlib
import json
import os
import re
import shutil
import signal
import subprocess
import sys
import threading
import time
import urllib.request
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
RUN = ROOT / "run"
CACHE = RUN / "cache"
SERVER = RUN / "server"
HTTP = "http://127.0.0.1:8199"
PAPER = ("paper-26.3-159.jar", "https://fill-data.papermc.io/v1/objects/"
         "2224a0b2b6b096ff4c429ad926e97977213e4f633e90cb3a49b5eeb82f94bab0/paper-26.3-159.jar",
         "2224a0b2b6b096ff4c429ad926e97977213e4f633e90cb3a49b5eeb82f94bab0")
BLUEMAP = ("bluemap-5.29-paper.jar",
           "https://cdn.modrinth.com/data/swbUV1cr/versions/uHQIrUdf/bluemap-5.29-paper.jar", None)
ANSI = re.compile(r"\x1b\[[0-9;]*m")
RESULTS = []
SERVERS = []


def fetch(name, url, sha):
    path = CACHE / name
    if not path.is_file():
        CACHE.mkdir(parents=True, exist_ok=True)
        print(f"downloading {name}", flush=True)
        req = urllib.request.Request(url, headers={"User-Agent": "bluemap-highlight-e2e/0.1"})
        with urllib.request.urlopen(req, timeout=120) as r, open(path.with_suffix(".part"), "wb") as f:
            shutil.copyfileobj(r, f)
        path.with_suffix(".part").replace(path)
    if sha and hashlib.sha256(path.read_bytes()).hexdigest() != sha:
        raise RuntimeError(f"checksum mismatch: {path}")
    return path


def java():
    home = os.environ.get("JAVA_HOME")
    for d in ([Path(home)] if home else []) + [Path.home() / ".jdks" / "temurin-25"]:
        if (d / "bin" / "java").is_file():
            return str(d / "bin" / "java")
    raise SystemExit("JDK 25 not found: set JAVA_HOME")


def check(name, ok, detail=""):
    RESULTS.append((name, bool(ok)))
    print(f"[{'PASS' if ok else 'FAIL'}] {name} {detail}", flush=True)


class Server:
    def __init__(self, jvm=()):
        self.lines, self.cursor, self.done = [], 0, False
        self.cv = threading.Condition()
        self.proc = subprocess.Popen([java(), "-Xmx2G", *jvm, "-jar", str(SERVER / PAPER[0]), "--nogui"], cwd=SERVER,
                                     stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                                     text=True, bufsize=1, errors="replace")
        self.log = open(SERVER / "e2e-console.log", "a")
        SERVERS.append(self)
        threading.Thread(target=self._pump, daemon=True).start()

    def _pump(self):
        for line in self.proc.stdout:
            self.log.write(line)
            self.log.flush()
            with self.cv:
                self.lines.append(ANSI.sub("", line.rstrip()))
                self.cv.notify_all()
        with self.cv:
            self.done = True
            self.cv.notify_all()

    def wait_for(self, pattern, timeout=300, since_start=False):
        rx, deadline = re.compile(pattern), time.monotonic() + timeout
        i = 0 if since_start else self.cursor
        with self.cv:
            while True:
                for line in self.lines[i:]:
                    i += 1
                    if m := rx.search(line):
                        return m
                if self.done or time.monotonic() > deadline:
                    raise TimeoutError(f"no line matching {pattern!r}")
                self.cv.wait(1)

    def send(self, command):
        with self.cv:
            self.cursor = len(self.lines)
        self.proc.stdin.write(command + "\n")
        self.proc.stdin.flush()

    def stop(self):
        self.send("stop")
        self.proc.wait(120)


def prepare(jar, bluemap_jar, client_jar):
    shutil.rmtree(SERVER, ignore_errors=True)
    (SERVER / "plugins" / "BlueMap").mkdir(parents=True)
    (SERVER / "plugins" / "BlueMapHighlight").mkdir(parents=True)
    shutil.copy2(fetch(*PAPER), SERVER / PAPER[0])
    shutil.copy2(bluemap_jar, SERVER / "plugins" / bluemap_jar.name)
    shutil.copy2(jar, SERVER / "plugins" / jar.name)
    (SERVER / "eula.txt").write_text("eula=true\n")
    (SERVER / "server.properties").write_text("online-mode=false\nserver-port=25591\nview-distance=4\n"
                                              "simulation-distance=4\nlevel-seed=bluemap-highlight-e2e\n")
    (SERVER / "plugins" / "BlueMap" / "core.conf").write_text(
        'accept-download: true\nrender-thread-count: 1\ndata: "bluemap"\n')
    (SERVER / "plugins" / "BlueMap" / "webserver.conf").write_text(
        'enabled: true\nwebroot: "bluemap/web"\nport: 8199\n')
    if client_jar:
        (SERVER / "bluemap").mkdir()
        shutil.copy2(client_jar, SERVER / "bluemap" / client_jar.name)
    config = (ROOT / "src/main/resources/config.yml").read_text()
    config = config.replace("rescan-delay: 2", "rescan-delay: 1")
    for layer in ("chests", "diamonds"):
        config = config.replace(f"  {layer}:\n    enabled: false", f"  {layer}:\n    enabled: true")
    (SERVER / "plugins" / "BlueMapHighlight" / "config.yml").write_text(config)


DATA = SERVER / "bluemap" / "web" / "assets" / "bluemap-highlight"


def region(layer, rx=0, rz=0):
    path = DATA / "worlds" / "world" / f"r.{rx}.{rz}.json"
    xyz = json.loads(path.read_text()).get(layer, []) if path.is_file() else []
    return {tuple(xyz[i:i + 3]) for i in range(0, len(xyz), 3)}


def wait_until(cond, timeout=30):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        if cond():
            return True
        time.sleep(0.5)
    return False


def get(path):
    with urllib.request.urlopen(HTTP + path, timeout=10) as r:
        return r.read().decode()


# (x, z, blocks below the surface): a ring on the ground and one buried chest for the x-ray pass
SCENE = [(4, 4, 0), (8, 4, 0), (12, 4, 0), (4, 8, 0), (12, 8, 0), (8, 12, 0), (8, 8, 4)]


def serve(args):
    """A rendered map with chests at SCENE, kept up for tools/browser_check.mjs until terminated."""
    prepare(args.jar, args.bluemap or fetch(*BLUEMAP), args.client)
    s = Server()
    s.wait_for(r"Done \(", 600, since_start=True)
    s.send("forceload add 0 0")
    for x, z, depth in SCENE:
        s.send(f"execute positioned {x} 0 {z} positioned over world_surface run "
               f"setblock ~ ~{-depth if depth else ''} ~ minecraft:chest")
    s.send("forceload remove 0 0")
    if not wait_until(lambda: {(x, z) for x, z, _ in SCENE} <= {(x, z) for x, _, z in region("chests")}, 120):
        raise SystemExit("scene chests never reached the highlight files")
    s.send("save-all flush")
    s.wait_for(r"Saved the game", 120)
    # Paper's fresh chunks lack the light data BlueMap requires: without this every tile renders empty
    conf = SERVER / "plugins" / "BlueMap" / "maps" / "world.conf"
    conf.write_text(conf.read_text().replace("ignore-missing-light-data: false", "ignore-missing-light-data: true"))
    s.send("bluemap reload")
    s.wait_for(r"BlueMap reloaded!", 300)
    s.send("bluemap force-update world 8 8 200")
    tiles = SERVER / "bluemap" / "web" / "maps" / "world" / "tiles" / "0"
    if not wait_until(lambda: tiles.is_dir() and any(f.is_file() for f in tiles.rglob("*")), 900):
        raise SystemExit("BlueMap rendered no hires tiles")
    time.sleep(15)
    print(f"SERVING {HTTP}", flush=True)
    s.proc.wait()


def run(args):
    prepare(args.jar, args.bluemap or fetch(*BLUEMAP), args.client)
    s = Server()
    s.wait_for(r"Done \(", 600, since_start=True)
    # first boot: let the world save so region files exist for the backfill on the next start
    s.send("save-all flush")
    s.wait_for(r"Saved the game", 120)
    s.stop()

    s = Server()
    s.wait_for(r"Done \(", 600, since_start=True)
    m = s.wait_for(r"Scanning (\d+) region files of 'world'", 120, since_start=True)
    check("backfill queued region files", int(m.group(1)) > 0, m.group(0))
    s.send("bmhighlight status")
    check("backfill found diamond ore", wait_until(lambda: any(
        json.loads(p.read_text()).get("diamonds") for p in (DATA / "worlds" / "world").glob("r.*.json")), 120))
    check("client installed", (DATA / "highlight.js").is_file() and (DATA / "config.json").is_file())
    cfg = json.loads((DATA / "config.json").read_text())
    check("config maps world map", cfg.get("maps", {}).get("world") == "world", str(cfg.get("maps")))

    # /setblock and /fill fire no block events: only the region file, once the unload saved it, has them
    s.send("forceload add 0 0")
    s.send("setblock 5 200 5 minecraft:chest")
    s.send("fill 6 201 6 6 201 6 minecraft:trapped_chest")
    s.send("forceload remove 0 0")
    check("no-event change caught on unload",
          wait_until(lambda: {(5, 200, 5), (6, 201, 6)} <= region("chests"), 90))

    # an explosion is an event: seen while the chunk stays loaded
    s.send("forceload add 0 0")
    time.sleep(2)
    s.send("summon minecraft:tnt 5 201 5 {fuse:0}")
    check("explosion removes chest while loaded", wait_until(lambda: (5, 200, 5) not in region("chests")))

    markers = json.loads(get("/maps/world/live/markers.json"))
    check("marker set published", markers.get("bluemap-highlight-chests", {}).get("toggleable") is True,
          str(list(markers))[:200])
    # the explosion may have left no chests; ore regions always have a dot
    dots = markers.get("bluemap-highlight-diamonds", {}).get("markers", {})
    check("region dot published", any(k.startswith("r.") and v.get("minDistance") for k, v in dots.items()))
    check("script served", "BlueMapHighlight" in get("/assets/bluemap-highlight/highlight.js"))
    check("script registered", "assets/bluemap-highlight/highlight.js" in get("/settings.json"))
    s.send("setblock 9 200 9 minecraft:barrel")
    s.stop()

    # the barrel was only ever saved, never seen live: the restart's region rescan has to find it
    s = Server()
    s.wait_for(r"Done \(", 600, since_start=True)
    check("restart rescans saved changes", wait_until(lambda: (9, 200, 9) in region("chests"), 120))
    check("restart keeps ores", wait_until(lambda: region("diamonds"), 30))

    # reload with diamonds turned off: its data, client layer and marker set go; chests are rescanned
    plugin_config = SERVER / "plugins" / "BlueMapHighlight" / "config.yml"
    plugin_config.write_text(plugin_config.read_text().replace(
        "  diamonds:\n    enabled: true", "  diamonds:\n    enabled: false"))
    s.send("bmhighlight reload")
    check("reload drops disabled layer from client", wait_until(lambda: [l["id"] for l in json.loads(
        (DATA / "config.json").read_text())["layers"]] == ["chests"], 30))
    check("reload removes its marker set", wait_until(lambda: "bluemap-highlight-diamonds" not in json.loads(
        get("/maps/world/live/markers.json")), 30))
    check("reload removes its data", wait_until(lambda: not region("diamonds"), 30))
    check("reload rescans remaining layer", wait_until(lambda: (9, 200, 9) in region("chests"), 120))
    s.stop()


def built_jar():
    jars = sorted((ROOT / "build" / "libs").glob("BlueMapHighlight-*.jar"), key=lambda p: p.stat().st_mtime)
    return jars[-1] if jars else None


def main():
    p = argparse.ArgumentParser()
    p.add_argument("--jar", type=Path, default=built_jar(), help="default: the newest jar in build/libs")
    p.add_argument("--bluemap", type=Path, help="another BlueMap Paper jar instead of the downloaded one")
    p.add_argument("--client", type=Path, help="minecraft-client-26.3.jar, so BlueMap skips its download")
    p.add_argument("--keep", action="store_true", help="leave run/server for inspection")
    p.add_argument("--serve", action="store_true", help="serve a rendered test scene until terminated")
    args = p.parse_args()
    if not args.jar:
        p.error("no jar in build/libs: run ./gradlew build or pass --jar")
    # SIGTERM runs the finally below, which stops the server
    signal.signal(signal.SIGTERM, lambda *_: sys.exit(0))
    try:
        if args.serve:
            serve(args)
            return
        run(args)
    finally:
        # a failed step must not leave a server holding the ports
        for s in SERVERS:
            if s.proc.poll() is None:
                s.proc.kill()
                s.proc.wait(30)
        failed = [n for n, ok in RESULTS if not ok]
        print(f"\n{len(RESULTS) - len(failed)}/{len(RESULTS)} checks passed")
        if not args.keep and not failed:
            shutil.rmtree(SERVER, ignore_errors=True)
    sys.exit(1 if failed or not RESULTS else 0)


if __name__ == "__main__":
    main()
