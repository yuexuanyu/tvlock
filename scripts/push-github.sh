#!/usr/bin/env bash
# 私有库上传（先不开源）。用法：
#   gh auth login          # 只需一次，网页/浏览器授权
#   ./scripts/push-github.sh
set -euo pipefail
GH_USER="${GH_USER:-$(gh api user -q .login)}"
REPO="${REPO:-tvlock}"
vis=private
root="$(cd "$(dirname "$0")/.." && pwd)"; cd "$root"

command -v gh >/dev/null || { echo "先装 gh：brew install gh"; exit 1; }
gh auth status >/dev/null 2>&1 || { echo "先登录：gh auth login"; exit 1; }

if gh repo view "$GH_USER/$REPO" >/dev/null 2>&1; then
  git remote get-url origin >/dev/null 2>&1 || git remote add origin "git@github.com:$GH_USER/$REPO.git"
  echo "仓库已存在，推送中…"
else
  gh repo create "$GH_USER/$REPO" --"$vis" --description "电视答题锁 / 家庭护眼与学习管控（私有）" --source=. --remote=origin --push
  echo "已创建私有库并推送"
fi

git push -u origin main
git describe --tags >/dev/null 2>&1 && git push --tags || true

# 打包可下载资产（APK 不进 git，走 Release 附件）
tag="$(date +%Y%m%d)-build"
shopt -s nullglob
assets=(apk/*.apk)
if [ ${#assets[@]} -gt 0 ]; then
  gh release create "$tag" "${assets[@]}" --"$vis" --title "APK $tag" --notes "三端安装包（TV / 手机 / 运维助手）" || \
  gh release upload "$tag" "${assets[@]}" --clobber
  echo "Release «$tag» 已上传 ${#assets[@]} 个 APK"
fi
echo "完成：https://github.com/$GH_USER/$REPO"
