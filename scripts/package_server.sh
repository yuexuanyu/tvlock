#!/usr/bin/env bash
# 电视答题锁 · 打「远程看护服务端」独立部署包
#
#   ./scripts/package_server.sh            # 版本号从 remote_server.py 里读
#   ./scripts/package_server.sh 2.1.1      # 手动指定
#
# 为什么单独打一个包：这个包是拿到另一台电脑（Windows 11 + Docker）上部署用的，
# 和 APK 交付包不是一回事。里面不能有 data/（账号密码哈希）、不能有测试库。
#
# 与 package.sh 同样的坑：macOS 自带 zip 会把中文名写成问号，所以用 Python zipfile
# 手动置 UTF-8 flag（0x800），顶层目录固定 ASCII。
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(cd "$HERE/.." && pwd)"
SRC="$ROOT/server"

VER="${1:-}"
if [ -z "$VER" ]; then
  VER="$(grep -oE 'tvlock-remote/[0-9.]+' "$SRC/remote_server.py" | head -1 | cut -d/ -f2 || true)"
fi
[ -n "$VER" ] || { echo "ERROR: 读不到版本号，请手动传：./scripts/package_server.sh 2.1.1" >&2; exit 1; }

OUT="$(cd "$ROOT/.." && pwd)/电视答题锁-远程服务端-${VER}.zip"
PY="${PY:-python3}"

echo "源目录: $SRC"
echo "版本  : $VER"
echo "产出  : $OUT"
echo

"$PY" - "$SRC" "$OUT" "$VER" <<'PY'
import os, sys, zipfile, hashlib

src, out, version = sys.argv[1], sys.argv[2], sys.argv[3]
top = "tvlock-server-" + version

EXCLUDE_DIRS = {"data", "__pycache__", ".git"}
EXCLUDE_FILES = {"_e2e.db", "_e2e.db-wal", "_e2e.db-shm",
                 # e2e_test.py 依赖仓库里的 tools/gen_license_v2.py，单独拿出去跑不起来
                 "e2e_test.py"}
EXCLUDE_EXT = {".pyc", ".zip"}

# 必须带上的
REQUIRED = ["remote_server.py", "Dockerfile", "docker-compose.yml",
            ".dockerignore", ".env", "启动服务.bat", "自检.ps1",
            "README-部署.md", "部署提示词.txt", "升级提示词.txt"]

# 2.1.6：OTA 发布工具要一起带上 —— 运维在服务端那台机器上发更新时直接能跑，
# 不用再从开发机拷一次。两个脚本都是自包含的（不依赖 tools/quiz_server.py）。
EXTRA_TOOLS = ["publish_resource.py", "publish_apk.py"]

if os.path.exists(out):
    os.remove(out)

added, total = 0, 0
with zipfile.ZipFile(out, "w", zipfile.ZIP_DEFLATED, compresslevel=9) as z:
    for name in REQUIRED:
        p = os.path.join(src, name)
        if not os.path.isfile(p):
            sys.exit("缺少必需文件：%s" % name)
    for root, dirs, files in os.walk(src):
        dirs[:] = [d for d in dirs if d not in EXCLUDE_DIRS]
        for f in sorted(files):
            if f in EXCLUDE_FILES or os.path.splitext(f)[1] in EXCLUDE_EXT:
                continue
            full = os.path.join(root, f)
            rel = os.path.relpath(full, src)
            arc = top + "/" + rel.replace(os.sep, "/")
            info = zipfile.ZipInfo.from_file(full, arc)
            info.flag_bits |= 0x800          # UTF-8 文件名，Windows 解压不乱码
            info.compress_type = zipfile.ZIP_DEFLATED
            with open(full, "rb") as fh:
                z.writestr(info, fh.read())

    # OTA 发布工具：从 ../tools 拷进 zip 的 tools/ 子目录
    for extra in EXTRA_TOOLS:
        srcf = os.path.join(os.path.dirname(os.path.abspath(src)), "tools", extra)
        if not os.path.isfile(srcf):
            sys.exit("缺少发布工具：%s" % srcf)
        info = zipfile.ZipInfo.from_file(srcf, top + "/tools/" + extra)
        info.flag_bits |= 0x800
        info.compress_type = zipfile.ZIP_DEFLATED
        with open(srcf, "rb") as fh:
            z.writestr(info, fh.read())
            added += 1
            total += os.path.getsize(full)

print("文件数: %d" % added)
print("原始体积: %.1f KB" % (total / 1024))
print("压缩后: %.1f KB" % (os.path.getsize(out) / 1024))
h = hashlib.sha256(open(out, "rb").read()).hexdigest()
print("SHA-256: %s" % h)

# 自检：必需文件都在，且没有 data/
with zipfile.ZipFile(out) as z:
    names = z.namelist()
    missing = [n for n in REQUIRED if (top + "/" + n) not in names]
    if missing:
        sys.exit("自检失败，缺：%s" % missing)
    leaked = [n for n in names if "/data/" in n or n.endswith(".db")]
    if leaked:
        sys.exit("自检失败，把数据文件打进去了：%s" % leaked)
print("自检 OK：%d 个文件，顶层目录 %s，无数据文件" % (len(names), top))
PY
