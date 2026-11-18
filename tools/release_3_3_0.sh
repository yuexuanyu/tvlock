#!/usr/bin/env bash
# 一键发布 3.3.0：服务端自更新 + guard/tv/console 三端 OTA
# 前提：服务端网络可达、签名环境变量已设。
# 用法：bash tools/release_3_3_0.sh
set -euo pipefail
cd "$(dirname "$0")/.."

SERVER="https://erazer-msfv41qq.tail77240e.ts.net"
ADMIN="j_ykNbvhicFOjCALSXSQhyEIUyS5ieSHvS0UJlTcZdc"
VER="3.3.0"
VC=160

echo "=== 0. 检查网络 ==="
curl -fsS --max-time 30 "$SERVER/health" >/dev/null || { echo "✗ 服务端不可达，中止"; exit 1; }
echo "✓ 服务端可达"

echo "=== 1. 构建三端 ==="
export TVLOCK_OTA_SECRET="$(cat /tmp/newkey.txt)"
export TVLOCK_KEYSTORE="$PWD/keys-rotated/tvlock-release-v2.jks"
export TVLOCK_STORE_PASS="$(cat keys-rotated/.passphrase)"
export TVLOCK_KEY_ALIAS=tvlock-v2
export TVLOCK_KEY_PASS="$TVLOCK_STORE_PASS"
bash scripts/build_guard.sh >/dev/null && echo "✓ guard"
(cd KioskLauncher && JAVA_HOME=/opt/homebrew/opt/openjdk@17 ./gradlew :app:assembleRelease --offline -q) && echo "✓ tv"
(cd PhoneConsole && JAVA_HOME=/opt/homebrew/opt/openjdk@17 ./gradlew :app:assembleRelease --offline -q) && echo "✓ console"

echo "=== 2. 部署服务端 ==="
curl -fsS --max-time 180 -X POST "$SERVER/admin/self-update" \
  -H "X-Admin-Token: $ADMIN" --data-binary @server/remote_server.py
sleep 10
curl -fsS --max-time 30 "$SERVER/health"

echo "=== 3. 发布三端 OTA ==="
publish() {
  local ch="$1" file="$2" name="$3"
  echo -n "$ch: "
  curl -fsS --max-time 900 -X POST "$SERVER/admin/publish-app" \
    -H "X-Admin-Token: $ADMIN" -H "X-App-Channel: $ch" \
    -H "X-App-File: $name" -H "X-App-Name: $VER" -H "X-App-Code: $VC" \
    -H "Content-Type: application/octet-stream" --data-binary @"$file" \
    | python3 -c "import sys,json;d=json.load(sys.stdin);print(d.get('version_name'),d.get('version_code'))"
}
publish guard  apk/TVLockGuard-1.0.0.apk "guard-phone-$VER.apk"
publish tv     KioskLauncher/app/build/outputs/apk/release/app-release.apk "kiosk-tv-$VER.apk"
publish console PhoneConsole/app/build/outputs/apk/release/app-release.apk "TVLockConsole-$VER.apk"

echo "=== 4. 验证 ==="
for ch in guard tv console; do
  echo -n "$ch: "
  curl -fsS --max-time 30 "$SERVER/api/v1/app/latest?channel=$ch" \
    | python3 -c "import sys,json;d=json.load(sys.stdin);print(d['version_name'],'vc'+str(d['version_code']))"
done

echo "✓ 发布完成"
