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
    "c2me", "modernfix", "attributefix", "maxhealthfix", "custom_entity_attributes",
})
COMBAT = frozenset({
    "bettercombat", "visceral_combat", "shield_api", "armordamagescale",
    "armordamagelimit", "attributefix", "maxhealthfix", "custom_entity_attributes",
    "playerattributemanagement", "zenith_attributes", "extraspellattributes",
    "pehkui", "more_rpg_classes", "simplyskills", "rpgmana", "spell_engine",
    "spell_power", "archers", "archers_expansion", "paladins", "rogues",
    "wizards", "mcdw", "tiered", "trinkets", "tconstruct", "ftbteams",
    "l2hostility", "amethyst_imbuement", "modernfix",
    "particle_core", "sodium", "mobhealthbar", "leawind_third_person",
})
PROFILES = {"ai": AI, "combat": COMBAT}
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
    required = set(base_required) | set(PROFILES[name])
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
    while required - seen:
        mid = sorted(required - seen)[0]
        # Prefer actual named provider over an alias (e.g. a bundled combat mod).
        matches = [p for p,m in records if m["id"] == mid]
        if not matches:
            matches = [p for p,m in records if mid in m.get("provides", [])]
        if not matches:
            matches = [p for p,m in records if m.get("jars") and mid in provides(p)]
        if not matches:
            raise RuntimeError(f"Profile {name}: missing installed provider {mid}")
        if len({digest(p) for p in matches})!=1:
            raise RuntimeError(f"Profile {name}: ambiguous installed provider {mid}: " + ", ".join(p.name for p in matches))
        jar = matches[0]
        actual = provides(jar)
        overlap = actual & (seen - BUILTIN)
        # A nested dependency may also be supplied by Fabric's jar-in-jar
        # resolver. Never stage a second top-level provider of the same mod.
        if metadata(jar)["id"] in seen:
            raise RuntimeError(f"Profile {name}: repeated provider {mid}")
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
    missing_roots=set(PROFILES[name])-named
    if missing_roots:
        raise RuntimeError(f"Profile {name}: root not staged as its own mod: "+", ".join(sorted(missing_roots)))
    report={"profile":name,"roots":sorted(PROFILES[name]),"mods":chosen,
            "configs":"clean-default","installed_artifacts":True}
    print("CMOBS_COMPAT_PROFILE_STAGED", name,len(chosen),flush=True)
    return report

def load_export(root,name,sha,metadata):
    manifest=root/"profile-manifest.json"
    report=json.loads(manifest.read_text(encoding="utf-8"))
    if report["profile"]!=name or set(report["roots"])!=set(PROFILES[name]):
        raise RuntimeError("Compatibility export does not match requested profile")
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
