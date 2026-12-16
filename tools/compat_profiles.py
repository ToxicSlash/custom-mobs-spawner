"""Explicit reduced ADADV compatibility profiles; never stage a full pack.

Selected roots were present in the Nov 29 installed inventory. Resolve their
current jars from the desktop pack; missing or ambiguous providers are errors.
Initial profiles intentionally use clean default configs, not all pack scripts.
"""
import json
import os
from pathlib import Path
import shutil

AI = frozenset({
    "mob-ai-tweaks", "immersive_optimization", "mobtimizations", "servercore",
    "lithium", "letmedespawn", "mobfilter", "spawnbalanceutility", "ysns",
    "c2me", "modernfix", "fabric-api", "attributefix", "maxhealthfix", "custom_entity_attributes",
})
COMBAT = frozenset({
    "bettercombat", "visceral_combat", "shield_api", "armordamagescale",
    "armordamagelimit", "attributefix", "maxhealthfix", "custom_entity_attributes",
    "playerattributemanagement", "zenith_attributes", "extraspellattributes",
    "pehkui", "more_rpg_classes", "simplyskills", "rpgmana", "spell_engine",
    "spell_power", "archers", "archers_expansion", "paladins", "rogues",
    "wizards", "mcdw", "tiered", "trinkets", "tconstruct", "ftbteams",
    "l2hostility", "amethyst_imbuement", "modernfix", "libz",
    "particle_core", "sodium", "leawind_third_person", "fabric-api",
})
PROFILES = {"ai": AI, "combat": COMBAT}
# Visual extras are not prerequisites for combat logic. Stage exact installed
# providers when present; absence is explicit in the manifest, not a fallback.
OPTIONAL_ROOTS = {"ai": frozenset(), "combat": frozenset({"mobhealthbar", "indium"})}
EXCLUDED = {"cmobs", "automodpack", "smitherz"}
BUILTIN = {"minecraft", "java", "fabricloader"}

def selected():
    name = os.environ.get("CMOBS_PROFILE", "").strip()
    if name and name not in PROFILES:
        raise RuntimeError("Unknown CMOBS_PROFILE: " + name)
    return name

def stage(name, records, base_required, target, metadata, sha, ids_in):
    if name not in PROFILES:
        raise RuntimeError("Unknown compatibility profile: " + name)
    target.mkdir(parents=True, exist_ok=True)
    # Reset only this checkout-owned export directory. Never touch source jars.
    for old in target.glob("*.jar"):
        old.unlink()
    records = [(p,m) for p,m in records if m and m.get("id") not in EXCLUDED
               and (name=="combat" or m.get("environment")!="client")]
    present = {m["id"] for _, m in records}
    missing_roots = set(PROFILES[name]) - present
    if missing_roots:
        raise RuntimeError(f"Profile {name}: missing installed provider(s): " + ", ".join(sorted(missing_roots)))
    optional = set(OPTIONAL_ROOTS[name])
    optional_present = optional & present
    optional_missing = optional - present
    if optional_missing:
        print("CMOBS_COMPAT_OPTIONAL_ABSENT", name, ", ".join(sorted(optional_missing)), flush=True)
    required = set(base_required) | set(PROFILES[name]) | optional_present
    seen = set(BUILTIN)
    chosen = []
    nested = {}
    hashes = {}
    def digest(p):
        if p not in hashes:
            hashes[p] = sha(p)
        return hashes[p]
    def provides(p):
        if p not in nested:
            nested[p] = ids_in(p)
        return nested[p]
    # Required profile roots are explicit installed top-level mods, not just
    # a capability set. A bundle or alias encountered earlier must not hide
    # one of them. Preserve the installed top-level selection and leave
    # nested version/alias resolution to Fabric, as in the real pack.
    roots_pending = set(PROFILES[name]) | optional_present
    staged_ids = set()
    while roots_pending or required - seen:
        explicit = bool(roots_pending)
        mid = sorted(roots_pending if explicit else required - seen)[0]
        matches = [p for p,m in records if m["id"] == mid]
        if not matches and not explicit:
            matches = [p for p,m in records if mid in m.get("provides", [])]
        if not matches and not explicit:
            matches = [p for p,m in records if m.get("jars") and mid in provides(p)]
        if not matches:
            raise RuntimeError(f"Profile {name}: missing installed provider {mid}")
        if len({digest(p) for p in matches})!=1:
            raise RuntimeError(f"Profile {name}: ambiguous installed provider {mid}: " + ", ".join(p.name for p in matches))
        jar = matches[0]
        actual = provides(jar)
        # Never copy two top-level JARs with the same actual mod id.
        # A declared nested id/alias does not count as a copied top-level JAR.
        mod_id = metadata(jar)["id"]
        if mod_id in staged_ids:
            raise RuntimeError(f"Profile {name}: repeated provider {mid}")
        if explicit:
            roots_pending.remove(mid)
            if mid in seen:
                print("CMOBS_COMPAT_EXPLICIT_ROOT_OVERLAP", name, mid, jar.name, flush=True)
        staged_ids.add(mod_id)
        output=target/jar.name
        if output.exists() and sha(output)!=digest(jar):
            raise RuntimeError(f"Profile {name}: conflicting filename {jar.name}")
        shutil.copy2(jar,output)
        chosen.append({"file":jar.name,"id":metadata(jar)["id"],"version":metadata(jar).get("version"),
                       "environment":metadata(jar).get("environment","*"),"sha256":digest(jar)})
        seen.update(actual)
        required.update(metadata(jar).get("depends",{}))
    # Fail if a root was only supplied by a differently named alias/bundle.
    named={x["id"] for x in chosen}
    missing_roots=(set(PROFILES[name]) | optional_present)-named
    if missing_roots:
        raise RuntimeError(f"Profile {name}: root not staged as its own mod: "+", ".join(sorted(missing_roots)))
    report={"profile":name,"roots":sorted(PROFILES[name]),"mods":chosen,
            "optional_present":sorted(optional_present),"optional_missing":sorted(optional_missing),
            "configs":"clean-default","installed_artifacts":True}
    for entry in chosen:
        print("CMOBS_COMPAT_PROVIDER", name, entry["id"], entry["version"], entry["environment"], entry["file"], flush=True)
    print("CMOBS_COMPAT_PROFILE_STAGED", name,len(chosen),flush=True)
    return report

