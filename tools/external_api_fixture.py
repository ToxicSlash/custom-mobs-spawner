"""Dedicated real external attachment, cooldown, reload, unload and restart fixture."""
import json
import os
from pathlib import Path
import queue
import re
import shutil
import subprocess
import sys
import tempfile
import threading
import time
import urllib.request

sys.path.insert(0, str(Path(__file__).resolve().parent))
from smoke_server import ROOT, OUT, resolve, metadata, sha, provided
from provider_export import export_provider
from smoke_client import verified_probe

COOLDOWN = 240
EFFECT_DURATION = 1200
TARGET = "@e[tag=cmobs_ext_guard,limit=1]"
ALL_TARGETS = "@e[tag=cmobs_ext_guard]"
STATE = r"CMOBS_EXTERNAL_STATE ([0-9a-f-]{36}) (-?\d+) (true|false) (true|false) (\d+) (\d+) (\d+)"
def main():
    evidence = OUT / "external-api"
    evidence.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix="cmobs-ext-", dir=os.environ["RUNNER_TEMP"]) as tmp:
        root = Path(tmp)
        mods = root / "mods"
        mods.mkdir()
        tested = []
        for jar in resolve():
            dest = mods / jar.name
            if dest.exists(): raise RuntimeError("Duplicate runtime filename: "+jar.name)
            shutil.copy2(jar, dest)
            if sha(dest)!=sha(jar): raise RuntimeError("Staged runtime hash mismatch")
            tested.append(dest)
        runtime_hashes = {p.name:sha(p) for p in tested}
        (evidence/"runtime.json").write_text(json.dumps(runtime_hashes,indent=2))
        probe = verified_probe()
        shutil.copy2(probe, mods / probe.name)
        (root/"eula.txt").write_text("eula=true\n")
        (root/"server.properties").write_text("server-ip=127.0.0.1\nserver-port=0\nonline-mode=true\nlevel-type=minecraft:flat\nview-distance=3\nsimulation-distance=3\n")
        pack = root/"world/datapacks/external"
        pack.mkdir(parents=True)
        (pack/"pack.mcmeta").write_text(json.dumps({"pack":{"pack_format":15,"description":"External provider CI only"}}))
        data = pack/"data/cmobs_ext/cmobs"
        def fixture(folder,name,value):
            path = data/folder/(name+".json")
            path.parent.mkdir(parents=True,exist_ok=True)
            path.write_text(json.dumps(value))
        fixture("custom_mobs","guard",{"entity":"minecraft:husk","custom_name":"External Guard",
            "tags":["cmobs_ext_guard"],"health":100,"attributes":[{"id":"minecraft:generic.max_health","base":100},{"id":"minecraft:generic.attack_damage","base":7}],
            "equipment":{"head":"minecraft:iron_helmet","mainhand":"minecraft:iron_sword"},
            "nbt":"{NoAI:1b,NoGravity:1b,PersistenceRequired:1b}"})
        for name in ("pulse","a-b","a_b"):
            fixture("skills",name,{"trigger":"timed","chance":1,"interval_ticks":5,"cooldown_ticks":COOLDOWN,
                "cooldown_on_start":True,"conditions":[{"type":"health","max":45}],
                "actions":[{"type":"effect","id":"minecraft:glowing","target":"self","duration":EFFECT_DURATION,
                    "stack":True,"max_amplifier":10}]})
        launcher = root/"server.jar"
        with urllib.request.urlopen("https://meta.fabricmc.net/v2/versions/loader/1.20.1/0.18.6/1.0.3/server/jar",timeout=90) as r, launcher.open("wb") as f:
            shutil.copyfileobj(r,f)
        proc = None
        reader = None
        messages = queue.Queue()
        def boot(label):
            nonlocal proc, reader, messages
            messages = queue.Queue()
            proc = subprocess.Popen(["java","-Xmx2G","-Dcmobs.ci.external=true","-jar",str(launcher),"nogui"],
                cwd=root,stdin=subprocess.PIPE,stdout=subprocess.PIPE,stderr=subprocess.STDOUT,text=True,encoding="utf-8",errors="replace",bufsize=1)
            def collect(p,q):
                with (evidence/(label+".log")).open("w",encoding="utf-8") as log:
                    for line in p.stdout:
                        log.write(line)
                        log.flush()
                        if "CMOBS_EXTERNAL" in line: print(line.strip(),flush=True)
                        q.put(line)
                    q.put(None)
            reader = threading.Thread(target=collect,args=(proc,messages),daemon=True)
            reader.start()
            wait(r"Done \(",600)
        def wait(pattern,timeout=30):
            deadline = time.monotonic()+timeout
            heartbeat = time.monotonic()+20
            while time.monotonic()<deadline:
                try: line = messages.get(timeout=1)
                except queue.Empty:
                    if time.monotonic()>=heartbeat:
                        print("CMOBS_EXTERNAL_WAIT",pattern,flush=True)
                        heartbeat=time.monotonic()+20
                    continue
                if line is None or "CMOBS_EXTERNAL_FAILURE" in line:
                    raise RuntimeError("Server stopped or probe failed: "+str(line))
                match=re.search(pattern,line)
                if match: return match
            raise RuntimeError("Missing marker "+pattern)
        def cmd(value):
            proc.stdin.write(value+"\n")
            proc.stdin.flush()
        def loaded(expected, attempts=60):
            for _ in range(attempts):
                cmd("execute if entity "+ALL_TARGETS)
                match=wait(r"Test failed|Test passed, count: (\d+)")
                count=int(match[1] or 0)
                if count==expected: return
                time.sleep(1)
            raise AssertionError("External entity loaded count mismatch: "+str(expected))
        def state(action="snapshot"):
            cmd("cmobs_ci_external "+TARGET+" "+action)
            m=wait(STATE)
            if m[1]!=uuid or m.groups()[2:5]!=("true","true","1"):
                raise AssertionError("External UUID/tag mismatch: "+str(m.groups()))
            return int(m[2]), int(m[6]), int(m[7])
        def cast_tick(snapshot):
            amp,tick,duration=snapshot
            if amp<0 or not 0<duration<=EFFECT_DURATION:
                raise AssertionError("Missing timed effect witness")
            return tick-(EFFECT_DURATION-duration)
        def next_pulse(previous, last_cast=None):
            deadline=time.monotonic()+45
            while time.monotonic()<deadline:
                snapshot=state()
                amp,tick,_=snapshot
                if amp==previous+1:
                    cast=cast_tick(snapshot)
                    if last_cast is not None and not COOLDOWN<=cast-last_cast<=COOLDOWN+5:
                        raise AssertionError(f"Cooldown violated: previous={last_cast} cast={cast} interval={cast-last_cast}")
                    return cast
                if amp!=previous:
                    raise AssertionError("Duplicate or missing timed effect: "+str(snapshot))
                time.sleep(.2)
            raise AssertionError("Attached timed skill did not execute")
        def lifecycle_resume(label, previous, last_cast):
            snapshot=state()
            # A transition must actually finish while the old deadline is
            # still active, otherwise it cannot demonstrate preservation.
            if snapshot[1]>=last_cast+COOLDOWN:
                raise AssertionError(label+" transition exceeded active cooldown window")
            if snapshot[0]!=previous:
                raise AssertionError(label+" cast before prior cooldown expired: "+str(snapshot))
            cast=next_pulse(previous,last_cast)
            print("CMOBS_EXTERNAL_COOLDOWN_PERSISTED",label,last_cast,cast,cast-last_cast,flush=True)
            return cast
        def stop():
            cmd("save-all flush")
            wait(r"Saved the game",60)
            cmd("stop")
            if proc.wait(timeout=90): raise RuntimeError("External server shutdown failed")
            reader.join(timeout=10)
        try:
            boot("initial")
            cmd("gamerule doMobSpawning false")
            wait(r"doMobSpawning is now set to: false")
            cmd("forceload add 512 512 559 559")
            wait(r"Marked .*chunk")
            for _ in range(60):
                cmd('summon minecraft:marker 536 100 536 {Tags:["cmobs_ext_ready"]}')
                wait(r"Summoned new|That position is not loaded|Unable to summon entity")
                cmd("execute if entity @e[tag=cmobs_ext_ready]")
                if wait(r"Test failed|Test passed, count: (\d+)")[1]: break
                time.sleep(1)
            else: raise AssertionError("Remote fixture not loaded")
            cmd("kill @e[tag=cmobs_ext_ready]")
            wait(r"Killed")
            cmd("execute positioned 536 100 536 run cmobs_ci_external create")
            uuid=wait(r"CMOBS_EXTERNAL_CREATE_OK ([0-9a-f-]{36})")[1]
            loaded(1)
            assert state()[0]==-1
            state("arm")
            first=next_pulse(-1)
            cast=next_pulse(0,first)
            print("CMOBS_EXTERNAL_EXECUTION_COOLDOWN_OK",first,cast,flush=True)
            # Keep the mob eligible and the stacking effect intact throughout
            # transitions. A reset of either cooldown is now observable.
            cmd("reload")
            wait(r"Sending reload packet to clients",60)
            cast=lifecycle_resume("datapack",1,cast)
            print("CMOBS_EXTERNAL_DATAPACK_RELOAD_OK",flush=True)
            cmd("save-all flush")
            wait(r"Saved the game",60)
            cmd("forceload remove 512 512 559 559")
            wait(r"Unmarked .*chunk")
            loaded(0)
            cmd("forceload add 512 512 559 559")
            wait(r"Marked .*chunk")
            loaded(1)
            cast=lifecycle_resume("chunk",2,cast)
            print("CMOBS_EXTERNAL_CHUNK_RELOAD_OK",flush=True)
            stop()
            boot("restart")
            loaded(1)
            lifecycle_resume("restart",3,cast)
            stop()
            print("CMOBS_EXTERNAL_RESTART_OK",flush=True)
            if {p.name:sha(p) for p in tested}!=runtime_hashes:
                raise RuntimeError("Tested runtime changed across restart")
            export_provider(tested, ROOT/"ci-provider", ROOT, metadata, sha, provided)
        finally:
            if proc is not None and proc.poll() is None:
                proc.terminate()
                try: proc.wait(timeout=15)
                except subprocess.TimeoutExpired:
                    proc.kill()
                    proc.wait(timeout=15)
            if reader is not None: reader.join(timeout=10)
if __name__=="__main__":
    main()
