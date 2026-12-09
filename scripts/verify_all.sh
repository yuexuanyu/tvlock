#!/usr/bin/env bash
# 统一验证入口（docs/73 P0「每次提交必跑」纪律）。
#
# 串起：门禁 qa_g48 → 三端编译 → Python 护栏（signature/pin/api-client）
#       → 题库同步一致性 → 服务端 e2e 协议验证。
# 任一环节失败即非零退出，并打印失败环节清单。
#
# 不依赖真机、不联网、不发布 OTA，纯本地可跑。真机走查另行按
# deliverables/真机走查-2026-12-04/README.md 执行。
set -uo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
cd "$ROOT"

export JAVA_HOME="${JAVA_HOME:-/opt/homebrew/opt/openjdk@17/libexec/openjdk.jdk/Contents/Home}"

FAILS=()
run() {
    local name="$1"; shift
    echo ""
    echo "========== $name =========="
    "$@"
    local rc=$?
    if [ "$rc" -eq 0 ]; then
        echo "✅ $name  PASS"
    else
        echo "❌ $name  FAIL (rc=$rc)"
        FAILS+=("$name")
    fi
}

echo "########## 知守（TVLock）统一验证 ##########"
echo "ROOT=$ROOT"
echo "JAVA_HOME=$JAVA_HOME"

# 1. 门禁（红线：qa_g48.sh 一行不改，必须全绿）
run "门禁 qa_g48.sh" bash scripts/qa_g48.sh

# 2. 三端编译
for proj in PhoneGuard KioskLauncher PhoneConsole; do
    run "编译 $proj" bash -c \
        "cd '$ROOT/$proj' && ./gradlew --no-daemon -q :app:compileReleaseJavaWithJavac"
done

# 3. Python 护栏
run "题库签名护栏 test_question_signature.py" python3 tools/test_question_signature.py
run "PIN 规则护栏 test_pin_rules.py" python3 tools/test_pin_rules.py
run "门禁状态机 golden-vector GateStateMachineGoldenTest" bash -c '
    JH=/opt/homebrew/opt/openjdk@17/libexec/openjdk.jdk/Contents/Home/bin
    TD=$(mktemp -d)
    "$JH"/javac -d "$TD" \
        shared/core-domain/src/main/java/com/gathin/tvlock/domain/*.java \
        shared/core-domain/src/test/java/com/gathin/tvlock/domain/GateStateMachineGoldenTest.java \
        && "$JH"/java -cp "$TD:shared/core-domain/src/test/resources" \
            com.gathin.tvlock.domain.GateStateMachineGoldenTest | tail -1
    RC=${PIPESTATUS[0]}
    rm -rf "$TD"
    exit $RC
'
run "门禁状态机穷举对拍 GateParityTest（P3-c 决定性证据）" bash -c '
    JH=/opt/homebrew/opt/openjdk@17/libexec/openjdk.jdk/Contents/Home/bin
    TD=$(mktemp -d)
    "$JH"/javac -d "$TD" \
        shared/core-domain/src/main/java/com/gathin/tvlock/domain/*.java \
        shared/core-domain/src/test/java/com/gathin/tvlock/domain/GateParityTest.java \
        && "$JH"/java -cp "$TD" com.gathin.tvlock.domain.GateParityTest | tail -2
    RC=${PIPESTATUS[0]}
    rm -rf "$TD"
    exit $RC
'
run "ApiClient 契约 test_api_client.py" python3 tools/test_api_client.py
run "TextFiles 契约 test_text_files.py" python3 tools/test_text_files.py
run "QuestionGen 真相源一致性 sync_questiongen.py --check" python3 tools/sync_questiongen.py --check
run "服务端单文件内联一致性 build_server.py --check" python3 tools/build_server.py --check

# 4. 服务端协议验证
run "服务端内联等价性 test_server_inline.py" python3 server/test_server_inline.py
run "self-update 协议分流 test_self_update_protocol.py" python3 server/test_self_update_protocol.py
run "判分纯函数 golden test_grading.py" python3 server/test_grading.py
run "勋章/订阅纯函数 golden test_progress.py" python3 server/test_progress.py
run "路由表化等价性 test_routes.py" python3 server/test_routes.py
run "信任根 golden test_trust_root.py" python3 server/test_trust_root.py
run "支付回调契约 test_pay_callback.py" python3 server/test_pay_callback.py
run "宠物陪伴 P0 契约 test_pet.py" python3 server/test_pet.py
run "服务端 e2e_test.py" python3 server/e2e_test.py

echo ""
echo "########## 结果 ##########"
if [ "${#FAILS[@]}" -eq 0 ]; then
    echo "✅ 全部通过"
    exit 0
else
    echo "❌ ${#FAILS[@]} 项失败："
    for f in "${FAILS[@]}"; do echo "   - $f"; done
    exit 1
fi
