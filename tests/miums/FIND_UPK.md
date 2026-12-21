# OPPO Pantanal／Seedling UPK 查找指南

以百度地图（`com.baidu.BaiduMap`）为例。本文适用于寻找自己设备上的业务 UPK，包括已经被 OPPO 场景服务或 UMS 下载到手机的模板。

## 先了解 UPK 在哪里

UPK 是 OPPO Pantanal／Seedling 使用的业务模板包，本质是 ZIP。出现以下两种情况时，百度地图 APK 本体里通常找不到业务 UPK：

- 业务模板由 UMS 根据账号、机型、地区、灰度和卡片场景从云端下发。
- 模板下载后保存在 UMS 或 OPPO 健康的私有目录，只有用户实际触发过对应卡片场景时才可能落到“已下载缓存”。

因此优先顺序是：

1. 手机运行缓存和 UMS 数据库，最可能拿到正在生效的完整版本。
2. UMS APK 里的内置模板，适合查找系统自带业务，不保证包含百度地图。
3. OPPO 健康 APK 或解包缓存，可能只有内部卡片或已经解开的文件。
4. 运行时 Provider、日志或 Hook，用于取得准确的 `serviceId`、`versionCode` 和下载地址。

## 百度地图的识别线索

以下标识用于搜索，实际结果仍以设备上的决策和 `config.json` 为准。

| 线索 | 值 |
| --- | --- |
| 百度地图包名 | `com.baidu.BaiduMap` |
| 健康 6.11.10 中常见的百度地图服务号 | `536879239` |
| 交通类处理器的候选服务号 | `536879239`、`536879317`，其中 `536879317` 在高德导航中也有使用，不能只凭这个号码断定属于百度 |
| 常见数据来源字段 | `dataSourcePkgName = com.baidu.BaiduMap` 或 `dataSourcePkg = com.baidu.BaiduMap` |
| 可能的文件名 | `*baidu*`、`*map*`、带哈希的文件名，或没有含义的随机名称 |

百度地图可能同时有导航、步行、骑行、公交、地铁、实时公交或打车等多个服务号。文件名和 `identifier.id` 不一定含“百度”二字，推荐同时搜索：

- `536879239`
- `com.baidu.BaiduMap`
- `baidu`
- `pantanal.intent.prompt.*` 一类的动作名
- 页面中的 `public-transit`、`navigation`、`realtime-vehicle`、`traffic` 等关键词

如果手机日志里没有明确出现百度地图的 `serviceId`，优先从 UMS 决策、`download_info` 或业务页面内容反推，不要假定一个号码覆盖全部场景。

## 方法一：直接检查手机上的 UMS 和健康私有目录

这一步需要手机已 root，或设备镜像、备份等可读取应用私有目录的授权环境。只在自己的设备或已获明确授权的设备上操作。

### 1. 查看安装包和拆分 APK

```bash
adb shell pm path com.oplus.pantanal.ums
adb shell pm path com.heytap.health
```

如果 `pm path` 返回多个 `package:` 路径，全部拉取。UMS 的资产通常在 `base.apk`，但不同版本的拆分方式可能变化。

```bash
mkdir -p ums_apk
adb shell pm path com.oplus.pantanal.ums | tr -d '\r' | sed 's/^package://' | while read -r p; do
  adb pull "$p" "ums_apk/$(basename "$p")"
done
```

直接用 `unzip -l ums_apk/base.apk | grep -i upk` 只能查到带 `.upk` 名称的内置资产，云端下载的百度模板不保证在 APK 中。

### 2. 搜索 UMS 缓存

进入 root shell 后查看常见目录：

```bash
adb shell
su
```

```sh
find /data/user/0/com.oplus.pantanal.ums \
     /data/user_de/0/com.oplus.pantanal.ums \
     -type f 2>/dev/null | grep -Ei 'baidu|map|536879239|upk' | head -200

find /data/user/0/com.oplus.pantanal.ums \
     /data/user_de/0/com.oplus.pantanal.ums \
     -type f -size +1k 2>/dev/null | head -200

grep -RIl -E '536879239|com\.baidu\.BaiduMap' \
     /data/user/0/com.oplus.pantanal.ums/files \
     /data/user_de/0/com.oplus.pantanal.ums/files 2>/dev/null
```

当前资料中见过的 UMS 缓存位置包括：

