#!/usr/bin/env bash
# 推送本仓库到 GitHub。网络需要能访问 github.com:443。
# 用法：bash tools/push_to_github.sh
set -euo pipefail
cd "$(dirname "$0")/.."

echo "仓库大小：$(du -sh .git | cut -f1)"
echo "待推送提交：$(git log --oneline origin/main..HEAD 2>/dev/null | wc -l | tr -d ' ')"

# 大文件自检：GitHub 单文件上限 100MB，超了会被 pre-receive hook 拒绝
BIG=$(git rev-list --objects --all 2>/dev/null \
  | git cat-file --batch-check='%(objecttype) %(objectname) %(objectsize) %(rest)' 2>/dev/null \
  | awk '$1=="blob" && $3>100000000 {print $3/1048576" MB  "$4}')
if [ -n "$BIG" ]; then
  echo "✗ 历史中存在超过 100MB 的文件，推送会被拒绝："
  echo "$BIG"
  echo "  用 git filter-branch 或 git-filter-repo 清除后再推。"
  exit 1
fi
echo "✓ 无超大文件"

echo "正在推送…"
git push origin main
echo "✓ 完成"
