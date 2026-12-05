import hashlib
import json
from pathlib import Path
import sys
import tempfile
import unittest
import zipfile

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "tools"))
from provider_export import write_bundle

def meta(path):
    with zipfile.ZipFile(path) as z:
        return json.loads(z.read("fabric.mod.json"))

def digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()

class ProviderExportTest(unittest.TestCase):
    def test_exact_bundle_and_fail_closed(self):
        with tempfile.TemporaryDirectory() as root:
            root = Path(root)
            def jar(mid, **extra):
                p = root / (mid + ".jar")
                with zipfile.ZipFile(p, "w") as z:
                    z.writestr("fabric.mod.json", json.dumps({"id": mid, "version": "fixture-1", **extra}))
                return p
            baseline = [jar("fabric-api"), jar("modernfix")]
            dep = jar("libz")
            cmobs = jar("cmobs", depends={"libz":"*", "fabric-api":"*"})
            runtime = [*baseline, dep, cmobs]
            out = root / "out"
            args = ("a"*40, meta, digest, lambda p: {meta(p)["id"]})
            result = write_bundle(runtime, out, *args)
            self.assertEqual({x["id"] for x in result["jars"]}, {"cmobs","libz"})
            self.assertEqual({x["id"] for x in result["baseline"]}, {"fabric-api","modernfix"})
            self.assertTrue(all(x["version"] == "fixture-1" for x in result["jars"] + result["baseline"]))
            for x in result["jars"]:
                self.assertEqual(digest(out/x["file"]), x["sha256"])
            self.assertEqual(json.loads((out/"cmobs-provider.json").read_text()), result)
            for bad in (runtime + [cmobs], runtime + [jar("automodpack")],
                        runtime + [jar("l2hostility")], runtime + [jar("visual",environment="client")],
                        baseline + [cmobs], [dep, cmobs]):
                with self.assertRaises(RuntimeError):
                    write_bundle(bad, root/"bad", *args)
            with self.assertRaises(RuntimeError):
                write_bundle(runtime, out, *args)

if __name__ == "__main__":
    unittest.main()
