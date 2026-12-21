"""从干净的临时目录编译模块和 tests/dev，运行桌面 JVM 检查，不构建 APK。"""
import hashlib
import os
from pathlib import Path
import re
import subprocess
import tempfile
import urllib.request
import zipfile


ROOT = Path(__file__).resolve().parents[1]
SDK = Path(os.environ.get("ANDROID_HOME", ROOT.parent / "analysis/tools/android-sdk"))
ANDROID = SDK / "platforms/android-34"
GRADLE = Path.home() / ".gradle"
MAVEN = "https://repo.maven.apache.org/maven2/"
DEPS = {
    "dexkit.aar": ("org/luckypray/dexkit/2.3.1/dexkit-2.3.1.aar",
                   "da4448017a2a66dd299da2a300db05987e253aa6e865ad7a7879a7a48906b373"),
    "flatbuffers.jar": ("com/google/flatbuffers/flatbuffers-java/23.5.26/flatbuffers-java-23.5.26.jar",
                        "8d10cac2ea9878896077ba437d76fdb1b9a07f55a863c560bb8a024b04103f8b"),
    "service.aar": ("io/github/libxposed/service/102.0.0/service-102.0.0.aar",
                    "a665e4af4638924047f5d5cb610553e15bc2c0ea2ce64a27afb6dee257ff014c"),
    "interface.aar": ("io/github/libxposed/interface/102.0.0/interface-102.0.0.aar",
                      "4e0b76d6050be1d3dc0d35525180ad7d9b60a47fd8d8fe1d18c2bdc840be9ddb"),
    "json.jar": ("org/json/json/20180813/json-20180813.jar",
                 "518080049ba83181914419d11a25d9bc9833a2d729b6a6e7469fa52851356da8"),
}


def dependency(tmp, name):
    url, expected = DEPS[name]
    src = ROOT / "build/music-deps" / name
    if name == "json.jar":
        cache = GRADLE / "caches/modules-2/files-2.1/org.json/json/20180813"
        src = next(cache.glob("*/json-20180813.jar"), src)
    if not src.is_file():
        src = tmp / name
        print("Downloading", url, flush=True)
        with urllib.request.urlopen(MAVEN + url, timeout=45) as response:
            src.write_bytes(response.read())
    if hashlib.sha256(src.read_bytes()).hexdigest() != expected:
        raise ValueError("SHA-256 mismatch: " + str(src))
    if name.endswith(".jar"):
        return src
    jar = tmp / (src.stem + ".jar")
    with zipfile.ZipFile(src) as archive:
        jar.write_bytes(archive.read("classes.jar"))
    return jar


def classpath(*entries):
    return os.pathsep.join(map(str, entries))


def run_tests(tmp):
    kotlin = os.environ.get("KOTLIN_LIB")
    if not kotlin:
        compiler = next((GRADLE / "wrapper/dists").rglob("kotlin-compiler-embeddable-1.9.23.jar"), None)
        if not compiler:
            raise RuntimeError("Set KOTLIN_LIB to the Gradle 8.9 lib directory")
        kotlin = compiler.parent
    stdlib = Path(kotlin) / "kotlin-stdlib-1.9.23.jar"
    dexkit, flatbuffers, service, interface, json = [dependency(tmp, name) for name in DEPS]
    android = ANDROID / "android.jar"
    stub, gen, obj, tests = (tmp / name for name in ("stub", "aidl", "obj", "tests"))
    for path in (stub, gen, obj, tests):
        path.mkdir()
    cp = classpath(stub, obj, stdlib, dexkit, flatbuffers, service, interface)

    def compile_java(folder, dest, *args):
        files = sorted(folder.rglob("*.java"))
        sources = tmp / "sources.txt"
        sources.write_text("".join('"' + f.as_posix() + '"\n' for f in files), encoding="utf-8")
        print(folder.name, "Java files =", len(files), flush=True)
        subprocess.run(["javac", "-J-Dfile.encoding=UTF-8", "-encoding", "UTF-8", "-source", "8",
                        "-target", "8", "-nowarn", "-d", dest, *args, "@" + str(sources)], check=True)
        return files

    compile_java(ROOT / "apistub", stub, "-bootclasspath", android)
    aidl = ROOT / "camera/aidl"
    for file in sorted(aidl.rglob("*.aidl")):
        subprocess.run([SDK / "build-tools/36.0.0/aidl", "-p" + str(ANDROID / "framework.aidl"),
                        "-I" + str(aidl), "-o" + str(gen), file], check=True)
    compile_java(gen, obj, "-bootclasspath", android)
    subprocess.run(["java", "-cp", str(Path(kotlin) / "*"), "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler",
                    "-no-stdlib", "-no-reflect", "-jvm-target", "11", "-classpath",
                    classpath(android, stub, obj, stdlib, dexkit, flatbuffers), "-d", obj,
                    *sorted((ROOT / "camera/src").rglob("*.kt"))], check=True)
    compile_java(ROOT / "src", obj, "-bootclasspath", android, "-classpath", cp)
    runtime = classpath(tests, cp, json, android)
    files = compile_java(ROOT / "tests/dev", tests, "-classpath", runtime)
    total = 0
    for file in files:
        if file.name.endswith("Test.java"):
            name = ".".join(file.relative_to(ROOT / "tests").with_suffix("").parts)
            result = subprocess.check_output(["java", "-Dfile.encoding=UTF-8", "-cp", runtime, name], encoding="utf-8")
            print(result.strip(), flush=True)
            total += int(re.search(r"(?:checks=|: )(\d+)", result)[1])
    print("Total checks =", total)


if __name__ == "__main__":
    with tempfile.TemporaryDirectory(prefix="ohb-jvm-") as directory:
        run_tests(Path(directory))
