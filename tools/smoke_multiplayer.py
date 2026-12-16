"""Two real graphical clients on an isolated loopback dedicated server."""
import os
import json
from pathlib import Path
import queue
import re
import shutil
import socket
import subprocess
import sys
import tempfile
import threading
import time
import urllib.request
import zipfile

sys.path.insert(0, str(Path(__file__).resolve().parent))
from smoke_server import ROOT, OUT, resolve
from smoke_client import gradle, verified_probe
from prepare_ci import metadata, sha
from ftb_fixture import run_ftb
from evolved_gem_fixture import run_evolved_gems

def main():
    ftb_only = os.environ.get("CMOBS_FTB_ONLY") == "1"
    gems_only = os.environ.get("CMOBS_GEMS_ONLY") == "1"
    ai_active = os.environ.get("CMOBS_AI_ACTIVE") == "1"
    ai_profile = os.environ.get("CMOBS_AI_PROFILE") == "1"
    engaged_only = os.environ.get("CMOBS_AI_ENGAGED_ONLY") == "1"
    if engaged_only and not ai_profile:
        raise RuntimeError("Engaged-only diagnostic requires AI profile")
    if ai_profile and not ai_active:
        raise RuntimeError("AI profile requires targeted AI route")
    combo_gate = os.environ.get("CMOBS_COMBO_GATE") == "1"
    if ai_active and os.environ.get("CMOBS_PROFILE") != "ai":
        raise RuntimeError("Active AI fixture requires installed AI profile")
    if ftb_only and os.environ.get("CMOBS_PROFILE") != "combat":
        raise RuntimeError("FTB targeted fixture requires the installed combat profile")
    evidence = OUT / "multiplayer"
    evidence.mkdir(parents=True, exist_ok=True)
    chosen = resolve(extra=() if ai_active else ("bettercombat", "amethyst_imbuement"), client=True, paired=True)
    (evidence/"runtime.json").write_text(json.dumps({p.name:sha(p) for p in chosen},indent=2))
    with tempfile.TemporaryDirectory(prefix="cmobs-mp-", dir=os.environ["RUNNER_TEMP"], ignore_cleanup_errors=True) as tmp:
        root = Path(tmp)
        coord, mods, server_dir = root / "coord", root / "mods", root / "server"
        for p in (coord, mods, server_dir):
            p.mkdir()
        for jar in chosen:
            shutil.copy2(jar, mods / jar.name)
        binary = gradle()
        base = [str(binary), "--no-daemon", "--console=plain"]
        def gradle_cmd(project, run):
            return base + ["-p", str(project), "-PcmobsRuntimeMods=" + str(mods), "-PcmobsClientRunDir=" + str(run)]
        probe = verified_probe()
        shutil.copy2(probe, mods / probe.name)
        (server_dir/"mods").mkdir()
        for jar in mods.glob("*.jar"):
            if metadata(jar).get("environment")!="client":
                shutil.copy2(jar,server_dir/"mods"/jar.name)
        with socket.socket() as sock:
            sock.bind(("127.0.0.1", 0))
            port = sock.getsockname()[1]
        (server_dir / "eula.txt").write_text("eula=true\n")
        (server_dir / "server.properties").write_text(
            f"server-ip=127.0.0.1\nserver-port={port}\nonline-mode=false\nlevel-type=minecraft:flat\n"
            "view-distance=4\nsimulation-distance=3\nspawn-protection=0\ndifficulty=easy\n")
        pack = server_dir / "world/datapacks/cmobs_ci_mp"
        datapath = pack / "data/cmobs_ci_mp/cmobs"
        datapath.mkdir(parents=True)
        (pack / "pack.mcmeta").write_text(json.dumps({"pack": {"pack_format": 15, "description": "CI multiplayer spawn fixtures"}}))
        def fixture(folder, name, value):
            p = datapath / folder / (name + ".json")
            p.parent.mkdir(parents=True, exist_ok=True)
            p.write_text(json.dumps(value))
        fixture("custom_mobs", "cap", {"entity": "minecraft:chicken", "tags": ["cmobs_ci_cap"],
                                       "nbt": "{NoAI:1b,PersistenceRequired:1b}"})
        fixture("spawn_rules", "cap", {"custom_mob": "cmobs_ci_mp:cap", "extra_spawn": True,
                                      "chance": 1, "interval_ticks": 5, "attempts_per_player": 12,
                                      "spawn_group": "creature",
                                      "min_distance": 12, "max_distance": 22, "mob_cap": 1,
                                      "blocks": ["minecraft:grass_block"], "dimensions": ["minecraft:overworld"],
                                      "obey_do_mob_spawning": True})
        fixture("custom_mobs", "stand", {"entity": "minecraft:chicken", "tags": ["cmobs_ci_stand_result"],
                                         "nbt": "{NoAI:1b,PersistenceRequired:1b}"})
        fixture("spawn_stands", "stand", {"tag": "cmobs_ci_spawn_stand", "custom_mob": "cmobs_ci_mp:stand",
                                         "chance": 1, "required_items": [{"item": "minecraft:gold_ingot",
                                         "count": 2, "distance": 2, "consume": True}]})
        # Explicit skill tags on only one player; the peer is an untagged control.
        for name, trigger, effect, target in (
                ("melee", "when_attacks", "speed", "self"),
                ("ranged", "on_ranged_hit", "strength", "self"),
                ("miss", "failed_attack", "haste", "self"),
                ("cast", "when_spell_cast", "resistance", "target")):
            definition = {"trigger": trigger, "chance": 1, "actions": [
                {"type": "effect", "id": "minecraft:" + effect, "duration": 1200,
                 "target": target, "stack": True, "max_amplifier": 10}]}
            if name == "cast":
                definition["spell"] = "cmobs_ci_mp:spell_test"
            fixture("skills", name, definition)
        fixture("custom_mobs", "skill_target", {"entity": "minecraft:sheep",
                "tags": ["cmobs_ci_skill_target"], "health": 100,
                "attributes": [{"id": "minecraft:generic.max_health", "base": 100}],
                "nbt": "{NoAI:1b,NoGravity:1b,PersistenceRequired:1b}"})
        if combo_gate:
            fixture("skills","combo_gate",{"trigger":"when_attacks","chance":1,
                "actions":[{"type":"effect","id":"cmobs:"+name,"duration":80,"target":"self"}
                    for name in ("flow","precision","momentum","elusion")]
                +[{"type":"effect","id":"minecraft:haste","duration":80,"target":"self"}]})
        if ai_active:
            fixture("skills","active_ai",{"trigger":"timed","chance":1,
                "interval_ticks":20,"actions":[{"type":"effect","id":"minecraft:glowing",
                "target":"self","duration":100}]})
            fixture("custom_mobs","active_ai",{"entity":"minecraft:husk",
                "custom_name":"Active AI guard","tags":["cmobs_ci_active_ai"],
                "skills":["cmobs_ci_mp:active_ai"],"health":100,
                "attributes":[{"id":"minecraft:generic.max_health","base":100}],
                "nbt":"{PersistenceRequired:1b,Silent:1b}"})
        if gems_only:
            for name in ("primary","nearby","friendly"):
                fixture("custom_mobs","evolved_"+name,{
                    "entity":"minecraft:sheep" if name=="friendly" else "minecraft:husk",
                    "tags":["cmobs_ci_evolved", "cmobs_ci_evolved_"+name],
                    "health":100,"attributes":[{"id":"minecraft:generic.max_health","base":100}],
                    "nbt":"{NoAI:1b,NoGravity:1b,PersistenceRequired:1b}"})
        if gems_only and os.environ.get("CMOBS_GEMS_ARCANE") == "1":
            spells = datapath.parent / "spells"
            spells.mkdir(parents=True, exist_ok=True)
            for name, school, action in (
                    ("arcane_damage","FIRE",{"type":"DAMAGE","damage":{"spell_power_coefficient":1}}),
                    ("arcane_heal","HEALING",{"type":"HEAL","heal":{"spell_power_coefficient":1}})):
                (spells/(name+".json")).write_text(json.dumps({
                    "school":school,"range":8,"learn":{"tier":0},"cast":{"duration":0},
                    "release":{"target":{"type":"CURSOR"}},
                    "impact":[{"action":action}],"cost":{"exhaust":0,"cooldown_duration":0}
                }),encoding="utf-8")
        launcher = server_dir / "server.jar"
        with urllib.request.urlopen("https://meta.fabricmc.net/v2/versions/loader/1.20.1/0.18.6/1.0.3/server/jar", timeout=90) as r, launcher.open("wb") as file:
            shutil.copyfileobj(r, file)
        processes, logs, client_runs = [], [], []
        messages = queue.Queue()
        server = subprocess.Popen(["java", "-Xmx2G", "-Dcmobs.ci.posture=" + str(coord),
                                   "-Dcmobs.ci.aiProfile=" + str(ai_profile).lower(), "-jar", str(launcher), "nogui"],
                                  cwd=server_dir, stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                                  text=True, encoding="utf-8", errors="replace", bufsize=1)
        processes.append(server)
        def collect():
            with (evidence / "server.log").open("w", encoding="utf-8") as log:
                for line in server.stdout:
                    log.write(line)
                    log.flush()
                    messages.put(line)
            messages.put(None)
        reader = threading.Thread(target=collect, daemon=True)
        reader.start()
        def wait_log(pattern, timeout=60, watching=None):
            deadline = time.monotonic() + timeout
            heartbeat = time.monotonic() + 20
            while time.monotonic() < deadline:
                try:
                    line = messages.get(timeout=1)
                except queue.Empty:
                    if watching is not None and watching.poll() is not None:
                        raise RuntimeError(f"Client launcher exited {watching.returncode} before {pattern}")
                    if watching is not None and time.monotonic() >= heartbeat:
                        print("CMOBS_PREJOIN_WAIT", pattern, flush=True)
                        heartbeat = time.monotonic() + 20
                    continue
                if line is None:
                    raise RuntimeError("Server quit before " + pattern)
                if "CMOBS_PROBE_FAILURE " in line:
                    raise RuntimeError(line.strip())
                if "CMOBS_FTB_" in line or "CMOBS_BLOOM_TEAM_" in line:
                    print(line.strip(), flush=True)
                match = re.search(pattern, line)
                if match:
                    return match
            raise RuntimeError("Server marker missing: " + pattern)
        def cmd(command):
            server.stdin.write(command + "\n")
            server.stdin.flush()
        def wait_files(paths, timeout):
            deadline = time.monotonic() + timeout
            while time.monotonic() < deadline:
                disconnected = list(coord.glob("*.disconnected"))
                if disconnected:
                    raise RuntimeError("Client disconnected: " + ", ".join(p.name + ": " + p.read_text(encoding="utf-8", errors="replace") for p in disconnected))
                if all(p.is_file() for p in paths):
                    return
                if any(p.poll() is not None for p in processes):
                    raise RuntimeError("A fixture process exited prematurely")
                time.sleep(.25)
            raise RuntimeError("Missing evidence: " + ", ".join(p.name for p in paths if not p.is_file()))
        def truth(target, action):
            cmd(f"cmobs_ci_posture {target} {action}")
            match = wait_log(r"CMOBS_POSTURE_TRUTH " + target + r" (\d+) (true|false) (true|false)")
            return int(match[1]), match[2], match[3]
        def phase(label, target, state, selfbar=True, view="back", remote=True):
            percent, visible, staggered = state
            content = "|".join([label, target, str(percent), visible, staggered, str(selfbar).lower(), view, str(remote).lower()])
            temp = coord / "phase.tmp"
            temp.write_text(content, encoding="utf-8")
            # A Windows client can briefly hold the target open while polling.
            # Keep publication atomic and retry only transient sharing/access errors.
            deadline = time.monotonic() + 3
            while True:
                try:
                    os.replace(temp, coord / "phase.txt")
                    break
                except PermissionError as exc:
                    if getattr(exc, "winerror", None) not in (5, 32, 33) or time.monotonic() >= deadline:
                        raise
                    time.sleep(.025)
            wait_files([coord / f"{label}-{name}.ok" for name in ("CMobsA", "CMobsB")], 25)
            print("CMOBS_MULTIPLAYER_PHASE_OK", content)
        def stop_fixture():
            (coord / "phase.txt").write_text("stop")
            for proc in processes[1:]:
                if proc.wait(timeout=45):
                    raise RuntimeError("Client did not exit cleanly")
            cmd("stop")
            server.stdin.close()
            wait_log(r"All dimensions are saved", 90)
            wait_log(r"CMOBS_POSTURE_SERVER_STOPPED", 30)
            try:
                if server.wait(timeout=20):
                    raise RuntimeError("Server did not exit cleanly")
            except subprocess.TimeoutExpired:
                # Diagnose the post-save process hang rather than silently passing.
                jcmd = Path(os.environ["JAVA_HOME"]) / "bin/jcmd.exe"
                with (evidence / "server-shutdown-threads.log").open("w", encoding="utf-8") as dump:
                    subprocess.run([str(jcmd), str(server.pid), "Thread.print", "-l"],
                                   stdout=dump, stderr=subprocess.STDOUT, timeout=30)
                dump_text = (evidence / "server-shutdown-threads.log").read_text(encoding="utf-8", errors="replace")
                # Keep all non-daemon thread headers/stacks in the workflow log, not just the tail.
                for block in re.split(r"\n\s*\n", dump_text):
                    if re.match(r'"[^"]+"', block) and " daemon " not in block.splitlines()[0]:
                        print("CMOBS_SHUTDOWN_THREAD", block, flush=True)
                # This is a known installed dependency defect, not a clean JVM exit.
                # Permit fixture cleanup ONLY when every remaining non-daemon Java
                # thread is an idle Fzzy Config worker or DestroyJavaVM. Any other
                # shutdown hang remains a hard test failure.
                remaining = [block for block in re.split(r"\n\s*\n", dump_text)
                             if re.match(r'"[^"]+" #\d+', block)
                             and " daemon " not in block.splitlines()[0]]
                workers = [block for block in remaining
                           if re.match(r'"Fzzy Config Worker-\d+"', block)
                           and "ThreadPoolExecutor.getTask" in block
                           and "LinkedBlockingQueue.take" in block
                           and "WAITING" in block]
                other = [block for block in remaining if block not in workers
                         and not block.startswith('"DestroyJavaVM"')]
                if not workers or other:
                    raise RuntimeError("Unexpected JVM shutdown hang; see thread dump")
                print("::warning::Installed Fzzy Config leaves idle non-daemon workers after SERVER_STOPPED; JVM exit failed")
                print("CMOBS_DEPENDENCY_SHUTDOWN_BLOCKER", len(workers))
                # The world save and lifecycle callback were already observed.
                # Only terminate this isolated, already-stopped fixture process.
                server.terminate()
                server.wait(timeout=30)
                print("CMOBS_FIXTURE_PROCESS_CLEANED_AFTER_SAVE")
            else:
                print("CMOBS_MULTIPLAYER_JVM_EXIT_OK")
        try:
            wait_log(r"CMOBS_POSTURE_SERVER_READY", 180)
            cmd("gamerule doMobSpawning false")
            cmd("gamerule doDaylightCycle false")
            cmd("time set day")
            for name in ("CMobsA", "CMobsB"):
                p, run = root / ("p-" + name), root / ("game-" + name)
                shutil.copytree(ROOT / "tools/production-client", p, ignore=shutil.ignore_patterns("build", ".gradle"))
                run.mkdir()
                (run / "options.txt").write_text("version:3465\nonboardAccessibility:false\npauseOnLostFocus:false\nfullscreen:false\ntutorialStep:none\n")
                client_runs.append((name, run))
                for attempt in range(2):
                    output = (evidence / (name + (".log" if attempt == 0 else "-retry.log"))).open("w", encoding="utf-8")
                    logs.append(output)
                    proc = subprocess.Popen(gradle_cmd(p, run) + [
                        "-PcmobsUsername=" + name, f"-PcmobsMultiplayer=127.0.0.1:{port}",
                        "-PcmobsPostureCoordinator=" + str(coord), "runCmobsClient"],
                        cwd=ROOT, stdout=output, stderr=subprocess.STDOUT)
                    processes.append(proc)
                    # Retry ONLY the verified pre-join null-profile handshake failure.
                    # No gameplay phase or assertion is eligible for retry.
                    result = wait_log(name + r" joined the game|id=<null>,name=" + name + r",.*lost connection: Disconnected", 300, watching=proc)
                    if "joined the game" in result[0]:
                        wait_files([coord / (name + ".joined")], 90)
                        break
                    if attempt or server.poll() is not None or (coord / "phase.txt").exists():
                        raise RuntimeError("Pre-join handshake failed: " + result[0])
                    print("CMOBS_PREJOIN_RETRY", name, result[0], flush=True)
                    if proc.poll() is None:
                        subprocess.run(["taskkill", "/PID", str(proc.pid), "/T", "/F"],
                                       stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, timeout=30)
                        proc.wait(timeout=30)
                    processes.remove(proc)
                    output.close()
                    if (run / "logs/latest.log").is_file():
                        shutil.copy2(run / "logs/latest.log", evidence / (name + "-prejoin-first.log"))
                    (coord / (name + ".disconnected")).unlink(missing_ok=True)
                    (coord / (name + ".joined")).unlink(missing_ok=True)
                    time.sleep(2)
            wait_files([coord / (name + ".ready") for name in ("CMobsA", "CMobsB")], 90)
            # Flat worlds in 1.20.1 start at -64; build a known platform
            # instead of assuming y=4 is ground. Keep combat damage enabled.
            cmd("fill -8 -61 -8 8 -61 8 minecraft:stone")
            wait_log(r"Successfully filled")
            cmd("tp CMobsA 0 -60 0 -90 0")
            cmd("tp CMobsB 3 -60 0 90 0")
            def ftb_client(label):
                (coord / "phase.txt").write_text(label)
                wait_files([coord / (label+"-CMobsA.ok")], 30)
            if ai_profile:
                # Fixed 32-mob workload, same AI runtime and population in both
                # phases. Compare idle/engaged workload only, not old/new builds.
                cmd("gamerule doMobSpawning false")
                wait_log(r"doMobSpawning is now set to: false",30)
                cmd("gamerule maxEntityCramming 0")
                cmd("gamerule naturalRegeneration false")
                cmd("gamemode creative CMobsA")
                cmd("gamemode spectator CMobsB")
                cmd("tp CMobsA 0 -60 0")
                cmd("tp CMobsB 0 -56 0")
                cmd("forceload add -16 -16 15 15")
                wait_log(r"Marked .*chunk",30)
                cmd("fill -16 -61 -16 15 -61 15 minecraft:stone")
                wait_log(r"Successfully filled",30)
                for n in range(32):
                    x=8+(n%4)*2
                    z=-7+(n//4)*2
                    cmd(f"csummon cmobs_ci_mp:active_ai {x} -60 {z}")
                    wait_log(r"Summoned custom mob cmobs_ci_mp:active_ai",30)
                if engaged_only:
                    # Stabilise the fixed population without altering production
                    # AI, movement, targeting, timed skills or configuration.
                    # The previous sample lost one eligible mob; the cause
                    # was not established. These protections are fixture only.
                    cmd("effect give @e[tag=cmobs_ci_active_ai] minecraft:resistance infinite 4 true")
                    wait_log(r"Applied effect Resistance",30)
                    cmd("effect give @e[tag=cmobs_ci_active_ai] minecraft:fire_resistance infinite 0 true")
                    wait_log(r"Applied effect Fire Resistance",30)
                def population():
                    cmd("cmobs_ci_skill CMobsA CMobsA aiprofilepopulation")
                    m=wait_log(r"CMOBS_AI_PROFILE_POPULATION (\d+) (\d+) (\d+) (\d+)",30)
                    return tuple(map(int,m.groups()))
                def warm(label):
                    start=population()[3]
                    deadline=time.monotonic()+30
                    while time.monotonic()<deadline:
                        state=population()
                        if state[0]!=32:
                            raise AssertionError("Profile population changed: "+str(state))
                        eligible=state[1]==0 if label=="idle" else state[1]>=24
                        if state[3]>=start+100 and eligible and state[2]==32: return state
                        time.sleep(.5)
                    raise AssertionError("Profile state not reached: "+label+" "+str(state))
                def profile(label):
                    before=warm(label)
                    cmd("cmobs_ci_skill CMobsA CMobsA aiprofilestart")
                    wait_log(r"CMOBS_AI_PROFILE_STARTED",30)
                    # No commands or profiler during bounded tick-work timing.
                    m=wait_log(r"CMOBS_AI_PROFILE_TIMING (\d+) ([\d.]+) ([\d.]+) ([\d.]+) ([\d.]+)",60)
                    after=population()
                    if after[0]!=32 or after[2]!=32 or (after[1]!=0 if label=="idle" else after[1]<24):
                        raise AssertionError("Unmatched sample population/state: "+str(after))
                    metrics={"phase":label,"before":before,"after":after,"samples":int(m[1]),
                             "fixture_protection":engaged_only,
                             "mean_ms":float(m[2]),"median_ms":float(m[3]),"p95_ms":float(m[4]),
                             "max_ms":float(m[5]),"kind":"START_SERVER_TICK to END_SERVER_TICK wall time; no pacing or profiler"}
                    if metrics["samples"]!=200: raise AssertionError("Incomplete tick sample")
                    (evidence/("ai-"+label+".json")).write_text(json.dumps(metrics,indent=2))
                    print("CMOBS_AI_PROFILE_METRICS",json.dumps(metrics),flush=True)
                    # Separate instrumented diagnostic, not timing sample.
                    debug=server_dir/"debug"
                    old=set(debug.rglob("*.zip"))
                    cmd("perf start")
                    wait_log(r"(?i)started .*performance profiling",30)
                    wait_log(r"(?i)stopped performance profiling",40)
                    wait_log(r"(?i)created debug report|failed to create debug report",60)
                    deadline=time.monotonic()+30
                    while time.monotonic()<deadline:
                        for report in debug.rglob("*.zip"):
                            if report in old: continue
                            try:
                                with zipfile.ZipFile(report) as archive:
                                    entries=[n for n in archive.namelist() if n.endswith("/profiling.txt") or n=="profiling.txt"]
                                    if not entries or archive.testzip() is not None: continue
                                    raw=archive.read(entries[0]).decode("utf-8",errors="replace")
                                shutil.copy2(report,evidence/("ai-"+label+".zip"))
                                (evidence/("ai-"+label+"-profiling.txt")).write_text(raw,encoding="utf-8")
                                # Preserve CMOBS subtree (including named children)
                                # in logs as well as complete private diagnostic.
                                depth=None
                                for line in raw.splitlines():
                                    match=re.match(r"\[(\d+)\]",line)
                                    if match:
                                        n=int(match[1])
                                        if depth is not None and n<=depth: depth=None
                                        if "cmobs_world(" in line or "cmobs_server(" in line: depth=n
                                    if depth is not None and match:
                                        print("CMOBS_AI_PROFILE_SECTION",label,line.strip(),flush=True)
                                print("CMOBS_AI_PROFILE_ARCHIVE_OK",label,flush=True)
                                return
                            except (OSError,zipfile.BadZipFile):
                                continue
                        time.sleep(.5)
                    raise AssertionError("Missing readable active AI profile archive "+label)
                if not engaged_only:
                    profile("idle")
                cmd("effect give CMobsA minecraft:resistance infinite 4 true")
                cmd("gamemode survival CMobsA")
                profile("engaged")
                cmd("kill @e[tag=cmobs_ci_active_ai]")
                stop_fixture()
                print("CMOBS_AI_PROFILE_TARGETED_OK",flush=True)
                return
            if ai_active:
                cmd("gamerule doMobSpawning false")
                wait_log(r"doMobSpawning is now set to: false",30)
                cmd("gamemode survival CMobsA")
                cmd("gamemode spectator CMobsB")
                cmd("forceload add -16 -16 15 15")
                wait_log(r"Marked .*chunk",30)
                cmd("csummon cmobs_ci_mp:active_ai 7 -60 0")
                wait_log(r"Summoned custom mob cmobs_ci_mp:active_ai",30)
                selector="@e[tag=cmobs_ci_active_ai,limit=1]"
                def ai_state():
                    cmd(f"cmobs_ci_skill CMobsA {selector} aiactive")
                    match=wait_log(r"CMOBS_AI_STATE ([0-9a-f-]{36}) (true|false) (true|false) ([\d.]+) (\d+)",30)
                    return match[1],match[2]=="true",match[3]=="true",float(match[4]),int(match[5])
                def await_state(predicate,label):
                    deadline=time.monotonic()+20
                    while time.monotonic()<deadline:
                        s=ai_state()
                        if predicate(s): return s
                        time.sleep(.2)
                    raise AssertionError(label+" missing: "+str(s))
                near=await_state(lambda s:s[1] and s[2] and s[3]<5.5,"Active native pursuit/timed skill")
                print("CMOBS_AI_ACTIVE_NEAR_OK",near,flush=True)
                cmd("tp CMobsA 96 -60 0")
                cmd("tp CMobsB 96 -60 0")
                cmd(f"effect clear {selector} minecraft:glowing")
                # Wait for both a genuinely distant observation and a later
                # reapplication by the world-owned timed-skill scheduler.
                far=await_state(lambda s:s[0]==near[0] and s[3]>64 and s[2]
                                and s[4]>=near[4]+20,"Loaded distant timed skill")
                print("CMOBS_AI_LOADED_DISTANT_OK",far,flush=True)
                cmd("tp CMobsA 0 -60 0")
                cmd("tp CMobsB 3 -60 0")
                resumed=await_state(lambda s:s[0]==near[0] and s[1] and s[2]
                                    and s[3]<6,"Same active mob after return")
                print("CMOBS_AI_ACTIVE_RETURN_OK",resumed,flush=True)
                cmd(f"kill {selector}")
                stop_fixture()
                print("CMOBS_AI_ACTIVE_TARGETED_OK",flush=True)
                return
            if combo_gate:
                cmd("gamerule doMobSpawning false")
                cmd("tag CMobsA add custom_skill_cmobs_ci_mp_combo_gate")
                cmd("csummon cmobs_ci_mp:skill_target 2 -60 0")
                wait_log(r"Summoned custom mob cmobs_ci_mp:skill_target",30)
                target="@e[tag=cmobs_ci_skill_target,limit=1]"
                cmd(f"cmobs_ci_skill CMobsA {target} combogatesetup")
                wait_log(r"CMOBS_COMBO_GATE_MCDW mcdw:",30)
                time.sleep(1.1)
                cmd(f"cmobs_ci_skill CMobsA {target} combogatehit")
                wait_log(r"CMOBS_COMBO_GATE_DISABLED_OK mcdw:",30)
                cmd(f"kill {target}")
                cmd("csummon cmobs_ci_mp:skill_target 2 -60 0")
                wait_log(r"Summoned custom mob cmobs_ci_mp:skill_target",30)
                cmd("item replace entity CMobsA weapon.mainhand with mcdw:dagger_fangs_of_frost")
                time.sleep(1.1)
                cmd(f"cmobs_ci_skill CMobsA {target} combogatehit")
                wait_log(r"CMOBS_COMBO_GATE_ENABLED_OK mcdw:dagger_fangs_of_frost",30)
                stop_fixture()
                print("CMOBS_COMBO_GATE_TARGETED_OK",flush=True)
                return
            if gems_only:
                run_evolved_gems(cmd,wait_log,remaining_only=os.environ.get("CMOBS_GEMS_NEXT") == "1",
                                 advanced_only=os.environ.get("CMOBS_GEMS_ADVANCED") == "1",
                                 arcane_only=os.environ.get("CMOBS_GEMS_ARCANE") == "1")
                stop_fixture()
                print("CMOBS_EVOLVED_GEMS_TARGETED_OK",flush=True)
                return
            if ftb_only:
                run_ftb(cmd, wait_log, ftb_client)
                stop_fixture()
                print("CMOBS_FTB_TARGETED_OK", flush=True)
                return
            phase("idle", "CMobsB", truth("CMobsB", "snapshot"))
            partial = truth("CMobsB", "partial")
            if not 0 < partial[0] < 100 or partial[1:] != ("true", "false"):
                raise AssertionError("Unexpected partial posture: " + str(partial))
            phase("partial-first", "CMobsB", partial, view="first")
            phase("partial-back", "CMobsB", partial, view="back")
            cmd("tp CMobsA -4 -60 0 -90 0")
            cmd("tp CMobsB 4 -60 0 90 0")
            phase("partial-front", "CMobsB", partial, view="front")
            cmd("tp CMobsA 0 -60 0 -90 0")
            cmd("tp CMobsB 3 -60 0 90 0")
            phase("partial-inventory", "CMobsB", partial, view="inventory")
            phase("self-toggle-off", "CMobsB", truth("CMobsB", "hideSelf"), False, "back")
            phase("self-toggle-on", "CMobsB", truth("CMobsB", "showSelf"), True, "back")
            other = truth("CMobsA", "partial")
            if not 0 < other[0] < 100:
                raise AssertionError("Role reversal failed")
            phase("reversed", "CMobsA", other)
            broken = truth("CMobsB", "stagger")
            if broken != (0, "true", "true"):
                raise AssertionError("Expected broken posture, got " + str(broken))
            phase("stagger", "CMobsB", broken)
            cmd("team add ci_hidden")
            cmd("team modify ci_hidden nametagVisibility never")
            cmd("team join ci_hidden CMobsB")
            phase("hidden-name", "CMobsB", broken, view="back", remote=False)
            cmd("team leave CMobsB")
            phase("visible-again", "CMobsB", broken)
            print("CMOBS_MULTIPLAYER_POSTURE_PHASES_OK")
            # Leave the observer's actual tracking range, then re-enter it.
            # The owner remains damaged throughout (long fixture regen delay).
            cmd("tp CMobsA 112 -60 0 -90 0")
            (coord / "phase.txt").write_text("tracking-away")
            wait_files([coord / "tracking-away-CMobsA.ok"], 30)
            cmd("tp CMobsA 0 -60 0 -90 0")
            phase("tracking-return", "CMobsB", broken)
            print("CMOBS_MULTIPLAYER_TRACKING_REENTRY_OK")

            # Separate Stage 2 checks with two real players and many extra-spawn
            # attempts per tick. A cap of one must remain one across both players.
            def exact_count(selector, count):
                cmd("execute if entity " + selector)
                if count == 0:
                    wait_log(r"Test failed")
                else:
                    wait_log(rf"Test passed, count: {count}\b")
            # The cap fixture is a chicken; allow natural spawning only while
            # peaceful so unrelated hostile mobs cannot survive into PvP phases.
            cmd("difficulty peaceful")
            wait_log(r"(?i)difficulty.*peaceful")
            cmd("gamerule doMobSpawning true")
            wait_log(r"Gamerule doMobSpawning is now set to: true")
            # Confirm a successful spawn rather than treating zero as a cap pass.
            for _ in range(30):
                cmd("execute if entity @e[tag=cmobs_ci_cap]")
                match = wait_log(r"Test failed|Test passed, count: (\d+)")
                if match[1]:
                    if int(match[1]) != 1:
                        raise AssertionError("Extra spawn cap exceeded: " + match[1])
                    break
                time.sleep(1)
            else:
                raise AssertionError("Extra spawn fixture never spawned")
            time.sleep(3)
            exact_count("@e[tag=cmobs_ci_cap]", 1)
            print("CMOBS_MULTIPLAYER_SPAWN_CAP_OK")
            cmd("gamerule doMobSpawning false")
            wait_log(r"Gamerule doMobSpawning is now set to: false")
            cmd("difficulty easy")
            wait_log(r"(?i)difficulty.*easy")
            cmd("gamerule cmobsDisableSpawnStands true")
            cmd('summon minecraft:armor_stand 1 -60 5 {Tags:["cmobs_ci_spawn_stand"],NoGravity:1b}')
            wait_log(r"Summoned new")
            cmd('summon minecraft:item 1 -60 5 {Tags:["cmobs_ci_payment"],PickupDelay:32767s,NoGravity:1b,Item:{id:"minecraft:gold_ingot",Count:2b}}')
            wait_log(r"Summoned new")
            exact_count("@e[tag=cmobs_ci_stand_result]", 0)
            exact_count("@e[tag=cmobs_ci_payment]", 1)
            cmd("gamerule cmobsDisableSpawnStands false")
            time.sleep(2)
            exact_count("@e[tag=cmobs_ci_stand_result]", 1)
            exact_count("@e[tag=cmobs_ci_spawn_stand]", 0)
            exact_count("@e[tag=cmobs_ci_payment]", 0)
            print("CMOBS_MULTIPLAYER_SPAWN_STAND_OK")
            # Real melee and arrow DamageSource paths; spell and failed-swing
            # dispatch are invoked directly by the test-only server command.
            cmd("csummon cmobs_ci_mp:skill_target 1 -60 2")
            wait_log(r"Summoned custom mob cmobs_ci_mp:skill_target")
            for name in ("melee", "ranged", "miss", "cast"):
                cmd("tag CMobsA add custom_skill_cmobs_ci_mp_" + name)
                wait_log(r"Added tag")
            def skill(action, expected, player="CMobsA"):
                cmd(f"cmobs_ci_skill {player} @e[tag=cmobs_ci_skill_target,limit=1] {action}")
                match = wait_log(r"CMOBS_SKILL_PROBE " + action + r" (-?\d+) (-?\d+) (-?\d+) (-?\d+)", 30)
                actual = tuple(map(int, match.groups()))
                if actual != expected:
                    raise AssertionError(f"{player} {action}: {actual}, expected {expected}")
            cmd("item replace entity CMobsA weapon.mainhand with minecraft:iron_sword")
            time.sleep(1)
            skill("melee", (0,-1,-1,-1))
            print("CMOBS_SKILL_PLAYER_MELEE_OK")
            time.sleep(1.1)
            cmd("cmobs_ci_skill CMobsA @e[tag=cmobs_ci_skill_target,limit=1] rejectedmelee")
            wait_log(r"CMOBS_REJECTED_MELEE_NO_PROC_OK", 30)
            time.sleep(1.2)
            cmd("item replace entity CMobsA weapon.mainhand with minecraft:bow")
            skill("ranged", (1,0,-1,-1))
            print("CMOBS_SKILL_RANGED_DAMAGE_CALLBACK_OK")
            skill("success", (1,0,-1,-1))
            time.sleep(.5)
            skill("snapshot", (1,0,-1,-1))
            skill("miss", (1,0,-1,-1))
            time.sleep(.5)
            skill("snapshot", (1,0,0,-1))
            print("CMOBS_SKILL_FAILED_ATTACK_DISPATCH_OK")
            skill("wrongspell", (1,0,0,-1))
            skill("spell", (1,0,0,0))
            skill("snapshot", (-1,-1,-1,0), player="CMobsB")
            print("CMOBS_SKILL_SPELL_RELEASE_DISPATCH_OK")
            # Exercise the actual registered Fabric client-to-server packet.
            (coord / "phase.txt").write_text("miss-packet")
            wait_files([coord / ("miss-packet-" + name + ".ok") for name in ("CMobsA", "CMobsB")], 20)
            time.sleep(.6)
            skill("snapshot", (1,0,1,0))
            print("CMOBS_SKILL_FAILED_ATTACK_PACKET_OK")
            # Real damage callback and duplicate suppression; verify client HUD
            # matches server count, then actual miss packet and timeout resets.
            def combo(action, expected=None):
                cmd(f"cmobs_ci_skill CMobsA @e[tag=cmobs_ci_skill_target,limit=1] {action}")
                value = int(wait_log(r"CMOBS_COMBO_STATE (\d+)")[1])
                if expected is not None and value != expected:
                    raise AssertionError(f"Combo {action}: {value}, expected {expected}")
                return value
            def combo_client(expected, label):
                phase_name = f"combo-check-{expected}-{label}"
                (coord / "phase.txt").write_text(phase_name)
                wait_files([coord / (phase_name + "-CMobsA.ok")], 20)
            combo("combosnapshot", 0)
            cmd("item replace entity CMobsA weapon.mainhand with minecraft:iron_sword")
            time.sleep(1.1)
            combo("combohit", 1)
            combo_client(1, "first")
            time.sleep(1.1)
            combo("combohit", 2)
            combo_client(2, "second")
            (coord / "phase.txt").write_text("miss-packet-combo")
            wait_files([coord / ("miss-packet-combo-" + name + ".ok") for name in ("CMobsA", "CMobsB")], 20)
            time.sleep(.4)
            combo("combosnapshot", 0)
            combo_client(0, "miss")
            combo("combohit", 1)
            for _ in range(30):
                if combo("combosnapshot") == 0:
                    break
                time.sleep(.5)
            else:
                raise AssertionError("Combo did not expire")
            combo_client(0, "expired")
            print("CMOBS_COMBAT_COMBO_GAIN_MISS_TIMEOUT_SYNC_OK")
            # Keep independent integration failures from masking posture/lifecycle regressions.
            integration_errors = []
            try:
                cmd("cmobs_ci_skill CMobsA @e[tag=cmobs_ci_skill_target,limit=1] mana")
                wait_log(r"CMOBS_MANA_COMPAT_OK", 30)
                print("CMOBS_COMBAT_MANA_SPEND_RESTORE_OVERCHARGE_OK")
            except (RuntimeError, AssertionError) as exc:
                integration_errors.append("mana: " + str(exc))
            try:
                cmd("cmobs_ci_skill CMobsA @e[tag=cmobs_ci_skill_target,limit=1] realrelease")
                wait_log(r"CMOBS_SPELL_ENGINE_RELEASE_API_OK", 30)
                time.sleep(1.5)
                cmd("cmobs_ci_skill CMobsA @e[tag=cmobs_ci_skill_target,limit=1] finisherreleasecheck")
                wait_log(r"CMOBS_GEM_FINISHER_RELEASE_OK", 30)
                print("CMOBS_SKILL_REAL_SPELL_ENGINE_RELEASE_OK")
                cmd("tp CMobsB CMobsA")
                time.sleep(.25)
                cmd("cmobs_ci_skill CMobsA CMobsB bloomteam")
                wait_log(r"CMOBS_BLOOM_TEAM_NEUTRAL_OK",30)
                cmd("team add cmobs_bloom_ci")
                cmd("team join cmobs_bloom_ci CMobsA")
                cmd("team join cmobs_bloom_ci CMobsB")
                cmd("cmobs_ci_skill CMobsA CMobsB bloomteam")
                wait_log(r"CMOBS_BLOOM_TEAM_ALLY_OK",30)
                cmd("team remove cmobs_bloom_ci")
                cmd("cmobs_ci_skill CMobsA CMobsB bloomteam")
                wait_log(r"CMOBS_BLOOM_TEAM_NEUTRAL_OK",30)
                print("CMOBS_BLOOM_SCOREBOARD_JOIN_LEAVE_OK")
            except (RuntimeError, AssertionError) as exc:
                integration_errors.append("Spell Engine release: " + str(exc))

            if os.environ.get("CMOBS_PROFILE") == "combat":
                try:
                    run_ftb(cmd, wait_log, ftb_client)
                except (RuntimeError, AssertionError) as exc:
                    integration_errors.append("FTB party healing: " + str(exc))
                finally:
                    cmd("team leave CMobsA")
                    cmd("team leave CMobsB")

            try:
                cmd("cmobs_ci_skill CMobsA @e[tag=cmobs_ci_skill_target,limit=1] gems")
                wait_log(r"CMOBS_SMITHERZ_SOCKET_EXTRACTION_OK", 30)
                print("CMOBS_COMBAT_SMITHERZ_SOCKET_EXTRACTION_OK")
                wait_log(r"CMOBS_SMITHERZ_RUBY_ATTRIBUTE_OK", 30)
                wait_log(r"CMOBS_SMITHERZ_RUBY_SKILL_OK", 30)
                print("CMOBS_COMBAT_SMITHERZ_RUBY_ATTRIBUTE_SKILL_OK")
            except (RuntimeError, AssertionError) as exc:
                integration_errors.append("SmitherZ: " + str(exc))
            try:
                # Ruby's prior deterministic Bloodlust test can leave a short cooldown.
                time.sleep(.5)
                cmd("cmobs_ci_skill CMobsA @e[tag=cmobs_ci_skill_target,limit=1] gemmatrix")
                wait_log(r"CMOBS_GEM_TIER1_MATRIX_OK", 30)
                print("CMOBS_COMBAT_ALL_TIER1_GEMS_OK")
                time.sleep(.5)
                cmd("cmobs_ci_skill CMobsA @e[tag=cmobs_ci_skill_target,limit=1] gemmatrix5")
                wait_log(r"CMOBS_GEM_TIER5_MATRIX_OK", 30)
                cmd("cmobs_ci_skill CMobsA @e[tag=cmobs_ci_skill_target,limit=1] gemtierattributes")
                wait_log(r"CMOBS_GEM_TIER2_ATTRIBUTES_OK", 30)
                time.sleep(.5)
                cmd("cmobs_ci_skill CMobsA @e[tag=cmobs_ci_skill_target,limit=1] shadowphase")
                wait_log(r"CMOBS_GEM_SHADOWPHASE_TRANSITION_OK", 30)
            except (RuntimeError, AssertionError) as exc:
                integration_errors.append("Gem matrix: " + str(exc))
            # Real damage pipeline with both connected players. Reset only the
            # disposable fixture's previous synthetic posture states.
            for player, peer in (("CMobsA", "CMobsB"), ("CMobsB", "CMobsA")):
                cmd(f"cmobs_ci_skill {player} {peer} combatreset")
                wait_log(r"CMOBS_SKILL_PROBE combatreset")
            cmd("cmobs_ci_skill CMobsB CMobsA parry")
            wait_log(r"CMOBS_COMBAT_PROBE parry", 30)
            phase("real-parry-attacker", "CMobsA", truth("CMobsA", "snapshot"))
            print("CMOBS_COMBAT_REAL_PARRY_OK")
            time.sleep(1.1)
            cmd("cmobs_ci_skill CMobsB CMobsA startblock")
            wait_log(r"CMOBS_SKILL_PROBE startblock")
            (coord / "phase.txt").write_text("hold-block")
            wait_files([coord / "hold-block-CMobsB.ok"], 25)
            for _ in range(30):
                cmd("cmobs_ci_skill CMobsB CMobsA blockstate")
                match = wait_log(r"CMOBS_BLOCK_STATE (true|false) (\d+) (\d+)")
                if match[1] == "true" and int(match[2]) > int(match[3]) + 2:
                    break
                time.sleep(.2)
            else:
                raise AssertionError("Client-held shield never reached sustained server block")
            cmd("cmobs_ci_skill CMobsB CMobsA block")
            wait_log(r"CMOBS_COMBAT_PROBE block", 30)
            (coord / "phase.txt").write_text("release-block")
            wait_files([coord / "block-released-CMobsB.ok"], 20)
            state = truth("CMobsB", "snapshot")
            if not 0 < state[0] < 100:
                raise AssertionError("Real block posture not reduced")
            print("CMOBS_COMBAT_REAL_BLOCK_OK")
            time.sleep(1.1)
            cmd("cmobs_ci_skill CMobsB CMobsA unblocked")
            wait_log(r"CMOBS_COMBAT_PROBE unblocked", 30)
            print("CMOBS_COMBAT_REAL_UNBLOCKED_DAMAGE_OK")
            # Natural configured regeneration; poll server truth rather than
            # assuming the runner sustains precisely 20 TPS.
            for _ in range(30):
                state = truth("CMobsB", "snapshot")
                if state == (100, "false", "false"):
                    break
                time.sleep(.5)
            else:
                raise AssertionError("Player posture did not recover")
            phase("real-recovered", "CMobsB", state)
            print("CMOBS_COMBAT_NATURAL_REGEN_OK")
            # Keep a damaged owner stable during observer dimension transfer.
            truth("CMobsB", "longDisplay")
            partial = truth("CMobsB", "partial")
            if not 0 < partial[0] < 100:
                raise AssertionError("Dimension fixture did not start with damaged posture")
            phase("dimension-before", "CMobsB", partial)
            cmd("execute in minecraft:the_nether run tp CMobsA 0 129 0")
            (coord / "phase.txt").write_text("dimension-away")
            wait_files([coord / "dimension-away-CMobsA.ok"], 50)
            cmd("execute in minecraft:overworld run tp CMobsA 0 -60 0 -90 0")
            phase("dimension-return", "CMobsB", partial)
            print("CMOBS_MULTIPLAYER_DIMENSION_REENTRY_OK")
            # A real death/respawn must clear both HUD and overhead state;
            # keep the peer connected, and do not reset fixture combat maps.
            cmd("gamerule doImmediateRespawn true")
            cmd("spawnpoint CMobsB 3 -60 0")
            (coord / "phase.txt").write_text("respawn-wait")
            cmd("kill CMobsB")
            wait_files([coord / "respawn-wait-CMobsB.ok"], 40)
            state = truth("CMobsB", "snapshot")
            if state != (100, "false", "false"):
                raise AssertionError("Respawn inherited previous combat state: " + str(state))
            phase("respawn-clean", "CMobsB", state)
            print("CMOBS_MULTIPLAYER_RESPAWN_CLEAN_OK")
            # Static two-client baseline: same scene, no scripted attacks,
            # compare idle and a stable visible posture bar without screenshots.
            def performance(label):
                (coord / "phase.txt").write_text("performance-" + label)
                names = ("CMobsA", "CMobsB")
                wait_files([coord / f"performance-{label}-{name}.ok" for name in names], 40)
                import csv
                import math
                import statistics
                for name in names:
                    with (coord / f"performance-{label}-{name}.csv").open(encoding="utf-8") as source:
                        samples = list(csv.DictReader(source))
                    if len(samples) != 10:
                        raise AssertionError("Missing performance samples: " + name)
                    fields = ("fps", "packets_sent_per_second", "packets_received_per_second", "heap_used_bytes", "heap_committed_bytes")
                    summary = {}
                    for field in fields:
                        values = [float(row[field]) for row in samples]
                        if not all(math.isfinite(v) and v >= 0 for v in values):
                            raise AssertionError("Invalid performance sample: " + field)
                        summary[field] = {"mean": statistics.fmean(values), "min": min(values), "max": max(values)}
                    print("CMOBS_CLIENT_PERFORMANCE", label, name, json.dumps(summary, sort_keys=True), flush=True)
            performance("idle")
            truth("CMobsB", "longDisplay")
            performance_state = truth("CMobsB", "partial")
            if not 0 < performance_state[0] < 100:
                raise AssertionError("Performance fixture did not have visible damaged posture")
            phase("performance-visible-setup", "CMobsB", performance_state)
            performance("visible")
            print("CMOBS_CLIENT_PERFORMANCE_OK")



            # The user wants representative basic weapons, not every weapon mod.
            # Only the explicit combat profile has these installed providers.
            if os.environ.get("CMOBS_PROFILE") == "combat":
                try:
                    cmd("tp CMobsA 0 -60 0 0 0")
                    cmd("execute at CMobsA run summon minecraft:sheep ~ ~ ~2 {Tags:[\"cmobs_ci_weapon_target\"],NoAI:1b,NoGravity:1b,PersistenceRequired:1b,Silent:1b,Health:200f,Attributes:[{Name:\"minecraft:generic.max_health\",Base:200d}]}")
                    selector="@e[tag=cmobs_ci_weapon_target,limit=1]"
                    for item in ("minecraft:iron_sword","paladins:iron_claymore","rogues:netherite_dagger","mcdw:dagger_fangs_of_frost"):
                        # Shared cooldown is 240 server ticks; allow real elapsed time.
                        time.sleep(13)
                        cmd("tp CMobsA 0 -60 0 0 0")
                        cmd(f"tp {selector} 0 -60 2")
                        cmd(f"data merge entity {selector} {{Health:200f}}")
                        cmd(f"item replace entity CMobsA weapon.mainhand with {item}")
                        time.sleep(.5)
                        for hit in range(5):
                            cmd(f"cmobs_ci_skill CMobsA {selector} weaponhit")
                            wait_log(r"CMOBS_WEAPON_HIT_OK "+re.escape(item)+r" "+str(hit+1)+r" "+str(hit+1),30)
                            if hit<4: time.sleep(1.05)
                        cmd(f"cmobs_ci_skill CMobsA {selector} weaponrelease")
                        wait_log(r"CMOBS_WEAPON_RELEASE_OK "+re.escape(item),30)
                        time.sleep(1.3)
                        cmd(f"cmobs_ci_skill CMobsA {selector} weaponreleased")
                        wait_log(r"CMOBS_WEAPON_COMPLETED_OK "+re.escape(item),30)
                        # A fresh same-type stack must clear any newly earned momentum.
                        time.sleep(1.1)
                        cmd("tp CMobsA 0 -60 0 0 0")
                        cmd(f"tp {selector} 0 -60 2")
                        cmd(f"cmobs_ci_skill CMobsA {selector} weaponhit")
                        wait_log(r"CMOBS_WEAPON_HIT_OK "+re.escape(item),30)
                        cmd(f"item replace entity CMobsA weapon.mainhand with {item}{{CMobsCISwap:1b}}")
                        time.sleep(.4)
                        cmd(f"cmobs_ci_skill CMobsA {selector} weaponswap")
                        wait_log(r"CMOBS_WEAPON_SWAP_OK "+re.escape(item),30)
                    cmd(f"kill {selector}")
                    print("CMOBS_REPRESENTATIVE_WEAPONS_OK")
                except (RuntimeError,AssertionError) as exc:
                    integration_errors.append("Representative weapons: "+str(exc))

            stop_fixture()
            print("CMOBS_MULTIPLAYER_POSTURE_CORE_OK")
            if integration_errors:
                raise AssertionError("Integration regressions:\n" + "\n".join(integration_errors))
        finally:
            for proc in reversed(processes):
                if proc.poll() is None:
                    subprocess.run(["taskkill", "/PID", str(proc.pid), "/T", "/F"],
                                   stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, timeout=30)
                    proc.wait(timeout=30)
            reader.join(timeout=5)
            for log in logs:
                log.close()
            shutil.copytree(coord, evidence / "screens", dirs_exist_ok=True)
            for name, run in client_runs:
                if (run / "logs/latest.log").is_file():
                    shutil.copy2(run / "logs/latest.log", evidence / (name + "-latest.log"))
            for log in evidence.glob("*.log"):
                content = log.read_text(encoding="utf-8", errors="replace")
                # Preserve connection/screen transitions even when a large
                # dependency's repeated model warnings dominate the log tail.
                if log.name.startswith("CMobs"):
                    for line in content.splitlines():
                        if any(marker in line for marker in ("CMOBS_POSTURE_", "CMOBS_RENDERER_", "Connecting to", "Disconnected", "Connection refused", "Caused by:")):
                            print(log.name, line, flush=True)
                if log.name == "server.log":
                    for line in content.splitlines():
                        if "CMOBS_FTB_" in line or "CMOBS_PROBE_FAILURE" in line or "CMOBS_BLOOM_TEAM_" in line:
                            print(log.name, line, flush=True)
                print(log.name, content[-8000:])

if __name__ == "__main__":
    main()
