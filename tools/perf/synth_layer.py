"""Adds a synthetic heavy chest layer to a served test map, for tools/browser_perf.mjs.

    python3 tools/perf/synth_layer.py <webroot> [--count 50000] [--regions 1]

Writes <count> random chests over the (2 * regions + 1)² regions around 0,0 into the webroot's highlight files, in
WebStore's format, merged with what the plugin already wrote. y is 50-90.
"""
import argparse
import json
import random
import time
from pathlib import Path


def main():
    p = argparse.ArgumentParser()
    p.add_argument("webroot", type=Path)
    p.add_argument("--count", type=int, default=50000)
    p.add_argument("--regions", type=int, default=1)
    args = p.parse_args()
    world = args.webroot / "assets" / "bluemap-highlight" / "worlds" / "world"
    index_path = world / "index.json"
    index = json.loads(index_path.read_text()) if index_path.is_file() else {"regions": {}}
    rng = random.Random(1)
    span = range(-args.regions, args.regions + 1)
    per_region = args.count // len(span) ** 2
    for rx in span:
        for rz in span:
            path = world / f"r.{rx}.{rz}.json"
            data = json.loads(path.read_text()) if path.is_file() else {}
            xyz = data.setdefault("chests", [])
            for _ in range(per_region):
                xyz += [rx * 512 + rng.randrange(512), rng.randrange(50, 91), rz * 512 + rng.randrange(512)]
            path.write_text(json.dumps(data, separators=(",", ":")))
            index["regions"][f"{rx},{rz}"] = int(time.time() * 1000)
    index_path.write_text(json.dumps(index))
    print(f"{per_region * len(span) ** 2} chests in {len(span) ** 2} regions")


if __name__ == "__main__":
    main()
