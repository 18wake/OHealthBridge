"""Offline evidence for the Seedling startup sequence. Never loads plugin code."""
import argparse
import hashlib
import io
import json
from pathlib import Path
import re
import subprocess
import tempfile
import zipfile


def check_methods(apk, dexdump, plugin=False):
    expected = {
        "SeedlingSdk.doInit": ["PluginManager;.init:"],
        "PluginManager.init": ["SeedlingSdkPluginFileUtils;.initPluginFiles:",
                               "throw exception during init plugin files"],
        "PluginManager.doInit": ["getPathLocalConfig", "initPluginClassLoader:", "doInitSdk:"],
        "PluginManager.doInitSdk": ["invokeExchangeVersion:", "isPluginSupportFeature", "handleInitAsync:"],
        "PluginManager.loadInitManager": ["gainPluginClassLoader:", "SeedlingSdkInternal",
                                          "ClassLoader;.loadClass:", '"INSTANCE"', "IInitManager"],
        "PluginManager.invokeInitSdk": ["loadInitManager:", "IInitManager;.initSdk:"],
        "PluginManager$InstallMonitor.onSdkInternalInited": ["isSuccess", "Object;.notify:"],
        "SeedlingSdkPluginFileUtils.initPluginFiles": [
            '"com.oplus.pantanal.ums"', "Context;.createPackageContext:",
            "SeedlingSdkPluginFileUtils;.initSeedlingSdkPluginFiles:"],
        "SeedlingSdkPluginFileUtils.initSeedlingSdkPluginFiles": [
            "getPATH_REMOTE_CONFIG", "AssetManager;.open:", "getPathLocalConfig"],
    }
    if plugin:
        expected = {
            "SeedlingSdkInternalHelp.initSdk": ["initInternalModules:", "initExternalModules:"],
            "SeedlingSdkInternalHelp.initExternalModules": ["initStaticSdk:", "initSeedlingEngine:"],
            "SeedlingSdkInternalHelp.initSeedlingEngine": ['"sEngineType"', "initULEEnvironment:"],
            "SeedlingSdkInternal.initULEEnvironment": ["Lt6/c;.b:", "Lv6/l6;.i:"],
            "v6.l6.<clinit>": ["filled-new-array/range", "Lv6/l6;.c:"],
            "v6.l6.i": ["initULELiteEnvironment", "Lv6/q4;.w:", "Lv6/q4;.u:",
                        "Lv6/e6;.<init>", "Lf8/i6;.h:"],
            "v6.q4.w": ["setUMSDebuggable", "com.oplus.pantanal.ums",
                        "PackageManager;.getPackageInfo:", "error message = "],
            "v6.q4.u": ["log_switch_type", "registerContentObserver:"],
            "v6.e6.run": ["Lv6/l6;.g:"],
            "v6.l6.g": ["Lv6/l6;.j:"],
            "v6.l6.j": ["com.android.systemui", "Lv6/l6;.o:"],
            "v6.l6.m": ["Class;.forName:", "preloadClass exception:"],
            "v6.l6.o": ["0027: invoke-interface", "if-eqz v5, 0040", "Lv6/l6;.m:",
                        "if-eqz v5, 0027", "goto 0027", "Boolean;.TRUE:", "Function1;.invoke:"],
            "v6.a2.G2": ["Lv6/a2;.H0:"],
            "v6.a2.H0": ["createViewAndUpdateInitData#createView#", "Lv6/tb;.R1:",
                         "createView got a exception:"],
            "SeedlingSdkInternalHelp.replySdkInternalInitedResultIfNeed": [
                "InstallMonitorCallback;.onSdkInternalInited:"],
            "t8.b.<clinit>": ["ums.decision/services", "ums.decision/decision_all_data"],
            "t8.b.e": ["IUserContext;.acquireUnstableContentProviderClient:",
                       "ContentResolver;.acquireUnstableContentProviderClient:",
                       "ContentProviderClient;.query:", "client or cursor is null"],
            "BindClientHelper.bindUmsClient": ["com.oplus.pantanal.ums", "CardComponentService",
                                              "Context;.bindService:"],
        }
    found = set()
    handlers = {
        "v6.q4.w": (b"0x000b - 0x0030", b"PackageManager$NameNotFoundException; -> 0x0033"),
        "v6.l6.m": (b"0x0006 - 0x0009", b"Ljava/lang/Exception; -> 0x0018"),
    } if plugin else {}
    signatures = set()
    definitions = set()
    preload = []
    for name in apk.namelist():
        if not re.fullmatch(r"classes[0-9]*\.dex", name):
            continue
        data = apk.read(name)
        if not plugin and b"SeedlingSdkPluginFileUtils" not in data:
            continue
        with tempfile.TemporaryDirectory() as tmp:
            dex = Path(tmp) / name
            dex.write_bytes(data)
            with subprocess.Popen([dexdump, "-d", str(dex)], stdout=subprocess.PIPE) as p:
                method = member = None
                in_interface = False
                for line in p.stdout:
                    if b"Class descriptor" in line:
                        definitions.add(line.split(b"'")[1][1:-1].replace(b"/", b"."))
                        in_interface = b"'Lcom/oplus/seedling/sdk/manager/IInitManager;'" in line
                        member = method = None
                    if in_interface and b"'" in line:
                        if line.strip().startswith(b"name "):
                            member = line.split(b"'")[1]
                        elif member and line.strip().startswith(b"type "):
                            desc = line.split(b"'")[1]
                            if desc.startswith(b"(") and member != b"<clinit>":
                                signatures.add((member, desc))
                            member = None
                    if b"|[" in line:
                        header = line.split(b"] ", 1)[-1].split(b":", 1)[0].decode(errors="replace")
                        method = header if header in expected else ".".join(header.split(".")[-2:])
                        offsets = []
                        in_range = False
                    elif method in handlers and b"|" not in line:
                        region, handler = handlers[method]
                        if region in line:
                            in_range = True
                        elif in_range and handler in line:
                            del handlers[method]
                    elif method in expected and method not in found and b"|" in line:
                        if method == "v6.l6.<clinit>":
                            item = re.search(rb'const-class v\d+, L([^;]+);|const-string v\d+, "([^"]+)"', line)
                            if item:
                                preload.append((item[1] or item[2]).replace(b"/", b"."))
                        if expected[method][len(offsets)].encode() in line:
                            offsets.append(line.split(b"|", 1)[1].split(b":")[0].decode())
                            if len(offsets) == len(expected[method]):
                                print(name, method, offsets)
                                found.add(method)
                if p.wait():
                    raise RuntimeError("dexdump failed")
    if handlers:
        raise ValueError("Unverified handlers: " + str(list(handlers)))
    if found != set(expected):
        raise ValueError("Unverified method patterns: " + str(set(expected) - found))
    if not signatures:
        raise ValueError("Missing IInitManager descriptors")
    if plugin:
        if len(preload) != 121:
            raise ValueError(f"Unexpected Lite preload count: {len(preload)}")
        missing = set(preload) - definitions
        print("Lite preload entries / distinct / absent in plugin:", len(preload), len(set(preload)), len(missing))
        for item in sorted(missing):
            print("Absent:", item.decode())
    return signatures, set(preload) - definitions


