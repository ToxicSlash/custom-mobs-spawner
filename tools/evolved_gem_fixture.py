"""Targeted real release/effect witnesses for existing approved evolved gems."""
import re
import time

PATTERN = r"CMOBS_EVOLVED_STATE ([0-9a-f-]{36}) ([\d.]+) " + " ".join(["(true|false)"]*8) + r" (\d+) (\d+) (\d+)"

def run_evolved_gems(cmd, wait):
    def invoke(action,target="primary"):
        cmd(f"cmobs_ci_skill CMobsA @e[tag=cmobs_ci_evolved_{target},limit=1] {action}")
    def snapshot(target="primary"):
        invoke("evolvedsnapshot",target)
        m=wait(PATTERN,30)
        uid,hp,*tail=m.groups()
        flags=[v=="true" for v in tail[:8]]
        bombs,combo,tick=map(int,tail[8:])
        names=("slow","combustion","chill","vulnerable","kindle","storm","radial","topaz")
        return dict(uuid=uid,hp=float(hp),**dict(zip(names,flags)),bombs=bombs,combo=combo,tick=tick)
    def summon(name,x,z):
        cmd(f"csummon cmobs_ci_mp:evolved_{name} {x} -60 {z}")
        wait(r"Summoned custom mob cmobs_ci_mp:evolved_"+name,30)
    def wait_state(predicate,target="primary",timeout=8):
        end=time.monotonic()+timeout
        while time.monotonic()<end:
            s=snapshot(target)
            if s["combo"]!=0: raise AssertionError("Secondary effect regenerated combo: "+str(s))
            if predicate(s): return s
            time.sleep(.1)
        raise AssertionError("Missing evolved ability witness: "+str(s))
    def setup():
        cmd("kill @e[tag=cmobs_ci_evolved]")
        # Commands are serialized on the server; fresh targets avoid prior
        # damage immunity/combustion contaminating another family.
        cmd("tp CMobsA 0 -60 0 -90 0")
        cmd("tp CMobsB 7 -60 7")
        summon("primary",-2,0)
        summon("nearby",-3,2)
        summon("friendly",-2,1)
    def release(action):
        invoke(action)
        return int(wait(r"CMOBS_EVOLVED_RELEASE "+action+r" (\d+)",30)[1])
    def cooldown(start):
        end=time.monotonic()+40
        while time.monotonic()<end:
            if snapshot()["tick"]>=start+245: return
            time.sleep(.5)
        raise AssertionError("Shared finisher cooldown did not elapse")
    def friendly_untouched():
        s=snapshot("friendly")
        if s["hp"]!=100 or any(s[k] for k in ("slow","combustion","chill","vulnerable")):
            raise AssertionError("Non-hostile control affected: "+str(s))
    cmd("gamerule doMobSpawning false")
    setup()
    start=release("evolvedradial")
    s=wait_state(lambda s:s["radial"] and s["slow"] and s["hp"]<100)
    if s["storm"]: raise AssertionError("Tier III started Tier V storm")
    friendly_untouched()
    print("CMOBS_OVERLOAD_ACTUAL_IMPACT_OK",s,flush=True)
    cooldown(start)
    setup()
    start=release("evolvedstorm")
    s=wait_state(lambda s:s["storm"] and s["slow"] and s["hp"]<100)
    if s["radial"]: raise AssertionError("Tier V retained Tier III pulse")
    secondary=wait_state(lambda s:s["slow"] and s["hp"]<100,"nearby")
    friendly_untouched()
    print("CMOBS_THUNDERSTORM_ACTUAL_IMPACT_OK",s,secondary,flush=True)
    cooldown(start)
    setup()
    start=release("evolvedmagma")
    # Both hostile targets are behind the caster, outside the initial forward
    # flame-wave cone. Record pending bombs before an actual landing.
    s=wait_state(lambda s:s["topaz"] and s["bombs"]>0)
    if s["hp"]!=100 or s["bombs"]>6:
        raise AssertionError("Bomb damaged before landing or exceeded cap: "+str(s))
    hit=wait_state(lambda s:s["hp"]<100 and s["combustion"] and s["kindle"])
    if hit["tick"]-s["tick"]<1: raise AssertionError("No delayed impact")
    friendly_untouched()
    print("CMOBS_MAGMA_ACTUAL_LANDING_OK",s,hit,flush=True)
    cooldown(start)
    setup()
    release("evolvedfrost")
    s=wait_state(lambda s:s["hp"]<100 and s["vulnerable"] and not s["chill"])
    neighbor=wait_state(lambda s:s["chill"],"nearby")
    if neighbor["hp"]!=100: raise AssertionError("Avalanche recursively shattered same cast")
    friendly_untouched()
    print("CMOBS_AVALANCHE_ACTUAL_PROPAGATION_OK",s,neighbor,flush=True)
    cmd("kill @e[tag=cmobs_ci_evolved]")
