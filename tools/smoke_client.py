"""Production client test with explicitly staged probe JAR and bounded process tree."""
import json
import hashlib
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import time
import urllib.request
import zipfile

sys.path.insert(0, str(Path(__file__).resolve().parent))
from smoke_server import resolve, ROOT, OUT, sha
from prepare_ci import metadata

def gradle():
    temp = Path(os.environ["RUNNER_TEMP"])
    root = temp / "cmobs-production-gradle"
    binary = root / "gradle-8.12.1/bin/gradle.bat"
    if not binary.is_file():
        archive = temp / "cmobs-gradle-8.12.1.zip"
        with urllib.request.urlopen("https://services.gradle.org/distributions/gradle-8.12.1-bin.zip", timeout=120) as r, archive.open("wb") as f:
            shutil.copyfileobj(r, f)
        if sha(archive) != "8d97a97984f6cbd2b85fe4c60a743440a347544bf18818048e611f5288d46c94":
            raise RuntimeError("Production client Gradle checksum mismatch")
        with zipfile.ZipFile(archive) as z:
            z.extractall(root)
    if not binary.is_file():
        raise RuntimeError("Missing production Gradle")
    return binary

def execute(command, log, timeout):
    # Keep the parent alive until taskkill /T has terminated its own descendants.
    with log.open("w", encoding="utf-8") as output:
        proc = subprocess.Popen(command, cwd=ROOT, stdout=output, stderr=subprocess.STDOUT)
        try:
            rc = proc.wait(timeout=timeout)
            if rc:
                raise RuntimeError("Gradle process failed: " + str(rc))
        except BaseException:
            if proc.poll() is None:
                subprocess.run(["taskkill", "/PID", str(proc.pid), "/T", "/F"],
                               stdout=output, stderr=subprocess.STDOUT, timeout=30)
                proc.wait(timeout=30)
            raise

def probe_fingerprint():
    source = ROOT / "tools/production-client"
    files = list((source / "src").rglob("*"))
    files.extend(source / name for name in ("build.gradle", "settings.gradle", "gradle.properties"))
    digest = hashlib.sha256()
    for path in sorted(p for p in files if p.is_file()):
        digest.update(path.relative_to(source).as_posix().encode())
        digest.update(b"\0")
        digest.update(bytes.fromhex(sha(path)))
    return digest.hexdigest()

def build_probe():
    evidence = OUT / "probe"
    evidence.mkdir(parents=True, exist_ok=True)
    target = evidence / "cmobs-ci-production-client.jar"
    manifest = evidence / "manifest.json"
    # Invalidate only the previous fixture output, not any dependency caches.
    manifest.unlink(missing_ok=True)
    target.unlink(missing_ok=True)
    with tempfile.TemporaryDirectory(prefix="cmobs-probe-", dir=os.environ["RUNNER_TEMP"], ignore_cleanup_errors=True) as tmp:
        root = Path(tmp)
        mods, run, project = root / "mods", root / "game", root / "probe"
        mods.mkdir()
        run.mkdir()
        shutil.copytree(ROOT / "tools/production-client", project, ignore=shutil.ignore_patterns("build", ".gradle"))
        cmd = [str(gradle()), "-p", str(project), "--no-daemon", "--console=plain",
               "-PcmobsRuntimeMods=" + str(mods), "-PcmobsClientRunDir=" + str(run), "remapJar"]
        log = evidence / "build.log"
        try:
            execute(cmd, log, 420)
            probes = [p for p in (project / "build/libs").glob("*.jar")
                      if not p.name.endswith(("-dev.jar", "-sources.jar")) and metadata(p).get("id") == "cmobs_ci_client_probe"]
            if len(probes) != 1:
                raise RuntimeError("Expected exactly one remapped probe JAR: " + str(probes))
            shutil.copy2(probes[0], target)
            manifest.write_text(json.dumps({"source": probe_fingerprint(), "sha256": sha(target)}), encoding="utf-8")
            print("CMOBS_PROBE_BUILT", target.name, sha(target), flush=True)
        finally:
            if log.is_file():
                print(log.read_text(encoding="utf-8", errors="replace")[-16000:], flush=True)

def verified_probe():
    evidence = OUT / "probe"
    target = evidence / "cmobs-ci-production-client.jar"
    manifest = json.loads((evidence / "manifest.json").read_text(encoding="utf-8"))
    if (manifest["source"] != probe_fingerprint() or not target.is_file()
            or sha(target) != manifest["sha256"] or metadata(target).get("id") != "cmobs_ci_client_probe"):
        raise RuntimeError("Shared production probe does not match source/hash/id")
    print("CMOBS_PROBE_REUSED", target.name, manifest["sha256"], flush=True)
    return target

def main():
    evidence = OUT / "client"
    evidence.mkdir(parents=True, exist_ok=True)
    chosen = resolve(extra=("bettercombat", "amethyst_imbuement"), client=True)
    (evidence / "runtime.json").write_text(json.dumps({p.name: sha(p) for p in chosen}, indent=2))
    with tempfile.TemporaryDirectory(prefix="cmobs-client-", dir=os.environ["RUNNER_TEMP"], ignore_cleanup_errors=True) as tmp:
        root = Path(tmp)
        mods, run = root / "mods", root / "game"
        mods.mkdir()
        run.mkdir()
        # Skip vanilla first-run accessibility onboarding, not the title screen.
        (run / "options.txt").write_text("version:3465\nonboardAccessibility:false\npauseOnLostFocus:false\n", encoding="utf-8")
        for jar in chosen:
            shutil.copy2(jar, mods / jar.name)
        project = root / "probe"
        shutil.copytree(ROOT / "tools/production-client", project, ignore=shutil.ignore_patterns("build", ".gradle"))
        binary = gradle()
        cmd = [str(binary), "-p", str(project), "--no-daemon", "--console=plain",
               "-PcmobsRuntimeMods=" + str(mods), "-PcmobsClientRunDir=" + str(run)]
        try:
            probe = verified_probe()
            shutil.copy2(probe, mods / probe.name)
            print("CMOBS_CLIENT_PROBE_STAGED", probe.name, sha(probe))
            execute(cmd + ["runCmobsClient"], evidence / "gradle-client.log", 240)
            if not (run / "cmobs-title-ready.txt").is_file() or not (run / "cmobs-title.png").is_file():
                raise RuntimeError("Client exited without actual title screen evidence")
            if not (run / "cmobs-title-ready.txt").read_text().startswith("CMOBS_CLIENT_TITLE_OK "):
                raise RuntimeError("Invalid title probe marker")
            print((run / "cmobs-title-ready.txt").read_text())
        finally:
            for path in ("cmobs-title-ready.txt", "cmobs-title.png", "logs/latest.log"):
                src = run / path
                if src.is_file():
                    shutil.copy2(src, evidence / src.name)
            if (run / "crash-reports").is_dir():
                shutil.copytree(run / "crash-reports", evidence / "crash-reports", dirs_exist_ok=True)
            for name in ("gradle-client.log", "latest.log"):
                log = evidence / name
                if log.is_file():
                    value = log.read_text(encoding="utf-8", errors="replace")
                    print(name, value[:7000], "\n--- tail ---\n", value[-12000:])

if __name__ == "__main__":
    if "--build-probe" in sys.argv:
        build_probe()
    else:
        main()
