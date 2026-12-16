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
                self.assertEqual(report["optional_missing"],["indium","mobhealthbar"])
                self.assertEqual(report["optional_present"],[])
                (root/"profile-manifest.json").write_text(json.dumps(report))
                self.assertEqual(len(cp.load_export(root,"combat",sha,metadata)),1)
                with self.assertRaisesRegex(RuntimeError,"missing installed provider visual_dep"):
                    cp.stage("combat",records([core,visual]),set(),root/"profile-jars",metadata,sha,ids)
                report=cp.stage("combat",records([core,visual,dependency]),set(),root/"profile-jars",metadata,sha,ids)
                self.assertEqual(report["optional_present"],["mobhealthbar"])
                self.assertEqual(report["optional_missing"],["indium"])
                (root/"profile-manifest.json").write_text(json.dumps(report))
                self.assertEqual(len(cp.load_export(root,"combat",sha,metadata)),3)
                report["optional_present"]=[]
                (root/"profile-manifest.json").write_text(json.dumps(report))
                with self.assertRaisesRegex(RuntimeError,"optional roots"):
                    cp.load_export(root,"combat",sha,metadata)
    def test_explicit_root_not_hidden_by_nested_id_or_alias(self):
        with tempfile.TemporaryDirectory() as d:
            root=Path(d)
            bundle=jar(root,"a_bundle",provides=["shield_api"])
            shield=jar(root,"shield_api",depends={"shield_dep":"*"})
            dependency=jar(root,"shield_dep")
            records=lambda paths: [(p,metadata(p)) for p in paths]
            with patch.dict(cp.PROFILES,{"combat":frozenset({"a_bundle","shield_api"})}):
                report=cp.stage("combat",records([bundle,shield,dependency]),set(),root/"profile-jars",metadata,sha,ids)
                self.assertEqual({x["id"] for x in report["mods"]},{"a_bundle","shield_api","shield_dep"})
                (root/"profile-manifest.json").write_text(json.dumps(report))
                self.assertEqual(len(cp.load_export(root,"combat",sha,metadata)),3)
                with self.assertRaisesRegex(RuntimeError,"missing installed provider.*shield_dep"):
                    cp.stage("combat",records([bundle,shield]),set(),root/"profile-jars",metadata,sha,ids)
                with self.assertRaisesRegex(RuntimeError,"missing installed provider.*shield_api"):
                    cp.stage("combat",records([bundle,dependency]),set(),root/"profile-jars",metadata,sha,ids)
                (root/"other").mkdir()
                duplicate=jar(root/"other","shield_api",version="2")
                with self.assertRaisesRegex(RuntimeError,"ambiguous installed provider shield_api"):
                    cp.stage("combat",records([bundle,shield,duplicate,dependency]),set(),root/"profile-jars",metadata,sha,ids)
    def test_paired_combat_only_defers_known_server_chain(self):
        with tempfile.TemporaryDirectory() as d:
            root=Path(d)
            limit=jar(root,"armordamagelimit",depends={"forgeconfigscreens":"*"})
            screens=jar(root,"forgeconfigscreens",depends={"modmenu":"*"})
            menu=jar(root,"modmenu",environment="client")
            core=jar(root,"core")
            paths=[limit,screens,menu,core]
            self.assertEqual(cp.paired_combat_runtime(paths,metadata,ids),[menu,core])
            self.assertEqual(paths,[limit,screens,menu,core])
            required=jar(root,"required",depends={"armordamagelimit":"*"})
            with self.assertRaisesRegex(RuntimeError,"missing dependencies"):
                cp.paired_combat_runtime(paths+[required],metadata,ids)
            fixed=jar(root,"armordamagelimit")
            self.assertEqual(cp.paired_combat_runtime([fixed,core],metadata,ids),[fixed,core])
    def test_paired_combat_keeps_corrected_screen_dependency(self):
        with tempfile.TemporaryDirectory() as d:
            root=Path(d)
            limit=jar(root,"armordamagelimit",depends={"forgeconfigscreens":"*"})
            screens=jar(root,"forgeconfigscreens")
            core=jar(root,"core")
            self.assertEqual(cp.paired_combat_runtime([limit,screens,core],metadata,ids),
                             [limit,screens,core])
    def test_paired_combat_checks_both_sides_without_deferrals(self):
        with tempfile.TemporaryDirectory() as d:
            root=Path(d)
            limit=jar(root,"armordamagelimit")
            client=jar(root,"client_api",environment="client")
            consumer=jar(root,"consumer",depends={"client_api":"*"})
            with self.assertRaisesRegex(RuntimeError,"server missing dependencies.*client_api"):
                cp.paired_combat_runtime([limit,client,consumer],metadata,ids)
            client_only=jar(root,"client_consumer",environment="client",depends={"client_api":"*"})
            paths=[limit,client,client_only]
            self.assertEqual(cp.paired_combat_runtime(paths,metadata,ids),paths)
    def test_paired_combat_defers_only_observed_hephaestus_release(self):
        with tempfile.TemporaryDirectory() as d:
            root=Path(d)
            limit=jar(root,"armordamagelimit")
            fork=jar(root,"Hephaestus-1.20.1-3.6.4.DEV.GITBORK",id="tconstruct",
                     version="1.20.1-3.6.4.DEV.GITBORK")
            core=jar(root,"core")
            paths=[limit,fork,core]
            self.assertEqual(cp.paired_combat_runtime(paths,metadata,ids),[limit,core])
            self.assertEqual(paths,[limit,fork,core])
            required=jar(root,"required",depends={"tconstruct":"*"})
            with self.assertRaisesRegex(RuntimeError,"missing dependencies"):
                cp.paired_combat_runtime(paths+[required],metadata,ids)
            updated=jar(root,"hephaestus_updated",id="tconstruct",version="1.20.1-3.6.5")
            self.assertEqual(cp.paired_combat_runtime([limit,updated,core],metadata,ids),[limit,updated,core])
    def test_installed_fabric_api_not_hidden_by_older_bundle(self):
        with tempfile.TemporaryDirectory() as d:
            root=Path(d)
            bundle=jar(root,"a_legacy_bundle",provides=["fabric-api"])
            api=jar(root,"fabric-api",version="0.92.11+1.20.1")
            consumer=jar(root,"consumer",depends={"fabric-api":">=0.92.2+1.20.1"})
            roots=frozenset({"a_legacy_bundle","fabric-api","consumer"})
            with patch.dict(cp.PROFILES,{"ai":roots}):
                report=cp.stage("ai",[(p,metadata(p)) for p in (bundle,api,consumer)],
                                set(),root/"profile-jars",metadata,sha,ids)
                entries={x["id"]:x for x in report["mods"]}
                self.assertEqual(entries["fabric-api"]["version"],"0.92.11+1.20.1")
                self.assertEqual(entries["fabric-api"]["sha256"],sha(api))
                with self.assertRaisesRegex(RuntimeError,"missing installed provider.*fabric-api"):
                    cp.stage("ai",[(p,metadata(p)) for p in (bundle,consumer)],
                             set(),root/"profile-jars",metadata,sha,ids)
    def test_scope(self):
        self.assertIn("fabric-api",cp.AI)
        self.assertIn("fabric-api",cp.COMBAT)
        self.assertTrue({"mob-ai-tweaks","immersive_optimization","mobtimizations","servercore"}<=cp.AI)
        self.assertTrue({"archers","rogues","mcdw","ftbteams","extraspellattributes"}<=cp.COMBAT)
        self.assertFalse({"iceandfire","soulsweapons","bosses_of_mass_destruction","automodpack"} & cp.COMBAT)
