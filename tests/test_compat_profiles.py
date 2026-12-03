import hashlib
import json
import sys
import tempfile
import unittest
import zipfile
from pathlib import Path
from unittest.mock import patch
sys.path.insert(0,str(Path(__file__).resolve().parents[1]/"tools"))
import compat_profiles as cp

def jar(root,name,**meta):
    p=root/(name+".jar")
    with zipfile.ZipFile(p,"w") as z:
        z.writestr("fabric.mod.json",json.dumps({"id":name,"version":"1","environment":"*",**meta}))
    return p
def metadata(p):
    with zipfile.ZipFile(p) as z:
        return json.loads(z.read("fabric.mod.json"))
def sha(p):
    return hashlib.sha256(p.read_bytes()).hexdigest()
def ids(p):
    m=metadata(p)
    return {m["id"],*m.get("provides",[])}

class Profiles(unittest.TestCase):
    def test_strict_closure_and_verified_export(self):
        with tempfile.TemporaryDirectory() as d:
            root=Path(d)
            a=jar(root,"ai_root",depends={"dep":"*"})
            b=jar(root,"dep")
            unwanted=jar(root,"unrelated")
            old=jar(root,"cmobs")
            candidates=[(p,metadata(p)) for p in [a,b,unwanted,old]]
            with patch.dict(cp.PROFILES,{"ai":frozenset({"ai_root"})}):
                report=cp.stage("ai",candidates,{"minecraft"},root/"profile-jars",metadata,sha,ids)
                self.assertEqual({x["id"] for x in report["mods"]},{"ai_root","dep"})
                (root/"profile-manifest.json").write_text(json.dumps(report))
                self.assertEqual(len(cp.load_export(root,"ai",sha,metadata)),2)
                (root/"profile-jars"/"dep.jar").write_bytes(b"changed")
                with self.assertRaisesRegex(RuntimeError,"hash/id mismatch"):
                    cp.load_export(root,"ai",sha,metadata)
    def test_missing_and_ambiguous_fail_closed(self):
        with tempfile.TemporaryDirectory() as d:
            root=Path(d)
            with patch.dict(cp.PROFILES,{"ai":frozenset({"ai_root"})}):
                with self.assertRaisesRegex(RuntimeError,"missing installed provider"):
                    cp.stage("ai",[],set(),root/"profile-jars",metadata,sha,ids)
                a=jar(root,"ai_root")
                (root/"other").mkdir()
                b=jar(root/"other","ai_root",version="2")
                with self.assertRaisesRegex(RuntimeError,"ambiguous installed provider"):
                    cp.stage("ai",[(a,metadata(a)),(b,metadata(b))],set(),root/"profile-jars",metadata,sha,ids)
    def test_optional_visual_root_and_required_dependency(self):
        with tempfile.TemporaryDirectory() as d:
            root=Path(d)
            core=jar(root,"combat_root")
            visual=jar(root,"mobhealthbar",environment="client",depends={"visual_dep":"*"})
            dependency=jar(root,"visual_dep")
            records=lambda paths: [(p,metadata(p)) for p in paths]
            with patch.dict(cp.PROFILES,{"combat":frozenset({"combat_root"})}):
                report=cp.stage("combat",records([core]),set(),root/"profile-jars",metadata,sha,ids)
                self.assertEqual(report["optional_missing"],["mobhealthbar"])
                self.assertEqual(report["optional_present"],[])
                (root/"profile-manifest.json").write_text(json.dumps(report))
                self.assertEqual(len(cp.load_export(root,"combat",sha,metadata)),1)
                with self.assertRaisesRegex(RuntimeError,"missing installed provider visual_dep"):
                    cp.stage("combat",records([core,visual]),set(),root/"profile-jars",metadata,sha,ids)
                report=cp.stage("combat",records([core,visual,dependency]),set(),root/"profile-jars",metadata,sha,ids)
                self.assertEqual(report["optional_present"],["mobhealthbar"])
                self.assertEqual(report["optional_missing"],[])
                (root/"profile-manifest.json").write_text(json.dumps(report))
                self.assertEqual(len(cp.load_export(root,"combat",sha,metadata)),3)
                report["optional_present"]=[]
                (root/"profile-manifest.json").write_text(json.dumps(report))
                with self.assertRaisesRegex(RuntimeError,"optional roots"):
                    cp.load_export(root,"combat",sha,metadata)
    def test_scope(self):
        self.assertTrue({"mob-ai-tweaks","immersive_optimization","mobtimizations","servercore"}<=cp.AI)
        self.assertTrue({"archers","rogues","mcdw","ftbteams","extraspellattributes"}<=cp.COMBAT)
        self.assertFalse({"iceandfire","soulsweapons","bosses_of_mass_destruction","automodpack"} & cp.COMBAT)