def check_assets(ums):
    prefix = "assets/seedlingsdk_plugin/"
    config = json.loads(ums.read(prefix + "config.json"))
    plugins = {}
    for flavor in ("lite", "standard"):
        data = ums.read(prefix + flavor + "/SeedlingSdk.apk")
        digest = hashlib.sha256(data).hexdigest()
        if digest != config["hash" + flavor.title()]["hash"].lower():
            raise ValueError(flavor + " digest mismatch")
        print(flavor, len(data), digest)
        plugins[digest] = data
    print("Standard SO bytes:", ums.getinfo(prefix + "standard/lib_so/libuleflutter.so").file_size)
    return plugins.values()


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("health")
    parser.add_argument("handoff")
    parser.add_argument("--dexdump", default="dexdump")
    args = parser.parse_args()
    with zipfile.ZipFile(args.health) as health:
        print("Host plugin assets:", [n for n in health.namelist()
                                      if n.startswith("assets/seedlingsdk_plugin/")])
        host, _ = check_methods(health, args.dexdump)
    with zipfile.ZipFile(args.handoff) as bundle:
        entry, = [n for n in bundle.namelist() if n.endswith("/apk/UMS真身-完整框架.apk")]
        with zipfile.ZipFile(io.BytesIO(bundle.read(entry))) as ums:
            for plugin in check_assets(ums):
                with zipfile.ZipFile(io.BytesIO(plugin)) as engine:
                    methods, missing = check_methods(engine, args.dexdump, plugin=True)
                    with zipfile.ZipFile(args.health) as source:
                        for name in source.namelist():
                            if re.fullmatch(r"classes[0-9]*\.dex", name):
                                data = source.read(name)
                                missing = {c for c in missing if b"L" + c.replace(b".", b"/") + b";" not in data}
                    print("Also absent as host DEX descriptors:", len(missing))
                    if host != methods:
                        raise ValueError("IInitManager signature difference: " + repr(host ^ methods))
                    print("IInitManager signatures matched:", len(host))