- `/data/user/0/com.oplus.pantanal.ums/files/store/<hashServiceId>/`
- `/data/user_de/0/com.oplus.pantanal.ums/files/`
- `/data/user/0/com.oplus.pantanal.ums/databases/ums_local_repository_*.db`
- `/data/user/0/com.oplus.pantanal.ums/shared_prefs/`

`<hashServiceId>` 不一定是 `serviceId` 的直接 SHA-256，常需要用数据库里的 `hashServiceId` 字段或日志中的下载路径定位。目录名也可能是随机值，因此先搜内容再按文件名筛。

### 3. 查看 UMS 数据库记录

先列出版本实际的数据库文件名，把主库复制到可读目录再查询，避免直接修改原文件。若同目录还有 `-wal`、`-shm`，一并复制，否则可能漏掉最新写入：

```sh
ls -l /data/user/0/com.oplus.pantanal.ums/databases/
cp /data/user/0/com.oplus.pantanal.ums/databases/ums_local_repository_14.db* \
   /data/local/tmp/
exit
```

```bash
adb pull /data/local/tmp/ums_local_repository_14.db
sqlite3 ums_local_repository_14.db '.tables'
sqlite3 ums_local_repository_14.db '.schema download_info'
sqlite3 ums_local_repository_14.db '.schema repo_info'
```

不同版本的表名和列名可能变化。常见做法是：

1. 在 `download_info` 或同义表中找 `serviceId`、`versionCode`、`file`、`hashServiceId`、`path`。
2. 用 `serviceId` 或 `file LIKE '%baidu%'` 缩小范围。
3. 根据 `path` 或 `hashServiceId` 到 `files/store/` 找原始下载文件。
4. 如果只找到解包目录，按本文后面的方法重新封装成 ZIP。

### 4. 搜索健康侧的 UPK 缓存

健康下载业务模板后，经常会把 ZIP 解到自己的私有目录。当前已知形态为：

```text
/data/user/0/com.heytap.health/files/upk/<hash>/<versionCode>/
```

目录内通常直接包含 `config.json`、`pages/index.json` 和 `assets/`。哈希目录不能仅靠猜，直接按内容查找：

```sh
find /data/user/0/com.heytap.health/files/upk \
     -name config.json -exec grep -Il '536879239' {} + 2>/dev/null

find /data/user/0/com.heytap.health/files/upk \
     -name config.json -exec grep -lE 'com\.baidu\.BaiduMap|baidu' {} + 2>/dev/null

find /data/user/0/com.heytap.health/files/upk \
     -name index.json -path '*/pages/*' -print 2>/dev/null | head -100
```

找到目录后先看 `config.json` 的 `identifier`。如果目录内容完整，可以把它当作解包后的 UPK 使用；需要单文件时再重新压缩：

```python
from pathlib import Path
import zipfile

src = Path(r"/path/to/unpacked_upk")
dst = Path(r"/path/to/baidu_536879239.upk")
with zipfile.ZipFile(dst, "w", zipfile.ZIP_DEFLATED) as z:
    for p in sorted(src.rglob("*")):
        if p.is_file():
            z.write(p, p.relative_to(src).as_posix())
print(dst, dst.stat().st_size)
```

压缩时务必让 `config.json` 和 `pages/` 位于 ZIP 根目录，不要多包一层 `unpacked_upk/`。

## 方法二：从日志和 Provider 确认准确的下载信息

先清理日志，再在手机上打开百度地图并触发目标卡片场景，例如导航、公交查询或实时公交，然后抓取：

```bash
adb logcat -c
# 在手机上触发百度地图卡片
adb logcat -d -v threadtime | grep -Ei \
  'pantanal|seedling|ums|upk|536879239|536879317|com.baidu.BaiduMap|hashServiceId|download_info|repo_info' \
  > baidu_upk.log
```

重点查找：

- `serviceId=536879239` 或其他百度服务号
- `versionCode`
- `hashServiceId` 或 `files/store/...` 路径
- `upk`、`uri/version/hash` 三列
- `com.baidu.BaiduMap`

如果设备能访问 UMS 的 ContentProvider，也可以直接查询决策或 UPK 记录：

```bash
adb shell content query \
  --uri content://com.oplus.pantanal.ums.decision/services

adb shell content query \
  --uri content://com.oplus.pantanal.ums.statictis/type

adb shell content query \
  --uri 'content://com.oplus.pantanal.ums.statictis/upk/536879239?version=<versionCode>'
```

