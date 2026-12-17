"""Run portable Java backend tests against the existing desktop implementation (JDK 21+)."""
from pathlib import Path
import os
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[2]
ANDROID = ROOT / "android"
java = str(Path(os.environ["JAVA_HOME"], "bin", "java")) if os.environ.get("JAVA_HOME") else "java"
javac = str(Path(os.environ["JAVA_HOME"], "bin", "javac")) if os.environ.get("JAVA_HOME") else "javac"
if not (ROOT / "dist/locallink.jar").is_file():
    subprocess.run([java, "tools/Build.java"], cwd=ROOT, check=True)
with tempfile.TemporaryDirectory(prefix="locallink-android-checks-") as temporary:
    sources = [str(p) for module in ("links", "text", "core", "transport") for p in (ANDROID / module / "src/main/java").rglob("*.java")]
    subprocess.run([javac, "--release", "8", "-Xlint:-options", "-encoding", "UTF-8", "-d", temporary, *sources], check=True)
    cp = os.pathsep.join([temporary, str(ROOT / "dist/locallink.jar")])
    subprocess.run([javac, "--release", "21", "-encoding", "UTF-8", "-cp", cp, "-d", temporary, str(ANDROID / "tests/MobileChecks.java")], check=True)
    subprocess.run([java, "-Djava.awt.headless=true", "-cp", cp, "locallink.mobile.transport.MobileChecks"], check=True, timeout=90)
