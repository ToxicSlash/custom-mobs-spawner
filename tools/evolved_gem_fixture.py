"""Targeted real release/effect witnesses for existing approved evolved gems."""
import re
import time

PATTERN = r"CMOBS_EVOLVED_STATE ([0-9a-f-]{36}) ([\d.]+) " + " ".join(["(true|false)"]*8) + r" (\d+) (\d+) (\d+)"

def run_evolved_gems(cmd, wait, remaining_only=False, advanced_only=False, arcane_only=False):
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
    def clock():
        # The connected caster is a stable witness even if an effect kills all mobs.
        cmd("cmobs_ci_skill CMobsA CMobsA evolvedclock")
        match=wait(r"CMOBS_EVOLVED_CLOCK (\d+) ([\d.]+) ([\d.]+)",30)
        return int(match[1]),float(match[2]),float(match[3])
    def cooldown(start):
        end=time.monotonic()+40
        while time.monotonic()<end:
            if clock()[0]>=start+245: return
            time.sleep(.5)
        raise AssertionError("Shared finisher cooldown did not elapse")
    def ready_charged():
        end=time.monotonic()+4
        while time.monotonic()<end:
            _,ready,force=clock()
            if ready>=.99 and force>0: return
            time.sleep(.1)
        raise AssertionError("Charged melee attack did not become ready")
    def friendly_untouched():
        s=snapshot("friendly")
        if s["hp"]!=100 or any(s[k] for k in ("slow","combustion","chill","vulnerable")):
            raise AssertionError("Non-hostile control affected: "+str(s))
    cmd("gamerule doMobSpawning false")
    if arcane_only:
        def state(action,target):
            cmd(f"cmobs_ci_skill CMobsA {target} {action}")
            if action in ("arcanedamage","arcaneheal"):
                delta=float(wait(r"CMOBS_ARCANE_NATIVE_IMPACT_OK ([\d.]+)",30)[1])
            else:
                delta=0
                if action=="arcanefull": wait(r"CMOBS_ARCANE_FULL_HEALTH_CONTROL_OK",30)
            match=wait(r"CMOBS_ARCANE_STATE (\d+) (true|false) ([\d.]+) (\d+) (\d+)",30)
            return int(match[1]),match[2]=="true",float(match[3]),int(match[4]),int(match[5]),delta
        def after_tick(tick, delay):
            end=time.monotonic()+6
            while time.monotonic()<end:
                if clock()[0]>=tick+delay: return
                time.sleep(.05)
            raise AssertionError("Arcane tick deadline not reached")
        def exercise(healing):
            setup()
            target="CMobsB" if healing else "@e[tag=cmobs_ci_evolved_primary,limit=1]"
            if healing:
                cmd("tp CMobsB 2 -60 0")
                cmd("team add cmobs_arcane")
                cmd("team join cmobs_arcane CMobsA")
                cmd("team join cmobs_arcane CMobsB")
                cmd("attribute CMobsB minecraft:generic.max_health base set 100")
                cmd("gamerule naturalRegeneration false")
            start=release("evolvedarcane")
            after_tick(start,18)
            if healing:
                full=state("arcanefull",target)
                if full[0]!=0 or full[1]: raise AssertionError("Full-health control changed charge")
                cmd("cmobs_ci_skill CMobsA CMobsB arcaneinjure")
                wait(r"CMOBS_ARCANE_INJURED_OK",30)
            for n in range(1,5):
                s=state("arcaneheal" if healing else "arcanedamage",target)
                expected=n if n<4 else 0
                if s[0]!=expected or s[1]!=(n==4):
                    raise AssertionError("Arcane charge/echo schedule mismatch: "+str(s))
                if n<4:
                    after_tick(s[4],20)
            after_tick(s[4],2)
            result=state("arcanestate",target)
            extra=result[2]-s[2] if healing else s[2]-result[2]
            if not 0<extra<s[5] or result[0]!=0 or result[1] or result[3]!=s[3]:
                raise AssertionError("Arcane echo missing, not reduced or recursive: "+str((s,result,extra)))
            print("CMOBS_ARCANE_"+("HEAL" if healing else "DAMAGE")+"_ECHO_OK",s[5],extra,result[3],flush=True)
            if not healing:
                friendly_untouched_arcane=snapshot("friendly")
                if friendly_untouched_arcane["hp"]!=100: raise AssertionError("Arcane damaged friendly control")
            return start
        start=exercise(False)
        cooldown(start)
        exercise(True)
        cmd("kill @e[tag=cmobs_ci_evolved]")
        return
    if advanced_only:
        setup()
        # Face the marked mob; use the already verified sword release.
        cmd("tp CMobsA 2 -60 0 90 0")
        start=release("evolvedhunt")
        end=time.monotonic()+5
        while time.monotonic()<end:
            if clock()[0]>=start+20: break
            time.sleep(.1)
        else: raise AssertionError("Hunt release did not advance")
        for expected in range(1,5):
            invoke("huntshot")
            match=wait(r"CMOBS_HUNT_SHOT_OK (\d+) ([\d.]+) (\d+)",30)
            if int(match[1])!=expected: raise AssertionError("Hunt stack count "+str(match.groups()))
            tick=int(match[3])
            end=time.monotonic()+4
            while time.monotonic()<end:
                if clock()[0]>=tick+12: break
                time.sleep(.05)
            else: raise AssertionError("Arrow damage cooldown did not advance")
        invoke("huntmiss")
        wait(r"CMOBS_HUNT_MISS_ONCE_OK 4 2",30)
        invoke("huntkill")
        wait(r"CMOBS_HUNT_TRANSFER_OK 1",30)
        cooldown(start)
        setup()
        start=release("evolvedblur")
        end=time.monotonic()+5
        while time.monotonic()<end:
            if clock()[0]>=start+20: break
            time.sleep(.1)
        else: raise AssertionError("Blur release did not advance")
        invoke("blurdodge")
        wait(r"CMOBS_BLUR_DODGE_OK",30)
        cooldown(start)
        setup()
        invoke("combustionimpact")
        wait(r"CMOBS_COMBUSTION_ACTUAL_IMPACT_OK",30)
        friendly_untouched()
        cmd("kill @e[tag=cmobs_ci_evolved]")
        return
    if not remaining_only:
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
    if not remaining_only:
        setup()
        start=release("evolvedfrost")
        s=wait_state(lambda s:s["hp"]<100 and s["vulnerable"] and not s["chill"])
        neighbor=wait_state(lambda s:s["chill"],"nearby")
        if neighbor["hp"]!=100: raise AssertionError("Avalanche recursively shattered same cast")
        friendly_untouched()
        print("CMOBS_AVALANCHE_ACTUAL_PROPAGATION_OK",s,neighbor,flush=True)
        cooldown(start)
    setup()
    start=release("evolveddiamond")
    # Observe the delayed release before the defensive hit.
    end=time.monotonic()+5
    while time.monotonic()<end:
        if clock()[0]>=start+20: break
        time.sleep(.1)
    else: raise AssertionError("Finisher release tick did not advance")
    invoke("evolveddefend","nearby")
    wait(r"CMOBS_JUGGERNAUT_DEFENCE_OK",30)
    ready_charged()
    invoke("evolvedreject")
    wait(r"CMOBS_JUGGERNAUT_REJECT_OK",30)
    ready_charged()
    invoke("evolvedattack")
    wait(r"CMOBS_JUGGERNAUT_PRIMARY_OK",30)
    if clock()[2]!=0: raise AssertionError("Accepted melee retained stored force")
    friendly_untouched()
    print("CMOBS_JUGGERNAUT_REAL_PIPELINE_OK",flush=True)
    cooldown(start)
    setup()
    # Keep one nearby target out of the initial release; summon its replacement
    # only after the real release to distinguish Wildgrowth from base Bloom.
    cmd("kill @e[tag=cmobs_ci_evolved_nearby]")
    start=release("evolvedgrowth")
    end=time.monotonic()+5
    while time.monotonic()<end:
        tick,ready,_=clock()
        if tick>=start+20 and ready>=.99: break
        time.sleep(.1)
    else: raise AssertionError("Growth finisher did not become ready")
    summon("nearby",-3,2)
    invoke("evolvedgrowthhit")
    wait(r"CMOBS_WILDGROWTH_STAMPEDE_OK",30)
    cmd("kill @e[tag=cmobs_ci_evolved]")
