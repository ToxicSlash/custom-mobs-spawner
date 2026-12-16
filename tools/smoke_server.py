"""Production Fabric server smoke test; no original world or config is touched."""
import io
import hashlib
import csv
import math
import statistics
import json
import os
from pathlib import Path
import queue
import re
import shutil
import subprocess
import tempfile
import sys
import threading
import time
import urllib.request
import zipfile

sys.path.insert(0, str(Path(__file__).resolve().parent))
from prepare_ci import ROOT, OUT, discover, metadata, sha
from compat_profiles import selected, load_export, paired_combat_runtime

def choose(paths, label):
    if not paths:
        raise RuntimeError("Missing server dependency: " + label)
    if len({sha(p) for p in paths}) != 1:
        raise RuntimeError("Ambiguous server dependency " + label + ": " + ", ".join(p.name for p in paths))
    return paths[0]

def provided(path):
    def walk(z):
        try:
            m = json.loads(z.read("fabric.mod.json"))
        except KeyError:
            return set()
        ids = {m["id"], *m.get("provides", [])}
        for entry in m.get("jars", []):
            with zipfile.ZipFile(io.BytesIO(z.read(entry["file"]))) as nested:
                ids.update(walk(nested))
        return ids
    with zipfile.ZipFile(path) as z:
        return walk(z)

def pinned_modernfix():
    # Shared ADADV supported runtime baseline. Keep it separate from the built mod.
    version_id = "rPmgLeZC"
    cache = Path(os.environ["RUNNER_TEMP"]) / "cmobs-runtime" / version_id
    cache.mkdir(parents=True, exist_ok=True)
    manifest = cache / "release.json"
    if manifest.is_file():
        version = json.loads(manifest.read_text(encoding="utf-8"))
    else:
        request = urllib.request.Request("https://api.modrinth.com/v2/version/" + version_id,
                                         headers={"User-Agent": "ToxicSlash/custom-mobs-spawner CI"})
        with urllib.request.urlopen(request, timeout=25) as response:
            version = json.load(response)
        manifest.write_text(json.dumps(version), encoding="utf-8")
    if version.get("id") != version_id or version.get("project_id") != "nmDcB62a" or "fabric" not in version.get("loaders", []) or "1.20.1" not in version.get("game_versions", []):
        raise RuntimeError("Incorrect pinned ModernFix metadata")
    file = next(f for f in version["files"] if f.get("primary"))
    target = cache / Path(file["filename"]).name
    expected = file["hashes"]["sha512"]
    if not target.is_file() or hashlib.sha512(target.read_bytes()).hexdigest() != expected:
        with urllib.request.urlopen(file["url"], timeout=90) as response:
            data = response.read()
        if hashlib.sha512(data).hexdigest() != expected:
            raise RuntimeError("ModernFix upstream hash mismatch")
        target.write_bytes(data)
    if metadata(target).get("id") != "modernfix":
        raise RuntimeError("Incorrect ModernFix mod id")
    print("CMOBS_MODERNFIX_BASELINE",target.name,sha(target),flush=True)
    return target

def resolve(extra=(), client=False, paired=False):
    built = choose([p for p in (ROOT / "build/libs").glob("*.jar")
                    if not p.name.endswith(("-sources.jar", "-dev.jar")) and metadata(p).get("id") == "cmobs"], "built cmobs")
    profile=selected()
    if profile:
        paths=load_export(ROOT/"ci-desktop",profile,sha,metadata)
        # All named roots and their closure were resolved from the live pack.
        # No mix with compile-only jars or arbitrary updated downloads.
        if paired and profile == "combat":
            paths = paired_combat_runtime(paths, metadata, provided)
        chosen=[built]+[p for p in paths if client or metadata(p).get("environment")!="client"]
        available=set().union(*(provided(p) for p in chosen)) | {"minecraft","java","fabricloader"}
        required=set(extra) | set().union(*(set(metadata(p).get("depends",{})) for p in chosen))
        if required-available:
            raise RuntimeError(f"{profile} runtime missing dependencies: {sorted(required-available)}")
        print("CMOBS_COMPAT_PROFILE_RUNTIME",profile,"client" if client else "server",len(chosen),flush=True)
        return chosen
    candidates = [(p, metadata(p)) for p in discover()]
    candidates = [(p, m) for p, m in candidates if m and (client or m.get("environment") != "client")
                  and m.get("id") not in {"cmobs", "automodpack", "smitherz"}]
    modernfix = pinned_modernfix()
    chosen = [built, modernfix]
    ids = provided(built) | provided(modernfix) | {"minecraft", "java", "fabricloader"}
    required = set(metadata(built).get("depends", {})) | set(metadata(modernfix).get("depends", {})) | {"botania", "trinkets", "rpgmana"} | set(extra)
    while required - ids:
        mid = sorted(required - ids)[0]
        choices = [p for p, m in candidates if mid == m.get("id") or mid in m.get("provides", [])]
        if not choices:
            choices = [p for p, m in candidates if m.get("jars") and mid in provided(p)]
        # The installed pack runtime is authoritative for compatibility; compile-only
        # Botania 453 may differ from the desktop runtime 455.
        if mid == "botania":
            desktop = [p for p in choices if p.parent == ROOT / "ci-desktop/jars"]
            if desktop:
                choices = desktop
        jar = choose(choices, mid)
        chosen.append(jar)
        ids.update(provided(jar))
        required.update(metadata(jar).get("depends", {}))
    return chosen

