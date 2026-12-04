"""Real FTB party/rank/healing fixture shared by targeted and milestone runs."""
import re

STATE_PATTERN = r"CMOBS_FTB_STATE (true|false) (true|false) ([A-Z_]+) (true|false) ([0-9a-f-]{36})\b"

def assert_state(match, same, party, rank):
    actual = tuple(match.groups()[:4])
    expected = (same, party, rank, "false")
    if actual != expected:
        raise AssertionError(f"FTB expected {expected}, got {actual}")
    return match[5]

def run_ftb(cmd, wait_log):
    # Independently verify actual FTB API membership/rank, and
    # keep vanilla scoreboard teams out of the healing result.
    def ftb_state(same, party, rank):
        cmd("cmobs_ci_skill CMobsA CMobsB ftbstate")
        match = wait_log(STATE_PATTERN, 30)
        print("CMOBS_FTB_STATE_OBSERVED", match.groups(), flush=True)
        return assert_state(match, same, party, rank)
    def ftb_action(action, actor="CMobsA", peer="CMobsB"):
        cmd(f"cmobs_ci_skill {actor} {peer} {action}")
        wait_log(r"CMOBS_FTB_ACTION_OK "+action+" "+actor,30)
    def bloom(expected):
        cmd("cmobs_ci_skill CMobsA CMobsB bloomteam")
        wait_log(r"CMOBS_BLOOM_TEAM_"+expected+"_OK",30)
    cmd("tp CMobsB CMobsA")
    ftb_state("false","false","NONE")
    bloom("NEUTRAL")
    ftb_action("ftbcreate")
    party_id = ftb_state("false","true","NONE")
    ftb_action("ftbinvite")
    ftb_state("false","true","INVITED")
    bloom("NEUTRAL")
    ftb_action("ftbjoin","CMobsB","CMobsA")
    cmd("team leave CMobsA")
    cmd("team leave CMobsB")
    if ftb_state("true","true","MEMBER") != party_id:
        raise AssertionError("FTB joined the wrong party")
    bloom("ALLY")
    ftb_action("ftbleave","CMobsB","CMobsA")
    ftb_state("false","true","NONE")
    bloom("NEUTRAL")
    # Explicit allied rank is allowed even without membership.
    ftb_action("ftbally")
    ftb_state("false","true","ALLY")
    bloom("ALLY")
    ftb_action("ftbunally")
    ftb_state("false","true","NONE")
    bloom("NEUTRAL")
    ftb_action("ftbleave")
    ftb_state("false","false","NONE")
    bloom("NEUTRAL")
    print("CMOBS_BLOOM_FTB_INVITE_JOIN_LEAVE_OK",flush=True)
