#!/usr/bin/env bash
# 门禁面快照：导出 qa_g48.sh 锁定的所有类名/方法/字面量断言。
#
# docs/73 要求「动手前先写字面量清单，阶段后 diff 校验」。此脚本生成机器可比对
# 的门禁面快照。用法：
#   bash scripts/gate_surface.sh > /tmp/gate.before
#   # ... 改动代码 ...
#   bash scripts/gate_surface.sh > /tmp/gate.after
#   diff /tmp/gate.before /tmp/gate.after   # 应无输出
#
# 门禁脚本 qa_g48.sh 本身永远不改；被断言的源码若改名/改字面量会在此 diff 暴露。
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
cd "$ROOT"

echo "# GATE-SURFACE"
echo "# LOCKED-FILES"
grep -oE '\$G/[A-Za-z0-9_./]+' scripts/qa_g48.sh | sort -u
echo "# ASSERTIONS"
# 只导出断言里的「实质内容」：去掉行号前缀便于跨提交 diff，保留断言原文
grep -E '\$G/|check\(|echo|grep -qE|grep -q ' scripts/qa_g48.sh \
    | sed -E 's/^[0-9]+://' \
    | grep -vE '^\s*#' \
    | sort
