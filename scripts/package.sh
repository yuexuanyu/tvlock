#!/usr/bin/env bash
# 电视答题锁 · 打交付包
#
#   ./scripts/package.sh            # 默认按 build.gradle 自动取版本（如 g48-2.2.4）
#   ./scripts/package.sh mytag      # 手动指定版本标签
#
# 为什么不用系统 zip：
#   1. macOS 自带 zip 会把中文文件名写成一堆问号（没打 UTF-8 flag），
#      客户在 Windows 上解开全是乱码 —— 项目第一版就踩过。
#   2. 顶层目录必须 ASCII，否则有些解压工具直接失败。
#   所以这里用 Python zipfile 手动置 flag_bits |= 0x800，顶层目录固定为 tvlock-<版本>。
#
# 排除项（都是本机产物，打进去只会让包变大、让接手的人误判）：
#   KioskLauncher/app/build   构建产物 19 MB
#   KioskLauncher/.gradle     Gradle 缓存 2.7 MB
#   KioskLauncher/local.properties  写死了本机 SDK 路径
#   logs/                     部署与诊断日志，含本机路径与电视 IP
#   __pycache__ / .DS_Store / *.iml / .idea
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(cd "$HERE/.." && pwd)"
# 版本号不再手写：从 KioskLauncher/app/build.gradle 读，避免包名与内容脱节
if [ $# -ge 1 ]; then
  VERSION="$1"
else
  _vc="$(sed -n 's/.*versionCode \([0-9]*\).*/\1/p' "$ROOT/KioskLauncher/app/build.gradle" | head -1)"
  _vn="$(sed -n "s/.*versionName ['\"]\([^'\"]*\)['\"].*/\1/p" "$ROOT/KioskLauncher/app/build.gradle" | head -1)"
  VERSION="g${_vc}-${_vn}"
fi
OUT="$(cd "$ROOT/.." && pwd)/电视答题锁-交付包-${VERSION}.zip"
PY="${PY:-python3}"

command -v "$PY" >/dev/null 2>&1 || { echo "ERROR: 找不到 $PY" >&2; exit 1; }

echo "工程: $ROOT"
echo "版本: $VERSION"
echo "产出: $OUT"
echo

"$PY" - "$ROOT" "$OUT" "$VERSION" <<'PY'
import os, sys, hashlib, zipfile

root, out, version = sys.argv[1], sys.argv[2], sys.argv[3]
top = "tvlock-" + version                       # 顶层目录：纯 ASCII
EXCLUDE_DIRS = {"build", ".gradle", "__pycache__", ".idea", "logs", ".git",
                # 2.2.12：视频工程（HyperFrames 素材/渲染产物、Remotion 的 node_modules）不是客户交付物
                "hf-zhishou", "video", "renders", "out",
                # g48：tools/ 是售后侧工具（发码器、题库签名服务、授权码生成器），绝不随包发客户
                "tools", "keys",
                # 本机渲染工具链（LibreOffice Kit 177MB）：不是交付物，绝不入包
                ".tools",
                # g49：服务端数据库备份里有真实账号/儿童数据（sub_events、consents、
                # phone_status…），绝不能随交付包发给客户 —— 那是隐私泄漏，不是文件多。
                "backups",
                # video/ 是本机营销视频生产工程（Remotion + node_modules + 渲染中间帧，
                # 623 MB），跟交付给客户的答题锁无关；deliverables/ 是宣传片成品。
                # 两者都不入包 —— 否则交付包从 ~30 MB 涨到 249 MB，客户拿到不知道该看哪。
                "video", "deliverables", "node_modules", "out"}
EXCLUDE_FILES = {"local.properties", ".DS_Store", "signing.properties"}
EXCLUDE_EXT = {".iml", ".zip"}

added = skipped_big = 0
total = 0

# apk/ 下同时存在 g31…g37 七个**不同版本**的真实产物（各自的哈希写进过文档，不能覆盖）。
# 交付包里只留最新那份：五个 APK 只会让客户以为要选一个装。
# g48 起改用显式「本版要发的那几份」：三端各一份，名字固定为 *-latest.apk。
# 为什么不再靠名字挑最新：apk/ 里同时有 KioskLauncher-2.2.3.apk、KioskLauncher-g48.apk、
# 答题锁-tv-2.2.4-vc48-*.apk 三套命名，按字符串比大小会挑错（2.2.3 比 g48 长），
# 曾经把 2.2.3 打进 2.2.4 的交付包；而且旧逻辑只放行一个 apk，手机端/运维助手根本没进包。
apk_ship = set()
apk_dir = os.path.join(root, "apk")
if os.path.isdir(apk_dir):
    for n in ("KioskLauncher-latest.apk", "guard-latest.apk", "console-latest.apk"):
        if os.path.exists(os.path.join(apk_dir, n)):
            apk_ship.add(n)

if os.path.exists(out):
    os.remove(out)

with zipfile.ZipFile(out, "w", zipfile.ZIP_DEFLATED, compresslevel=9) as z:
    for dirpath, dirnames, filenames in os.walk(root):
        # 原地剪枝：不进入排除目录（app/build 有 19 MB，走进去再过滤很浪费）
        dirnames[:] = sorted(d for d in dirnames if d not in EXCLUDE_DIRS)
        for name in sorted(filenames):
            if name in EXCLUDE_FILES or os.path.splitext(name)[1] in EXCLUDE_EXT:
                continue
            full = os.path.join(dirpath, name)
            if os.path.islink(full):
                continue
            rel = os.path.relpath(full, root)
            # apk/ 只留最新的那份，其余同字节副本不进包
            if rel.startswith("apk" + os.sep) and name.endswith(".apk") and name not in apk_ship:
                continue
            arc = top + "/" + rel.replace(os.sep, "/")
            info = zipfile.ZipInfo.from_file(full, arc)
            # 关键：UTF-8 文件名标志，Windows 解压不乱码
            info.flag_bits |= 0x800
            info.compress_type = zipfile.ZIP_DEFLATED
            with open(full, "rb") as src, \
                    z.open(info, "w", force_zip64=True) as dst:
                while True:
                    chunk = src.read(1 << 16)
                    if not chunk:
                        break
                    dst.write(chunk)
            added += 1
            total += os.path.getsize(full)

size = os.path.getsize(out)
h = hashlib.sha256()
with open(out, "rb") as f:
    for chunk in iter(lambda: f.read(1 << 20), b""):
        h.update(chunk)

print("文件数: %d" % added)
print("原始体积: %.1f MB" % (total / 1048576.0))
print("压缩后: %.1f MB" % (size / 1048576.0))
print("SHA-256: %s" % h.hexdigest())
PY

# 打完立刻自检一遍：能完整读出、且不含本机产物
"$PY" - "$OUT" <<'PY'
import sys, zipfile
p = sys.argv[1]
with zipfile.ZipFile(p) as z:
    bad = z.testzip()
    if bad:
        print("ERROR: 包内文件损坏：%s" % bad); sys.exit(1)
    names = z.namelist()
    must_have = ["docs/", "scripts/", "KioskLauncher/", "apk/"]
    leaked = [n for n in names
              if "/app/build/" in n or "/.gradle/" in n
              or n.endswith("/local.properties") or "/logs/" in n
              or "__pycache__" in n or n.endswith(".DS_Store")
              # 签名材料与售后侧工具：一旦随包发出 = 私钥+口令外泄 / 发码器外泄
              or n.endswith("/signing.properties") or "/keys/" in n
              or "/tools/" in n or n.endswith(".jks") or n.endswith(".keystore")]
    if leaked:
        print("ERROR: 包内混进了本机产物 %d 个，例：%s" % (len(leaked), leaked[:3]))
        sys.exit(1)
    tops = {n.split("/")[0] for n in names}
    print("自检 OK：%d 个文件，顶层目录 %s" % (len(names), ",".join(sorted(tops))))
    for k in must_have:
        if not any(n.startswith(sorted(tops)[0] + "/" + k) for n in names):
            print("  提示：没找到 %s" % k)
PY