def check_area_impacts(cmd, wait):
    def spawn(name, x, y):
        cmd(f"csummon cmobs_ci:{name} {x} {y} 2")
        wait(f"Summoned custom mob cmobs_ci:{name}", 20)
        selector = f"@e[tag=cmobs_ci_{name},limit=1]"
        cmd(f"attribute {selector} zenith_attributes:crit_chance base set 0")
        wait(r"(?i)base value for attribute Crit Chance for entity .* set to 0(?:\.0+)?\s*$", 20)
        cmd(f"attribute {selector} zenith_attributes:crit_chance get")
        wait(r"(?i)value of attribute Crit Chance for entity .* is 0(?:\.0+)?\s*$", 20)

    def hurt(name, source):
        cmd(f"damage @e[tag=cmobs_ci_{name},limit=1] 1 minecraft:generic by @e[tag=cmobs_ci_{source},limit=1]")
        line = wait(r"Applied .*damage|Target is invulnerable|unexpected error|No entity was found", 20)
        if "unexpected error" in line or "No entity was found" in line:
            raise AssertionError("Spell impact command failed: " + line.strip())

    def health(name):
        cmd(f"data get entity @e[tag=cmobs_ci_{name},limit=1] Health")
        line = wait(r"following entity data: ([\d.]+)f|No entity was found", 20)
        match = re.search(r"following entity data: ([\d.]+)f", line)
        if not match:
            raise AssertionError("Missing spell impact target: " + line.strip())
        return float(match[1])

    # Exact explicit override must retain its established single-hit behavior.
    spawn("spell_impact", 2, 230)
    spawn("spell_target", 5, 230)
    spawn("spell_far", 9, 230)
    hurt("spell_impact", "spell_target")
    fixed, far = health("spell_target"), health("spell_far")
    if abs(fixed - 94) > .01 or abs(far - 100) > .01:
        raise AssertionError(f"Fixed override near/far health {fixed}/{far}")
    print("CMOBS_SKILL_SPELL_ENGINE_REAL_IMPACT_OK", fixed, far, flush=True)

    # Native damage path uses a passive caster with no required attack stat.
    spawn("native_spell_impact", 2, 240)
    spawn("native_spell_target", 5, 240)
    spawn("native_spell_far", 9, 240)
    hurt("native_spell_impact", "native_spell_target")
    native, far = health("native_spell_target"), health("native_spell_far")
    if not 0 < native < 100 or abs(far - 100) > .01:
        raise AssertionError(f"Native Spell Engine near/far health {native}/{far}")
    print("CMOBS_NATIVE_SPELL_IMPACT_OK", native, far, flush=True)


