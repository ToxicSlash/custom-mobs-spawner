import re
import sys
import unittest
from pathlib import Path
sys.path.insert(0,str(Path(__file__).resolve().parents[1]/"tools"))
from ftb_fixture import STATE_PATTERN, assert_state

class FtbMarkers(unittest.TestCase):
    def test_live_rank_markers_and_uuid(self):
        identifier = "12345678-1234-1234-1234-123456789abc"
        for same,party,rank in (("false","false","NONE"),("false","true","INVITED"),("true","true","MEMBER"),("false","true","ALLY")):
            line = f"[Server thread/INFO]: [STDOUT]: CMOBS_FTB_STATE {same} {party} {rank} false {identifier}"
            match = re.search(STATE_PATTERN,line)
            self.assertIsNotNone(match)
            self.assertEqual(assert_state(match,same,party,rank),identifier)
            with self.assertRaises(AssertionError):
                assert_state(match,same,party,"ENEMY")
        match = re.search(STATE_PATTERN,f"CMOBS_FTB_STATE true true MEMBER true {identifier}")
        with self.assertRaises(AssertionError):
            assert_state(match,"true","true","MEMBER")