def paired_combat_runtime(paths, metadata, ids_in):
    """Keep full client-title coverage; defer only observed external runtime
    blockers in paired gameplay. Never alter an installed JAR."""
    by_id = {metadata(p)["id"]: p for p in paths}
    limit = by_id.get("armordamagelimit")
    if limit is None:
        raise RuntimeError("Combat profile is missing required armordamagelimit")
    excluded = set()
    screens = by_id.get("forgeconfigscreens")
    server_available = set(BUILTIN)
    for path in paths:
        if metadata(path).get("environment") != "client":
            server_available.update(ids_in(path))
    # Defer only the diagnosed missing server-side chain, not every future
    # ArmorDamageLimit release which happens to use a config-screen library.
    if ("forgeconfigscreens" in metadata(limit).get("depends", {})
            and screens is not None
            and "modmenu" in metadata(screens).get("depends", {})
            and "modmenu" not in server_available):
        excluded.update(("armordamagelimit", "forgeconfigscreens"))
        print("CMOBS_COMBAT_DEDICATED_COMPAT_DEFERRED", limit.name, screens.name,
              "Forge Config Screens requires unavailable server-side Mod Menu", flush=True)
    tinkers = by_id.get("tconstruct")
    # Run 47224540498: both players joined, then recipe packet decode failed in
    # LazyModifier.get via ToolStack.verifyTag before dynamic modifiers loaded.
    # Only defer this exact observed fork release, not every Tinkers version.
    if tinkers is not None and metadata(tinkers).get("version") == "1.20.1-3.6.4.DEV.GITBORK" and tinkers.name == "Hephaestus-1.20.1-3.6.4.DEV.GITBORK.jar":
        excluded.add("tconstruct")
        print("CMOBS_COMBAT_RECIPE_SYNC_COMPAT_DEFERRED", tinkers.name,
              "dynamic modifier recipe decode before synchronization; Hephaestus socket/gameplay compatibility remains unverified",
              flush=True)
    # Validate both sides even when no known blocker is deferred. Otherwise
    # a newly corrected provider could hide a different missing dependency
    # until the expensive dedicated launch.
    # A required consumer of a deferred provider is an error, not a reason
    # to silently remove more mods.
    kept = [p for p in paths if metadata(p)["id"] not in excluded]
    removed = [p for p in paths if metadata(p)["id"] in excluded]
    for side in ("client", "server"):
        active = [p for p in kept if side == "client" or metadata(p).get("environment") != "client"]
        available = set(BUILTIN)
        required = set()
        for p in active:
            available.update(ids_in(p))
            required.update(metadata(p).get("depends", {}))
        if required - available:
            raise RuntimeError(f"Reduced paired combat {side} missing dependencies: {sorted(required-available)}")
    if removed:
        print("CMOBS_COMBAT_PAIRED_DEFERRED_JARS", ", ".join(p.name for p in removed),
              "Full installed combat compatibility remains unverified", flush=True)
    else:
        print("CMOBS_COMBAT_PAIRED_CLOSURE_OK", len(kept),
              "metadata closure only; gameplay remains unverified", flush=True)
    return kept

def load_export(root,name,sha,metadata):
    manifest=root/"profile-manifest.json"
    report=json.loads(manifest.read_text(encoding="utf-8"))
    if report["profile"]!=name or set(report["roots"])!=set(PROFILES[name]):
        raise RuntimeError("Compatibility export does not match requested profile")
    optional_present = set(report["optional_present"])
    optional_missing = set(report["optional_missing"])
    if optional_present & optional_missing or optional_present | optional_missing != set(OPTIONAL_ROOTS[name]):
        raise RuntimeError("Compatibility export optional roots do not match requested profile")
    staged_ids = {entry["id"] for entry in report["mods"]}
    if not (set(PROFILES[name]) | optional_present) <= staged_ids or optional_missing & staged_ids:
        raise RuntimeError("Compatibility export root coverage mismatch")
    paths=[]
    for entry in report["mods"]:
        if Path(entry["file"]).name!=entry["file"]:
            raise RuntimeError("Invalid exported filename")
        path=root/"profile-jars"/entry["file"]
        if not path.is_file() or sha(path)!=entry["sha256"] or metadata(path).get("id")!=entry["id"]:
            raise RuntimeError("Compatibility export hash/id mismatch: "+entry["file"])
        paths.append(path)
    if {p.name for p in paths}!={p.name for p in (root/"profile-jars").glob("*.jar")}:
        raise RuntimeError("Unexpected compatibility export jars")
    print("CMOBS_COMPAT_PROFILE_VERIFIED",name,len(paths),flush=True)
    return paths