def main():
    ice = "--ice-and-fire" in sys.argv
    suffix = "-ice-and-fire" if ice else ""
    chosen = resolve(extra=("iceandfire",) if ice else ())
    (OUT / ("server-dependencies" + suffix + ".json")).write_text(json.dumps({p.name: sha(p) for p in chosen}, indent=2))
    with tempfile.TemporaryDirectory(prefix="cmobs-server-", dir=os.environ.get("RUNNER_TEMP")) as tmp:
        run = Path(tmp)
        (run / "mods").mkdir()
        for p in chosen:
            shutil.copy2(p, run / "mods" / p.name)
        (run / "eula.txt").write_text("eula=true\n")
        (run / "server.properties").write_text("server-ip=127.0.0.1\nserver-port=0\nonline-mode=true\nlevel-type=minecraft:flat\nview-distance=3\nsimulation-distance=3\nspawn-protection=0\n")
        pack = run / "world/datapacks/cmobs_ci"
        fixture = pack / "data/cmobs_ci/cmobs/custom_mobs/probe.json"
        fixture.parent.mkdir(parents=True)
        (pack / "pack.mcmeta").write_text(json.dumps({"pack": {"pack_format": 15, "description": "CMobs CI fixture"}}))
        fixture.write_text(json.dumps({"entity": "minecraft:zombie", "tags": ["cmobs_ci_probe"],
                                       "attributes": [{"id": "minecraft:generic.max_health", "base": 60}],
                                       "health": 60, "nbt": "{NoAI:1b,NoGravity:1b,PersistenceRequired:1b}"}))
        def mob_fixture(name, entity, health, **extra):
            (fixture.parent / (name + ".json")).write_text(json.dumps({
                "entity": entity, "tags": ["cmobs_ci_" + name],
                "attributes": [{"id": "minecraft:generic.max_health", "base": health}],
                "health": health, "nbt": "{NoAI:1b,NoGravity:1b,PersistenceRequired:1b,Silent:1b}", **extra}))
        mob_fixture("equipment", "minecraft:zombie", 80,
                    equipment={"head": "minecraft:iron_helmet",
                               "mainhand": {"id": "minecraft:diamond_sword", "nbt": "{Unbreakable:1b}"}},
                    loot_table="minecraft:entities/cow", passengers=["cmobs_ci:passenger"])
        mob_fixture("passenger", "minecraft:chicken", 40)
        def data_fixture(folder, name, value):
            path = fixture.parent.parent / folder / (name + ".json")
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text(json.dumps(value))
        mob_fixture("replacement", "minecraft:sheep", 42)
        mob_fixture("group_a", "minecraft:chicken", 33)
        mob_fixture("explicit", "minecraft:polar_bear", 71)
        mob_fixture("unload", "minecraft:polar_bear", 71)
        mob_fixture("group_b", "minecraft:chicken", 34)
        data_fixture("replacements", "ci_rabbit", {"source": "minecraft:polar_bear", "chance": 1,
                     "custom_mob": "cmobs_ci:replacement", "dimensions": ["minecraft:overworld"]})
        data_fixture("replacements", "ci_pig", {"source": "minecraft:goat", "chance": 1,
                     "group": "cmobs_ci:pair"})
        data_fixture("replacements", "ci_cow", {"source": "minecraft:mooshroom", "chance": 1,
                     "custom_mob": "cmobs_ci:replacement", "dimensions": ["minecraft:the_nether"]})
        data_fixture("groups", "pair", {"members": [{"custom_mob": "cmobs_ci:group_a"},
                     {"custom_mob": "cmobs_ci:group_b", "x": 2}], "pools": []})
        if not ice:
            def skill(name, trigger, actions, **extra):
                data_fixture("skills", name, {"trigger": trigger, "chance": 1,
                             "actions": actions, **extra})
            def effect(name, **extra):
                return {"type": "effect", "id": "minecraft:" + name, "duration": 600, **extra}
            skill("hurt", "when_hurt", [effect("strength", stack=True, max_amplifier=10),
                  {"type": "heal", "amount": 2}], cooldown_ticks=100, cooldown_on_start=True)
            skill("never", "when_hurt", [effect("glowing")], chance=0)
            skill("condition", "when_hurt", [effect("speed")],
                  conditions=[{"type": "health", "max": 5}])
            skill("cancel", "when_hurt", [effect("resistance")], cancel_damage=True)
            skill("timed", "timed", [{"type": "heal", "amount": 10},
                  {"type": "delay", "ticks": 20}, effect("haste")], interval_ticks=5,
                  cooldown_ticks=100, conditions=[{"type": "health", "max": 45}])
            skill("death", "when_killed", [{"type": "summon_custom_mob", "id": "cmobs_ci:death_result"}])
            skill("cycle", "when_hurt", [effect("strength", stack=True, max_amplifier=10),
                  {"type": "damage", "target": "target", "radius": 4, "amount": 1,
                   "bypass_invulnerability": True, "knockback": False}])
            def skilled(name, *skills):
                mob_fixture(name, "minecraft:sheep", 100, skills=["cmobs_ci:" + x for x in skills])
            skilled("hurt", "hurt", "never", "condition")
            skilled("cancel", "cancel")
            skilled("timed", "timed")
            skilled("death", "death")
            skilled("cycle_a", "cycle")
            skilled("cycle_b", "cycle")
            mob_fixture("death_result", "minecraft:chicken", 25)
            skill("projectile", "when_hurt", [{"type": "projectile", "projectile_type": "minecraft:snowball",
                  "target": "target", "velocity": 1.5, "no_gravity": True, "spread": 0,
                  "y_offset": 0.6, "forward_offset": 0, "max_age_ticks": 40,
                  "hit_enemy": [{"type": "damage", "amount": 7, "knockback": False,
                                 "bypass_invulnerability": True},
                                effect("glowing", stack=True, max_amplifier=10)]}], cooldown_ticks=100)
            skill("expiry", "when_hurt", [{"type": "projectile", "projectile_type": "minecraft:snowball",
                  "target": "forward", "velocity": 0.1, "no_gravity": True,
                  "max_age_ticks": 10, "hit_enemy": [effect("glowing")]}], cooldown_ticks=100)
            skill("aura", "when_hurt", [{"type": "aura", "duration_ticks": 20,
                  "tick_interval_ticks": 5, "tick_radius": 2, "tick_target": "mobs",
                  "aura_nearby": [effect("speed", stack=True, max_amplifier=10)]}], cooldown_ticks=100)
            skill("long_aura", "when_hurt", [{"type": "aura", "duration_ticks": 1200,
                  "tick_interval_ticks": 20, "tick_radius": 2, "tick_target": "mobs",
                  "aura_nearby": [effect("speed")]}], cooldown_ticks=1200)
            skill("random_equip", "when_hurt", [{"type": "random", "actions": [
                  {"weight": 0, "action": effect("glowing")},
                  {"weight": 1, "actions": [{"type": "equip", "slot": "head", "item": "minecraft:iron_helmet"},
                                           effect("haste")]}]}], cooldown_ticks=100)
            # Real Spell Engine registry and SpellHelper impacts, not a direct CMobs dispatcher call.
            spell_path = pack / "data/cmobs_ci/spells/impact_test.json"
            spell_path.parent.mkdir(parents=True, exist_ok=True)
            spell_path.write_text(json.dumps({"school": "FIRE", "range": 4,
                "learn": {"tier": 1}, "cast": {"duration": 0},
                "release": {"target": {"type": "AREA", "area": {}}},
                "impact": [{"action": {"type": "DAMAGE", "damage": {"spell_power_coefficient": 1}}}],
                "cost": {"durability": 0}}))
            skill("spell_impact", "when_hurt", [{"type": "spell_engine_impact",
                  "spell": "cmobs_ci:impact_test", "radius": 4, "target": "target",
                  "damage_override": 6, "play_release_effects": False}], cooldown_ticks=100)
            skilled("spell_impact", "spell_impact")
            skilled("spell_target")
            skilled("spell_far")
            # Native Spell Engine impact without the separate fixed-damage path.
            skill("native_spell_impact", "when_hurt", [{"type": "spell_engine_impact",
                  "spell": "cmobs_ci:impact_test", "radius": 4, "target": "target",
                  "flat_damage": 6, "spell_power_scale": 0, "play_release_effects": False}], cooldown_ticks=100)
            skilled("native_spell_impact", "native_spell_impact")
            # Hostile targets are valid for native area-damage relation rules.
            mob_fixture("native_spell_target", "minecraft:husk", 100)
            mob_fixture("native_spell_far", "minecraft:husk", 100)
            skill("telegraph", "when_hurt", [effect("haste")],
                  telegraph=[{"delay_ticks": 0, "actions": [effect("glowing")]},
                             {"delay_ticks": 20, "actions": [effect("speed")]}], cooldown_ticks=100)
            skill("profile_timed", "timed", [effect("glowing")], interval_ticks=20)
            skilled("telegraph", "telegraph")
            skilled("projectile", "projectile")
            skilled("expiry", "expiry")
            skilled("aura", "aura")
            skilled("long_aura", "long_aura")
            skilled("random_equip", "random_equip")
            for name in ("projectile_target", "aura_near", "aura_far"):
                skilled(name)

        species = {"fire_dragon": 173, "ice_dragon": 179, "lightning_dragon": 181,
                   "cyclops": 137, "troll": 143} if ice else {}
        for name, hp in species.items():
            mob_fixture(name, "iceandfire:" + name, hp)
        if species:
            mob_fixture("scaled_dragon", "iceandfire:fire_dragon", 20,
                        attributes=[{"id": "minecraft:generic.max_health", "age_multiplier": 2.0}],
                        nbt="{NoAI:1b,NoGravity:1b,PersistenceRequired:1b,AgeTicks:24000}")
        launcher = run / "server.jar"
        url = "https://meta.fabricmc.net/v2/versions/loader/1.20.1/0.18.6/1.0.3/server/jar"
        with urllib.request.urlopen(url, timeout=90) as response, launcher.open("wb") as f:
            shutil.copyfileobj(response, f)
        def launch():
            return subprocess.Popen(["java", "-Xmx2G", "-jar", str(launcher), "nogui"], cwd=run,
                                stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                                text=True, encoding="utf-8", errors="replace", bufsize=1)
        proc = launch()
        messages = queue.Queue()
        def collect(name="server" + suffix + ".log"):
            with (OUT / name).open("w", encoding="utf-8") as log:
                for line in proc.stdout:
                    log.write(line)
                    log.flush()
                    print(line, end="", flush=True)
                    messages.put(line)
            messages.put(None)
        reader = threading.Thread(target=collect, daemon=True)
        reader.start()
        def wait(pattern, timeout=120):
            deadline = time.monotonic() + timeout
            while time.monotonic() < deadline:
                try:
                    line = messages.get(timeout=min(1, max(.01, deadline-time.monotonic())))
                except queue.Empty:
                    continue
                if line is None:
                    raise RuntimeError("Server exited waiting for " + pattern)
                if re.search(pattern, line):
                    return line
            raise RuntimeError("Timed out waiting for " + pattern)
        def cmd(command):
            proc.stdin.write(command + "\n")
            proc.stdin.flush()
        try:
            wait(r'Done \(', 600)
            cmd("gamerule doMobSpawning false")
            wait(r"Gamerule doMobSpawning is now set to: false")
            cmd("gamerule doDaylightCycle false")
            wait(r"Gamerule doDaylightCycle is now set to: false")
            cmd("time set midnight")
            wait(r"Set the time")
            cmd("forceload add 0 0")
            wait(r"Marked chunk")
            if os.environ.get("CMOBS_NATIVE_IMPACT_ONLY") == "1":
                if ice or selected() or os.environ.get("CMOBS_PROVIDER_EXPORT") != "1":
                    raise RuntimeError("Focused retry requires standalone provider suite")
                check_area_impacts(cmd, wait)
                cmd("stop")
                if proc.wait(timeout=90):
                    raise RuntimeError("Focused server did not exit cleanly")
                reader.join(timeout=10)
                from provider_export import export_provider
                export_provider(chosen, ROOT / "ci-provider", ROOT, metadata, sha, provided)
                return
            cmd("csummon cmobs_ci:probe 0 100 0")
            wait(r"Summoned custom mob cmobs_ci:probe")
            cmd("execute if entity @e[tag=cmobs_ci_probe,limit=1] run say CMOBS_PROBE_PRESENT")
            wait(r"\[Server\] CMOBS_PROBE_PRESENT")
            cmd("attribute @e[tag=cmobs_ci_probe,limit=1] minecraft:generic.max_health base get")
            wait(r"(?i)base value.*60(?:\.0+)?\b")
            cmd("data get entity @e[tag=cmobs_ci_probe,limit=1] Health")
            wait(r"(?i)following entity data: 60(?:\.0+)?f")
            cmd("csummon cmobs_ci:equipment 2 100 2")
            wait(r"Summoned custom mob cmobs_ci:equipment")
            cmd("data get entity @e[tag=cmobs_ci_equipment,limit=1] HandItems[0].id")
            wait(r'following entity data: "minecraft:diamond_sword"')
            cmd("data get entity @e[tag=cmobs_ci_equipment,limit=1] HandItems[0].tag.Unbreakable")
            wait(r"following entity data: 1b")
            cmd("data get entity @e[tag=cmobs_ci_equipment,limit=1] ArmorItems[3].id")
            wait(r'following entity data: "minecraft:iron_helmet"')
            cmd("data get entity @e[tag=cmobs_ci_equipment,limit=1] DeathLootTable")
            wait(r'following entity data: "minecraft:entities/cow"')
            cmd("data get entity @e[tag=cmobs_ci_equipment,limit=1] Passengers[0].id")
            wait(r'following entity data: "minecraft:chicken"')
            cmd("attribute @e[tag=cmobs_ci_passenger,limit=1] minecraft:generic.max_health base get")
            wait(r"(?i)base value.*40(?:\.0+)?\b")
            print("CMOBS_EQUIPMENT_NBT_LOOT_PASSENGER_OK")
            def count(selector, expected):
                cmd("execute if entity " + selector)
                line = wait(r"Test failed|Test passed, count: \d+", 20)
                match = re.search(r"count: (\d+)", line)
                actual = int(match.group(1)) if match else 0
                if actual != expected:
                    raise AssertionError(f"{selector}: expected {expected}, actual {actual}")
            cmd('summon minecraft:polar_bear 6 100 6 {Tags:["cmobs_ci_source"],NoAI:1b,PersistenceRequired:1b,CustomName:\'{"text":"CI Rabbit"}\'}')
            wait(r"Summoned new", 20)
            count("@e[tag=cmobs_ci_source]", 0)
            count("@e[tag=cmobs_ci_replacement]", 1)
            cmd("attribute @e[tag=cmobs_ci_replacement,limit=1] minecraft:generic.max_health base get")
            wait(r"(?i)base value.*42(?:\.0+)?\b")
            cmd('summon minecraft:goat 6 100 8 {Tags:["cmobs_ci_group_source"],NoAI:1b,PersistenceRequired:1b}')
            wait(r"Summoned new", 20)
            count("@e[tag=cmobs_ci_group_source]", 0)
            count("@e[tag=cmobs_ci_group_a]", 1)
            count("@e[tag=cmobs_ci_group_b]", 1)
            cmd('summon minecraft:mooshroom 6 100 10 {Tags:["cmobs_ci_wrong_dimension"],NoAI:1b,NoGravity:1b,PersistenceRequired:1b}')
            wait(r"Summoned new", 20)
            count("@e[tag=cmobs_ci_wrong_dimension]", 1)
            cmd("csummon cmobs_ci:explicit 8 100 4")
            wait(r"Summoned custom mob cmobs_ci:explicit")
            count("@e[tag=cmobs_ci_explicit]", 1)
            count("@e[tag=cmobs_ci_replacement]", 1)
            cmd("attribute @e[tag=cmobs_ci_explicit,limit=1] minecraft:generic.max_health base get")
            wait(r"(?i)base value.*71(?:\.0+)?\b")
            print("CMOBS_EXPLICIT_CUSTOM_NOT_REROLLED_OK")
            print("CMOBS_REPLACEMENT_GROUP_DIMENSION_OK")
            errors = []
            if not ice:
                def zero_crit(name):
                    selector = f"@e[tag=cmobs_ci_{name},limit=1]"
                    cmd(f"attribute {selector} zenith_attributes:crit_chance base set 0")
                    wait(r"(?i)base value for attribute Crit Chance for entity .* set to 0(?:\.0+)?\s*$", 20)
                    cmd(f"attribute {selector} zenith_attributes:crit_chance get")
                    wait(r"(?i)value of attribute Crit Chance for entity .* is 0(?:\.0+)?\s*$", 20)
                def spawn_skill(name, x, z):
                    cmd(f"csummon cmobs_ci:{name} {x} 110 {z}")
                    wait(f"Summoned custom mob cmobs_ci:{name}", 20)
                    zero_crit(name)
                def hp(name, expected):
                    cmd(f"data get entity @e[tag=cmobs_ci_{name},limit=1] Health")
                    line = wait(r"following entity data: ([\d.]+)f|No entity was found", 20)
                    match = re.search(r"following entity data: ([\d.]+)f", line)
                    if not match or abs(float(match[1])-expected) > .01:
                        raise AssertionError(f"{name} expected health {expected}: {line}")
                def amplifier(name, effect_id, expected):
                    cmd(f"data get entity @e[tag=cmobs_ci_{name},limit=1] ActiveEffects")
                    line = wait(r"following entity data: \[|Found no elements matching|No entity was found|No matching elements", 20)
                    if "No entity was found" in line:
                        raise AssertionError(f"{name} missing")
                    matches = {}
                    for record in re.findall(r"\{[^{}]*\}", line):
                        ident = re.search(r"\bId:\s*(-?\d+)[bBsSlL]?\b", record)
                        amp = re.search(r"\bAmplifier:\s*(-?\d+)[bBsSlL]?\b", record)
                        if ident and amp:
                            matches[int(ident[1])] = int(amp[1])
                    actual = matches.get(effect_id)
                    if actual != expected:
                        raise AssertionError(f"{name} effect {effect_id}: expected {expected}, got {actual}; raw NBT: {line.strip()}")
                def hurt(name, amount, source=None):
                    suffix = f" by @e[tag=cmobs_ci_{source},limit=1]" if source else ""
                    cmd(f"damage @e[tag=cmobs_ci_{name},limit=1] {amount} minecraft:generic" + suffix)
                    wait(r"Applied .*damage|Target is invulnerable", 20)
                try:
                    spawn_skill("hurt", 2, 12)
                    hurt("hurt", 5)
                    hp("hurt", 97)
                    amplifier("hurt", 5, 0)
                    amplifier("hurt", 24, None)
                    amplifier("hurt", 1, None)
                    time.sleep(1.1)
                    hurt("hurt", 5)
                    hp("hurt", 92)
                    amplifier("hurt", 5, 0)
                    print("CMOBS_SKILL_HURT_CONDITIONS_COOLDOWN_OK")
                except (AssertionError, RuntimeError) as exc:
                    errors.append("hurt: " + str(exc))
                    print("CMOBS_SKILL_TEST_FAILED hurt", exc, flush=True)
                try:
                    spawn_skill("cancel", 5, 12)
                    hurt("cancel", 5)
                    hp("cancel", 100)
                    amplifier("cancel", 11, 0)
                    print("CMOBS_SKILL_CANCEL_OK")
                except (AssertionError, RuntimeError) as exc:
                    errors.append("cancel: " + str(exc))
                    print("CMOBS_SKILL_TEST_FAILED cancel", exc, flush=True)
                try:
                    spawn_skill("timed", 8, 12)
                    cmd("data merge entity @e[tag=cmobs_ci_timed,limit=1] {Health:40.0f}")
                    wait(r"Modified entity data", 20)
                    time.sleep(1.8)
                    hp("timed", 50)
                    amplifier("timed", 3, 0)
                    print("CMOBS_SKILL_TIMED_DELAY_OK")
                except (AssertionError, RuntimeError) as exc:
                    errors.append("timed: " + str(exc))
                    print("CMOBS_SKILL_TEST_FAILED timed", exc, flush=True)
                try:
                    spawn_skill("death", 11, 12)
                    hurt("death", 200)
                    count("@e[tag=cmobs_ci_death_result]", 1)
                    print("CMOBS_SKILL_DEATH_SUMMON_OK")
                except (AssertionError, RuntimeError) as exc:
                    errors.append("death: " + str(exc))
                    print("CMOBS_SKILL_TEST_FAILED death", exc, flush=True)
                try:
                    spawn_skill("cycle_a", 11, 3)
                    spawn_skill("cycle_b", 12, 3)
                    hurt("cycle_b", 1, "cycle_a")
                    amplifier("cycle_a", 5, 0)
                    amplifier("cycle_b", 5, 0)
                    hp("cycle_a", 99)
                    hp("cycle_b", 98)
                    print("CMOBS_SKILL_DAMAGE_REENTRY_OK")
                except (AssertionError, RuntimeError) as exc:
                    errors.append("cycle_a: " + str(exc))
                    print("CMOBS_SKILL_TEST_FAILED cycle_a", exc, flush=True)

            if not ice:
                def spawn_at(name, x, y, z):
                    cmd(f"csummon cmobs_ci:{name} {x} {y} {z}")
                    wait(f"Summoned custom mob cmobs_ci:{name}", 20)
                    zero_crit(name)
                try:
                    spawn_at("projectile", 2, 130, 2)
                    spawn_at("projectile_target", 7, 130, 2)
                    hurt("projectile", 1, "projectile_target")
                    time.sleep(1.2)
                    hp("projectile_target", 93)
                    amplifier("projectile_target", 24, 0)
                    count("@e[tag=cmobs_skill_projectile]", 0)
                    print("CMOBS_SKILL_PROJECTILE_FLIGHT_EXACTLY_ONCE_OK")
                except (AssertionError, RuntimeError) as exc:
                    errors.append("projectile flight: " + str(exc))
                    print("CMOBS_SKILL_TEST_FAILED projectile", exc, flush=True)
                try:
                    spawn_at("expiry", 2, 150, 2)
                    hurt("expiry", 1)
                    time.sleep(1.5)
                    count("@e[type=minecraft:snowball,y=150,dy=4,x=0,dx=15,z=0,dz=15]", 0)
                    print("CMOBS_SKILL_PROJECTILE_EXPIRY_OK")
                except (AssertionError, RuntimeError) as exc:
                    errors.append("projectile expiry: " + str(exc))
                    print("CMOBS_SKILL_TEST_FAILED expiry", exc, flush=True)
                try:
                    spawn_at("aura", 3, 170, 3)
                    spawn_at("aura_near", 4, 170, 3)
                    spawn_at("aura_far", 8, 170, 3)
                    hurt("aura", 1)
                    count("@e[tag=cmobs_projectile_aura]", 1)
                    time.sleep(1.6)
                    amplifier("aura_near", 1, 3)
                    amplifier("aura_far", 1, None)
                    count("@e[tag=cmobs_projectile_aura]", 0)
                    print("CMOBS_SKILL_AURA_INTERVAL_RANGE_EXPIRY_OK")
                except (AssertionError, RuntimeError) as exc:
                    errors.append("aura: " + str(exc))
                    print("CMOBS_SKILL_TEST_FAILED aura", exc, flush=True)
                try:
                    spawn_at("random_equip", 3, 190, 3)
                    hurt("random_equip", 1)
                    amplifier("random_equip", 3, 0)
                    amplifier("random_equip", 24, None)
                    cmd("data get entity @e[tag=cmobs_ci_random_equip,limit=1] ArmorItems[3].id")
                    wait(r'following entity data: "minecraft:iron_helmet"', 20)
                    print("CMOBS_SKILL_RANDOM_EQUIPMENT_OK")
                except (AssertionError, RuntimeError) as exc:
                    errors.append("random/equipment: " + str(exc))
                    print("CMOBS_SKILL_TEST_FAILED random_equip", exc, flush=True)
                try:
                    spawn_at("long_aura", 3, 210, 3)
                    hurt("long_aura", 1)
                    count("@e[tag=cmobs_projectile_aura]", 1)
                    cmd("reload")
                    wait(r"(?i)reload(?:ing|ed)")
                    time.sleep(3)
                    count("@e[tag=cmobs_projectile_aura]", 0)
                    print("CMOBS_SKILL_AURA_RELOAD_CLEANUP_OK")
                except (AssertionError, RuntimeError) as exc:
                    errors.append("aura reload: " + str(exc))
                    print("CMOBS_SKILL_TEST_FAILED aura_reload", exc, flush=True)

            if not ice:
                try:
                    check_area_impacts(cmd, wait)
                except (AssertionError, RuntimeError) as exc:
                    errors.append("Spell Engine area impacts: " + str(exc))
                    print("CMOBS_SKILL_TEST_FAILED spell_engine", exc, flush=True)
                try:
                    spawn_at("telegraph", 2, 250, 2)
                    hurt("telegraph", 1)
                    amplifier("telegraph", 24, 0)
                    amplifier("telegraph", 1, None)
                    amplifier("telegraph", 3, None)
                    time.sleep(1.5)
                    amplifier("telegraph", 1, 0)
                    amplifier("telegraph", 3, 0)
                    print("CMOBS_SKILL_TELEGRAPH_ORDER_OK")
                except (AssertionError, RuntimeError) as exc:
                    errors.append("telegraph: " + str(exc))
                    print("CMOBS_SKILL_TEST_FAILED telegraph", exc, flush=True)

            # Fixed population: control and timed skills on the same server.
            if not ice:
                try:
                    for n in range(80):
                        cmd(f'summon minecraft:sheep {n % 8} 270 {n // 8} {{NoAI:1b,NoGravity:1b,PersistenceRequired:1b,Tags:["cmobs_ci_profile"]}}')
                        wait(r"Summoned new Sheep", 20)
                    count("@e[tag=cmobs_ci_profile]", 80)
                    def profile(label):
                        # /debug reports tick rate; /perf is the dedicated
                        # server archive producer. Do not assume /debug writes a file.
                        cmd("debug start")
                        wait(r"(?i)started (?:tick|debug) profiling", 20)
                        try:
                            time.sleep(10)
                        finally:
                            cmd("debug stop")
                            line = wait(r"(?i)stopped (?:tick|debug) profiling", 30)
                        print("CMOBS_PERF_PROFILE", label, line.strip(), flush=True)
                        debug = run / "debug"
                        previous = set(debug.rglob("*.zip")) if debug.exists() else set()
                        cmd("perf start")
                        wait(r"(?i)started .*performance profiling", 30)
                        wait(r"(?i)stopped performance profiling", 40)
                        wait(r"(?i)created debug report|failed to create debug report", 60)
                        # Archive completion can be asynchronous. Wait for a new,
                        # readable ZIP with its actual server profiling payload.
                        deadline = time.monotonic() + 30
                        while True:
                            for report in debug.rglob("*.zip"):
                                if report in previous:
                                    continue
                                try:
                                    with zipfile.ZipFile(report) as archive:
                                        entries = [name for name in archive.namelist()
                                                   if name.endswith("/profiling.txt") or name == "profiling.txt"]
                                        if not entries or archive.testzip() is not None:
                                            continue
                                        raw = archive.read(entries[0]).decode("utf-8", errors="replace")
                                        tick_csv = {name: archive.read(name).decode("utf-8-sig", errors="replace")
                                                    for name in archive.namelist() if name.endswith("/ticking.csv") or name == "ticking.csv"}
                                    destination = OUT / ("profile-" + label)
                                    destination.mkdir(parents=True, exist_ok=True)
                                    shutil.copy2(report, destination / report.name)
                                    (destination / "profiling.txt").write_text(raw, encoding="utf-8")
                                    # Preserve named CMobs sections in the workflow log as well as the raw artifact.
                                    for profile_line in raw.splitlines():
                                        if "cmobs" in profile_line.lower():
                                            print("CMOBS_PERF_SECTION", label, profile_line.strip(), flush=True)
                                    (destination / "tps.txt").write_text(line.strip(), encoding="utf-8")
                                    metrics = {"workload": label, "tps_log": line.strip(),
                                               "tick_csv_paths": sorted(tick_csv), "tick_samples": 0,
                                               "sample_kind": "vanilla ticking.csv ticktime; may include pacing, not isolated CPU work"}
                                    for name, contents in tick_csv.items():
                                        (destination / "ticking.csv").write_text(contents, encoding="utf-8")
                                        reader = csv.DictReader(io.StringIO(contents))
                                        # Vanilla ticktime is recorded in nanoseconds. Never
                                        # infer units from a TPS message or arbitrary column.
                                        column = next((key for key in (reader.fieldnames or [])
                                                       if key.strip().lower() == "ticktime"), None)
                                        if column is None:
                                            continue
                                        values = [float(row[column]) / 1_000_000 for row in reader
                                                  if row.get(column) and row[column].strip()]
                                        if values and all(math.isfinite(v) and v >= 0 for v in values):
                                            values.sort()
                                            metrics.update(tick_samples=len(values),
                                                           mean_mspt=statistics.fmean(values),
                                                           median_mspt=statistics.median(values),
                                                           p95_mspt=values[math.ceil(len(values) * .95) - 1],
                                                           max_mspt=values[-1])
                                            break
                                    # Heap snapshot from the exact fixture JVM, not the Gradle
                                    # or runner process; no forced GC.
                                    try:
                                        heap = subprocess.run(["jcmd", str(proc.pid), "GC.heap_info"],
                                                              capture_output=True, text=True, timeout=15)
                                        (destination / "heap.txt").write_text(heap.stdout + heap.stderr, encoding="utf-8")
                                        metrics["heap_snapshot_exit"] = heap.returncode
                                        for heap_line in heap.stdout.splitlines():
                                            print("CMOBS_PERF_HEAP", label, heap_line.strip(), flush=True)
                                    except (OSError, subprocess.TimeoutExpired) as exc:
                                        metrics["heap_snapshot_error"] = str(exc)
                                    (destination / "metrics.json").write_text(json.dumps(metrics, indent=2), encoding="utf-8")
                                    print("CMOBS_PERF_METRICS", json.dumps(metrics, sort_keys=True), flush=True)
                                    print("CMOBS_PERF_ARCHIVE_OK", label, report.name, flush=True)
                                    return
                                except (OSError, zipfile.BadZipFile):
                                    continue
                            if time.monotonic() >= deadline:
                                raise AssertionError("No readable performance archive for " + label)
                            time.sleep(.5)
                    try:
                        profile("80-untagged")
                    except (AssertionError, RuntimeError) as exc:
                        errors.append("Untagged profiling: " + str(exc))
                    cmd("tag @e[tag=cmobs_ci_profile] add custom_skill_cmobs_ci_profile_timed")
                    wait(r"Added tag", 20)
                    deadline = time.monotonic() + 15
                    while True:
                        cmd("execute if entity @e[tag=cmobs_ci_profile,nbt={ActiveEffects:[{Id:24b}]}]")
                        line = wait(r"Test failed|Test passed, count: \d+", 20)
                        if "Test passed, count: 80" in line:
                            break
                        if time.monotonic() >= deadline:
                            cmd("execute if entity @e[tag=cmobs_ci_profile,nbt={ActiveEffects:[{Id:24}]}]")
                            line = wait(r"Test failed|Test passed, count: \d+", 20)
                            if "Test passed, count: 80" in line:
                                break
                            raise AssertionError("Timed command-tag discovery missed profile entities: " + line.strip())
                        time.sleep(.5)
                    print("CMOBS_TIMED_COMMAND_TAG_DISCOVERY_OK")
                    profile("80-timed")
                    print("CMOBS_TIMED_DISCOVERY_PROFILE_OK")
                except (AssertionError, RuntimeError) as exc:
                    errors.append("Timed discovery/profile: " + str(exc))
                finally:
                    cmd("kill @e[tag=cmobs_ci_profile]")
                    wait(r"Killed|No entity was found", 20)

            # Explicit chunk unload/reload outside the world's spawn tickets.
            # Keep the same UUID and persisted NBT, not a newly summoned replacement.
            if not ice:
                try:
                    cmd("forceload add 512 512 559 559")
                    wait(r"Marked .*chunk", 30)
                    # forceload acknowledges tickets, not entity loading. Wait for a
                    # vanilla marker to be visible to the server's entity selector.
                    for attempt in range(60):
                        cmd('summon minecraft:marker 536 100 536 {Tags:["cmobs_ci_ready"]}')
                        wait(r"Summoned new|That position is not loaded|Unable to summon entity", 20)
                        cmd("execute if entity @e[tag=cmobs_ci_ready]")
                        line = wait(r"Test failed|Test passed, count: \d+", 20)
                        if "Test passed" in line:
                            break
                        time.sleep(1)
                    else:
                        raise AssertionError("Remote chunk never became entity-ready")
                    cmd("kill @e[tag=cmobs_ci_ready]")
                    wait(r"Killed", 20)
                    cmd("csummon cmobs_ci:unload 536 100 536")
                    wait(r"Summoned custom mob cmobs_ci:unload|Unknown or invalid custom mob", 30)
                    count("@e[tag=cmobs_ci_unload]", 1)
                    cmd("data get entity @e[tag=cmobs_ci_unload,limit=1] UUID")
                    uuid_line = wait(r"following entity data: \[I;.*\]", 20)
                    uuid = uuid_line.split("following entity data: ", 1)[1].strip()
                    cmd("save-all flush")
                    wait(r"Saved the game", 60)
                    cmd("forceload remove 512 512 559 559")
                    wait(r"Unmarked .*chunk", 30)
                    for _ in range(45):
                        cmd("execute if entity @e[tag=cmobs_ci_unload]")
                        line = wait(r"Test failed|Test passed, count: \d+", 20)
                        if "Test failed" in line:
                            break
                        time.sleep(1)
                    else:
                        raise AssertionError("Remote custom mob never unloaded")
                    cmd("forceload add 512 512 559 559")
                    wait(r"Marked .*chunk", 30)
                    for _ in range(30):
                        cmd("execute if entity @e[tag=cmobs_ci_unload]")
                        line = wait(r"Test failed|Test passed, count: \d+", 20)
                        if "Test passed, count: 1" in line:
                            break
                        time.sleep(1)
                    else:
                        raise AssertionError("Remote custom mob failed to reload")
                    cmd("data get entity @e[tag=cmobs_ci_unload,limit=1] UUID")
                    line = wait(r"following entity data: \[I;.*\]", 20)
                    if line.split("following entity data: ", 1)[1].strip() != uuid:
                        raise AssertionError("Custom mob UUID changed across chunk reload")
                    cmd("attribute @e[tag=cmobs_ci_unload,limit=1] minecraft:generic.max_health base get")
                    wait(r"(?i)base value.*71(?:\.0+)?\b", 20)
                    cmd("kill @e[tag=cmobs_ci_unload]")
                    wait(r"Killed", 20)
                    cmd("forceload remove 512 512 559 559")
                    wait(r"Unmarked .*chunk", 30)
                    print("CMOBS_CUSTOM_MOB_CHUNK_RELOAD_OK")
                except (AssertionError, RuntimeError) as exc:
                    errors.append('chunk reload: ' + str(exc))
                    print('CMOBS_CHUNK_RELOAD_FAILED', exc, flush=True)
                    # Restore the fixture's chunk tickets before proceeding.
                    cmd('forceload remove 512 512 559 559')
                    time.sleep(1)
            def check_species(name, hp, stage, health=None):
                target = f"@e[tag=cmobs_ci_{name},limit=1]"
                cmd(f"attribute {target} minecraft:generic.max_health base get")
                line = wait(r"(?i)base value.* is [\d.]+|No entity was found", 20)
                match = re.search(r" is ([\d.]+)", line)
                actual = float(match.group(1)) if match else None
                print("CMOBS_SPECIES_BASE", stage, name, "expected", hp, "actual", actual)
                if actual != hp:
                    errors.append(f"{stage} {name}: base {actual}, expected {hp}")
                if health is not None:
                    cmd(f"data get entity {target} Health")
                    line = wait(r"following entity data: [\d.]+f|No entity was found", 20)
                    match = re.search(r"following entity data: ([\d.]+)f", line)
                    actual = float(match.group(1)) if match else None
                    print("CMOBS_SPECIES_HEALTH", stage, name, "expected", health, "actual", actual)
                    # Trolls naturally regenerate; allow a bounded amount of real healing
                    # after saving/restarting, but never an unintended full health reset.
                    tolerance = 4.0 if name == "troll" and stage in ("pre-save", "restart") else .01
                    if actual is None or actual < health - .01 or actual > health + tolerance:
                        errors.append(f"{stage} {name}: health {actual}, expected {health}")
            for index, (name, hp) in enumerate(species.items()):
                cmd(f"csummon cmobs_ci:{name} {index * 3} 120 0")
                wait(f"Summoned custom mob cmobs_ci:{name}", 20)
                check_species(name, hp, "spawn", hp)
            if species:
                time.sleep(12)
                for name, hp in species.items():
                    check_species(name, hp, "delayed", hp)
                # Verify an untagged dragon still follows native age scaling.
                cmd('summon iceandfire:fire_dragon 4 130 4 {Tags:["cmobs_ci_native"],NoAI:1b,NoGravity:1b,PersistenceRequired:1b,AgeTicks:24000}')
                wait(r"Summoned new Fire Dragon", 20)
                def native_base():
                    cmd("attribute @e[tag=cmobs_ci_native,limit=1] minecraft:generic.max_health base get")
                    line = wait(r"(?i)base value.* is [\d.]+", 20)
                    return float(re.search(r" is ([\d.]+)", line).group(1))
                native_young = native_base()
                cmd("csummon cmobs_ci:scaled_dragon 4 130 8")
                wait(r"Summoned custom mob cmobs_ci:scaled_dragon", 20)
                check_species("scaled_dragon", native_young*2, "scaled-young", 20)
                cmd("data merge entity @e[tag=cmobs_ci_native,limit=1] {AgeTicks:2400000}")
                wait(r"Modified entity data", 20)
                native_old = native_base()
                cmd("data merge entity @e[tag=cmobs_ci_scaled_dragon,limit=1] {AgeTicks:2400000,Health:17.0f}")
                wait(r"Modified entity data", 20)
                check_species("scaled_dragon", native_old*2, "scaled-old", 17)
                print("CMOBS_IAF_NATIVE_AGE", native_young, native_old)
                if native_old <= native_young:
                    errors.append("Native dragon no longer scales with age")
                # Force IaF's NBT/age recalculation and an actual damaged save state.
                for name, hp in species.items():
                    target = f"@e[tag=cmobs_ci_{name},limit=1]"
                    if name.endswith("_dragon"):
                        cmd(f"data merge entity {target} {{AgeTicks:1200000,Health:{hp-11}.0f}}")
                    else:
                        cmd(f"data merge entity {target} {{Health:{hp-11}.0f}}")
                    wait(r"Modified entity data", 20)
                    check_species(name, hp, "nbt", hp-11)
                # A vanilla attribute modifier must survive custom base restoration.
                target = "@e[tag=cmobs_ci_fire_dragon,limit=1]"
                cmd(f"attribute {target} minecraft:generic.max_health modifier add 95280900-180b-4b91-849d-b7dc10293b5a ci_bonus 13 add")
                wait(r"Added modifier", 20)
                cmd(f"data merge entity {target} {{AgeTicks:1440000}}")
                wait(r"Modified entity data", 20)
                cmd(f"attribute {target} minecraft:generic.max_health get")
                line = wait(r"(?i)value of attribute.* is [\d.]+", 20)
                if not re.search(r" is 186(?:\.0+)?\s*$", line):
                    errors.append("Fire Dragon modifier lost: " + line.strip())
            cmd("reload")
            wait(r"(?i)reload(?:ing|ed)")
            cmd("attribute @e[tag=cmobs_ci_probe,limit=1] minecraft:generic.max_health base get")
            wait(r"(?i)base value.*60(?:\.0+)?\b")
            if species:
                # Troll's own regeneration is legitimate; set damaged health just before saving.
                cmd('data merge entity @e[tag=cmobs_ci_troll,limit=1] {Health:132.0f}')
                # Vanilla reports "Nothing changed" when the previous NBT
                # already equals this exact value. Verify actual health either way.
                wait(r"Modified entity data|Nothing changed", 20)
                check_species("troll", 143, "pre-save", 132)
            cmd("save-all flush")
            wait(r"Saved the game")
            cmd("stop")
            proc.stdin.close()
            if proc.wait(timeout=90):
                raise RuntimeError("Server did not exit cleanly")
            reader.join(timeout=10)
            print("CMOBS_SERVER_SUMMON_RELOAD_OK")
            proc = launch()
            messages = queue.Queue()
            reader = threading.Thread(target=collect, args=("server-restart" + suffix + ".log",), daemon=True)
            reader.start()
            wait(r'Done \(', 600)
            cmd("attribute @e[tag=cmobs_ci_probe,limit=1] minecraft:generic.max_health base get")
            wait(r"(?i)base value.*60(?:\.0+)?\b")
            cmd("data get entity @e[tag=cmobs_ci_probe,limit=1] Health")
            wait(r"(?i)following entity data: 60(?:\.0+)?f")
            count("@e[tag=cmobs_ci_replacement]", 1)
            count("@e[tag=cmobs_ci_group_a]", 1)
            count("@e[tag=cmobs_ci_group_b]", 1)
            count("@e[tag=cmobs_ci_wrong_dimension]", 1)
            count("@e[tag=cmobs_ci_explicit]", 1)
            print("CMOBS_REPLACEMENT_GROUP_RESTART_OK")
            for name, hp in species.items():
                check_species(name, hp, "restart", hp-11)
            if species:
                check_species("scaled_dragon", native_old*2, "scaled-restart", 17)
                if not errors: print("CMOBS_IAF_SCALED_HEALTH_OK")
            cmd("stop")
            if proc.wait(timeout=90):
                raise RuntimeError("Restarted server did not exit cleanly")
            print("CMOBS_SERVER_RESTART_OK")
            if errors:
                raise AssertionError("Gameplay regression failures:\n" + "\n".join(errors))
            if species:
                print("CMOBS_IAF_SPECIES_ALL_OK", len(species))
            if os.environ.get("CMOBS_PROVIDER_EXPORT") == "1":
                if ice or selected():
                    raise RuntimeError("Provider export requires the standalone dedicated runtime")
                from provider_export import export_provider
                export_provider(chosen, ROOT / "ci-provider", ROOT, metadata, sha, provided)
        finally:
            if proc.poll() is None:
                proc.terminate()
                try:
                    proc.wait(timeout=15)
                except subprocess.TimeoutExpired:
                    proc.kill()
                    proc.wait()
            reader.join(timeout=10)
            if (run / "crash-reports").is_dir():
                shutil.copytree(run / "crash-reports", OUT / "crash-reports", dirs_exist_ok=True)

if __name__ == "__main__":
    main()