不同 ColorOS／UMS 版本对 Provider 的权限和 URI 形式可能不同。若返回空或权限拒绝，退回数据库、私有目录或对 UMS 决策查询做合法调试 Hook。不要只看 `content query` 成功，要以返回的 `uri`、`version`、`hash` 为准。拿到 `uri` 后可以尝试：

```bash
adb exec-out content read --uri '<返回的 uri>' > baidu_536879239.upk
```

## 方法三：在 APK、交接包和已有缓存中批量搜 ZIP

UPK 的外层特征通常同时包含 `config.json` 和 `pages/index.json`，但文件名不一定是 `*.upk`。下面的脚本会递归进入 APK、ZIP 和资产的嵌套 ZIP，找出符合条件的包并输出关键元数据。

```python
from pathlib import Path
import hashlib
import io
import json
import sys
import zipfile

WANT_IDS = {"536879239", "536879317"}
WANT_WORDS = ("baidu", "map", "transit", "navigation", "traffic")


def categories_in(node, result):
    if isinstance(node, dict):
        attr = node.get("attr")
        if isinstance(attr, dict):
            value = attr.get("category")
            if value:
                result.add(str(value))
        for value in node.values():
            categories_in(value, result)
    elif isinstance(node, list):
        for value in node:
            categories_in(value, result)


def inspect_zip(label, blob, depth=0):
    try:
        z = zipfile.ZipFile(io.BytesIO(blob))
    except (zipfile.BadZipFile, OSError):
        return

    names = set(z.namelist())
    if {"config.json", "pages/index.json"} <= names:
        try:
            config = json.loads(z.read("config.json").decode("utf-8-sig"))
            ident = config.get("identifier") or {}
            service_id = str(ident.get("id", ""))
            page = json.loads(z.read("pages/index.json").decode("utf-8-sig"))
            cats = set()
            categories_in(page.get("template"), cats)
            text = json.dumps(config, ensure_ascii=False).lower()
            score = int(service_id in WANT_IDS) * 10 + sum(w in text for w in WANT_WORDS)
            print(json.dumps({
                "label": label,
                "serviceId": service_id,
                "versionCode": ident.get("versionCode"),
                "url": ident.get("url"),
                "domain": (config.get("intent") or {}).get("domain"),
                "categories": sorted(cats)[:20],
                "score": score,
                "bytes": len(blob),
                "sha256": hashlib.sha256(blob).hexdigest(),
            }, ensure_ascii=False))
        except (KeyError, ValueError, UnicodeError, zipfile.BadZipFile):
            pass
        return

    if depth >= 2:
        return
    for info in z.infolist():
        if info.is_dir() or info.file_size > 128 * 1024 * 1024:
            continue
        low = info.filename.lower()
        nested_archive = low.endswith((".apk", ".upk", ".zip"))
        asset = low.startswith("assets/")
        if not nested_archive and not asset:
            continue
        try:
            data = z.read(info)
        except (KeyError, RuntimeError, zipfile.BadZipFile):
            continue
        if data[:2] == b"PK":
            inspect_zip(label + "!" + info.filename, data, depth + 1)


for raw in sys.argv[1:]:
    root = Path(raw)
    files = [root] if root.is_file() else [p for p in root.rglob("*") if p.is_file()]
    for path in files:
        if path.suffix.lower() not in {".apk", ".upk", ".zip", ".bin"} and path.stat().st_size > 100 * 1024 * 1024:
            continue
        try:
            inspect_zip(str(path), path.read_bytes())
        except OSError:
            pass
```

保存为 `scan_upk.py` 后运行：

```bash
python scan_upk.py ums_apk health.apk upk-store
python scan_upk.py /path/to/你导出的目录 > upk_hits.jsonl
```

输出中的 `score` 只是搜索排序，不是可信度证明。百度地图的包可能使用不支持的关键词，脚本也可能漏掉没有 `pages/index.json` 的残缺缓存。`score` 为 0 的文件仍应按 `serviceId` 和页面内容人工检查。

## UPK 有效性与场景核对

拿到文件后按以下顺序检查：

1. **ZIP 完整性**  
   `unzip -t candidate.upk` 应通过，`unzip -l` 应能看到根目录的 `config.json`。

2. **标识匹配**  
   `config.json` 中应核对 `identifier.id`、`identifier.versionCode`、`identifier.url`、`intent.domain` 和 `intent.action`。不要把文件名当作服务号。

