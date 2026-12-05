"""Export only the exact jars exercised by the successful dedicated fixture."""
import json
import os
from pathlib import Path
import re
import shutil
import subprocess

BASELINE = {"fabric-api", "modernfix"}
FORBIDDEN = {"automodpack", "l2hostility", "dungeon_encounters", "dungeon_encounters_probe", "smitherz"}
BUILTIN = {"java", "minecraft", "fabricloader"}

def export_provider(paths, target, root, metadata, sha, provided):
    commit = subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=root, text=True).strip()
    if not re.fullmatch("[0-9a-f]{40}", commit) or commit != os.environ.get("GITHUB_SHA"):
        raise RuntimeError("Provider source provenance mismatch")
    return write_bundle(paths, target, commit, metadata, sha, provided)

def write_bundle(paths, target, commit, metadata, sha, provided):
    if not re.fullmatch("[0-9a-f]{40}", commit):
        raise RuntimeError("Expected exact provider commit")
    entries = {}
    files = set()
    available = set(BUILTIN)
    required = set()
    for path in paths:
        path = Path(path)
        meta = metadata(path)
        mod = meta.get("id")
        if not mod or mod in entries or mod.lower() in FORBIDDEN or path.name in files:
            raise RuntimeError("Duplicate or forbidden provider: " + str(mod))
        if not path.name.endswith(".jar") or meta.get("environment") == "client":
            raise RuntimeError("Not a dedicated runtime jar: " + path.name)
        entries[mod] = (path, {"file": path.name, "id": mod, "sha256": sha(path), "version": str(meta.get("version", "unknown"))})
        files.add(path.name)
        available.update(provided(path))
        required.update(meta.get("depends", {}))
    if not (BASELINE | {"cmobs"}) <= entries.keys():
        raise RuntimeError("Missing CMOBS or baseline runtime")
    if required - available:
        raise RuntimeError("Missing dedicated dependencies: " + str(sorted(required - available)))
    target = Path(target)
    target.mkdir(parents=True, exist_ok=True)
    # Only this explicit CI output is owned by this exporter; stale outputs
    # must never be mixed with the new exact-source bundle.
    if any(target.iterdir()):
        raise RuntimeError("Provider output directory is not empty")
    jars, baseline = [], []
    for mod, (source, entry) in sorted(entries.items()):
        if mod in BASELINE:
            baseline.append(entry)
            continue
        dest = target / source.name
        shutil.copy2(source, dest)
        if sha(dest) != entry["sha256"] or metadata(dest).get("id") != mod:
            raise RuntimeError("Provider copy verification failed: " + mod)
        jars.append(entry)
    report = {"cmobs_commit": commit, "jars": jars, "baseline": baseline}
    (target / "cmobs-provider.json").write_text(json.dumps(report, indent=2), encoding="utf-8")
    print("CMOBS_PROVIDER_MANIFEST", json.dumps(report,sort_keys=True), flush=True)
    print("CMOBS_PROVIDER_EXPORT_OK", commit, len(jars), flush=True)
    return report