3. **页面存在**  
   至少应有 `pages/index.json`。若配置中的 `runtime.interactive.pages` 指向其他页面，对应 JSON 也应存在。

4. **百度身份**  
   优先用 UMS 决策、`download_info`、日志里的包名和 `serviceId` 三者互相验证。仅因页面中出现“地图”或“nav”不能证明属于百度。

5. **场景匹配**  
   公交、地铁、实时公交、步行和驾车可能是不同 UPK。检查 `pages/index.json` 中的组件类型和 `category`，例如 `public-transit1`、`navigation`、`realtime_vehicle_arrival`、`traffic`，并与触发场景对应。

6. **引擎类型**  
   以 `card-template`、`entry`、`leading/trailing/center/compound` 等原生组件为主的页面通常是 Lite ULE 模板；大量使用 `classList`、`styles` 和 CSS 的页面通常是 Standard Flutter 页面。两种引擎不能仅靠改后缀互换。

7. **运行时验证**  
   静态结构正确不代表健康或手表接受。最终需要在目标健康版本、插件版本和对应卡片场景中验证首次加载、更新与撤卡。

## 常见找不到的原因

- **只拆了百度地图 APK**  
  百度地图通常只负责业务数据和消息，不包含 OPPO Pantanal 的业务 UPK。请去 UMS、健康私有目录或决策 Provider 查找。

- **把 SeedlingSdk.apk 当成业务 UPK**  
  `assets/seedlingsdk_plugin/lite/SeedlingSdk.apk`、`standard/SeedlingSdk.apk` 和 `libuleflutter.so` 是渲染引擎插件，不是百度地图模板。

- **UMS APK 中没有百度包**  
  UMS APK 通常只携带部分内置模板。业务 UPK 可能由云端在设备上按场景下发，需要在真机触发卡片后再查缓存。

- **手机只显示兼容卡**  
  如果百度当前走的是普通手表通知或兼容注入卡，设备可能根本没有标准／Lite Seedling UPK，只有通知载荷或兼容 Bundle。

- **只有数据库中记录，没有文件**  
  看 `download_info` 的 `path` 是否为空或指向已清理目录；也可能已经删除或被其他版本覆盖。重新触发对应卡片后再查。

- **`find` 看不到私有目录**  
  普通 ADB shell 没有读取 `/data/user/0/...` 的权限。使用已授权 root，或从设备备份／系统日志中取信息，不要用普通 `adb pull /data/user/0/...` 判断文件不存在。

- **缓存目录是解包状态**  
  健康侧 `files/upk/<hash>/<version>/` 往往不是 ZIP，而是解开的文件。确认根目录层级正确后自行压缩，并校验 `config.json`、`pages/` 和资源文件是否齐全。

- **健康日志中的哈希目录是摘要，不是服务号**  
  例如高德曾出现 `files/upk/fd249896.../1000010`。不要尝试按 `serviceId` 计算目录名，直接遍历 `config.json`。

## 与本仓库脚本的关系

- `tests/miums/check_seedling.py` 用来核对 OPPO 健康／UMS 中的 Seedling 插件启动顺序和插件资产哈希，不负责搜索业务 UPK。
- `tests/miums/inspect_native_payload.py` 用来查看业务 UIData JSON 的字段结构，不是 UPK 解包工具。
- `tests/miums/push_upk.py` 把 UPK 推给本仓库的虚拟 UMS 做测试，但当前 `VirtualUmsProvider` 固定面向高德导航服务号 `536879184`。它不能直接当作百度地图多业务 UPK 的运行验证工具。
- 历史调查和实测背景见 `tests/miums/README.md`、`tests/miums/VIRTUAL_UMS.md` 和 `tests/miums/UMS_SUBSCRIPTIONS.md`。

## 隐私和分享

提交或转发 UPK 前注意：

- 只从自己持有或明确获授权的设备、APK 和缓存中提取。
- 不要把 UMS 数据库、SharedPreferences、导航日志、账号信息、设备序列号或完整原始日志一起发给别人。
- 分享前只保留模板本身需要的 `config.json`、`pages/` 和静态资源，并检查文本文件中是否含个人路线、站点或内测配置。
- 第三方厂商模板和 SDK 资产可能受版权或使用协议限制，适合本地研究，不宜公开再分发。

