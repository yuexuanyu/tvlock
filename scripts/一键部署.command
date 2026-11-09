#!/bin/bash
# 电视答题锁 · 一键部署（双击运行）
#
# 为什么需要这个文件：
#   本项目的 AI 执行进程跑在受限沙箱里，出站 TCP 到同网段非网关主机被拦，
#   连电视自己广播的 6088 端口都连不上，但电视确实在线（ARP 能解析到它的 MAC）。
#   所以部署必须由「人」在自己的终端里执行 —— 双击本文件即可。
#
# 用法：双击。或在终端里 ./scripts/一键部署.command [电视IP]
#   想连阈值复位一起做完（推荐）：跑起来后按提示输入家长设置页那 6 位口令；
#   也可以预置：ADMIN_TOKEN=<6位口令> ./scripts/一键部署.command [电视IP]

cd "$(dirname "$0")/.." || exit 1

# ---------- 全程落日志：以后出问题不用人肉复制窗口内容 ----------
# 每次运行写一份 logs/deploy-<时间>.log，并把路径写进 logs/latest.txt。
# 这样即使窗口被关掉、内容被滚掉，日志仍然在盘上可查。
if [ -z "${TVLOCK_TEE:-}" ]; then
  export TVLOCK_TEE=1
  mkdir -p logs
  LOG="logs/deploy-$(date +%Y%m%d-%H%M%S).log"
  printf '%s\n' "${PWD}/${LOG}" > logs/latest.txt
  exec > >(tee -a "${LOG}") 2>&1
fi

BOLD=$'\033[1m'; RED=$'\033[31m'; GREEN=$'\033[32m'; YELLOW=$'\033[33m'; DIM=$'\033[2m'; OFF=$'\033[0m'

pause_exit() {
  echo
  if [ -n "${LOG:-}" ]; then
    printf '%s本次完整日志：%s%s\n' "${DIM}" "${PWD}/${LOG}" "${OFF}"
    printf '%s（出问题直接把这一行发我，我自己去读，不用你复制窗口）%s\n' "${DIM}" "${OFF}"
  fi
  printf '%s按回车键关闭窗口…%s' "${DIM}" "${OFF}"
  read -r _ || true
  exit "${1:-0}"
}

trap 'echo; printf "%s脚本被中断。%s\n" "${RED}" "${OFF}"; pause_exit 130' INT TERM

clear
echo "${BOLD}===========================================${OFF}"
echo "${BOLD}  电视答题锁 · 一键部署${OFF}"
echo "${BOLD}===========================================${OFF}"
echo

# ---------- 0. 找电视 ----------
TV_IP="${1:-}"
if [ -z "${TV_IP}" ]; then
  echo "[0/3] 正在通过 mDNS 找电视……"
  INST=""
  BROWSE="$( (dns-sd -B _airkan._tcp local 2>&1 & P=$!; sleep 4; kill ${P} 2>/dev/null) || true )"
  INST="$(printf '%s\n' "${BROWSE}" | awk '/ Add /{print $NF}' | head -1)"
  [ -z "${INST}" ] && INST="电视"

  HOST=""
  if [ -n "${INST}" ]; then
    LOOK="$( (dns-sd -L "${INST}" _airkan._tcp local 2>&1 & P=$!; sleep 5; kill ${P} 2>/dev/null) || true )"
    HOST="$(printf '%s\n' "${LOOK}" | sed -n 's/.*can be reached at \([^:]*\)\.local.*/\1/p' | head -1)"
    MAC="$(printf '%s\n' "${LOOK}" | sed -n 's/.* mac=\([0-9a-f:][0-9a-f:]*\).*/\1/p' | head -1)"
    [ -n "${HOST}" ] && echo "      电视主机名: ${HOST}.local   MAC: ${MAC:-未知}"
  fi

  if [ -n "${HOST}" ]; then
    A="$( (dns-sd -G v4 "${HOST}.local" 2>&1 & P=$!; sleep 5; kill ${P} 2>/dev/null) || true )"
    TV_IP="$(printf '%s\n' "${A}" | awk '/Add/{print $6}' | grep -Eo '([0-9]{1,3}\.){3}[0-9]{1,3}' | head -1)"
  fi

  if [ -z "${TV_IP}" ]; then
    echo "${YELLOW}      mDNS 没找到电视的 IP。${OFF}"
    echo -n "      请手动输入电视的 IP（电视：设置 → 关于 → 网络信息）："
    read -r TV_IP
  fi
fi

if ! printf '%s' "${TV_IP}" | grep -Eq '^([0-9]{1,3}\.){3}[0-9]{1,3}$'; then
  echo "${RED}IP 不合法：${TV_IP}${OFF}"
  pause_exit 1
fi
echo "${GREEN}      电视 IP = ${TV_IP}${OFF}"
echo

# ---------- 1. 连通性自检 ----------
echo "[1/3] 连通性自检"
if [ -x scripts/preflight.sh ]; then
  ./scripts/preflight.sh "${TV_IP}" || true
else
  echo "      缺 scripts/preflight.sh，跳过"
fi
echo

echo "[2/3] 探测 ADB 端口 5555"
if nc -z -G 3 -w 3 "${TV_IP}" 5555 2>/dev/null; then
  echo "${GREEN}      ✓ 5555 通，可以部署${OFF}"
else
  echo "${RED}      ✗ 5555 不通${OFF}"
  echo
  echo "${YELLOW}请按顺序确认三件事：${OFF}"
  echo "      ① 电视已开机、且和这台电脑连的是同一个 WiFi（不是访客网络）"
  echo "      ② 电视：设置 → 账号与安全 → ADB 调试 → 打开（先把开关关一次再打开）"
  echo "         ⚠ 这台小米 S55 每次断电重启会自动关掉 ADB，必须人工重开"
  echo "      ③ 上面自检里若显示「ARP 能解析到电视 MAC」但 5555+6088 全不通，"
  echo "         那是电视侧防火墙或待机，先按遥控器唤醒电视再试"
  echo
  echo -n "      要不要再试一次端口探测？(y/N) "
  read -r AGAIN
  if [ "${AGAIN}" = "y" ] || [ "${AGAIN}" = "Y" ]; then
    if nc -z -G 3 -w 3 "${TV_IP}" 5555 2>/dev/null; then
      echo "${GREEN}      ✓ 这次通了${OFF}"
    else
      echo "${RED}      仍然不通，先解决 ADB 再部署。${OFF}"
      pause_exit 1
    fi
  else
    pause_exit 1
  fi
fi
echo

# ---------- 2.5 管理口令（决定「要不要复位阈值」，别小看这一步） ----------
# 为什么要问：deploy.sh 的复位广播必须过接收端 token 校验（g32 起强制），
# 没口令时它会**静默跳过**复位 —— 装完后「生效值」仍是设备上那个旧数字。
# 也就是说：设备若被改过「要答对几道题 = 1」，只双击部署而不给口令，是修不好的，
# 而且屏幕上看起来是"部署成功"。这一屏就是为了不让人在这上面栽跟头。
if [ -n "${ADMIN_TOKEN:-}" ]; then
  echo "管理口令：已通过环境变量 ADMIN_TOKEN 提供"
else
  # 当天日期口令 = 月、日的各位数字相加取个位（默认 pin_mode=date，不叠加小时）
  # 例：11 月 05 日 → 1+1+0+5 = 7。
  # ⚠ 它**不是**部署口令：GateCommandReceiver 只认 6 位管理口令（或家长自设的固定口令），
  #   而 receiver 是 exported=true 的 —— 把一位数的日期口令也认下来等于把闸门降成 10 次穷举。
  #   所以这里算出来的数只用于「告诉用户怎么进家长设置」，不参与部署校验。
  DM="$(date +%m%d)"
  SUM=0
  i=0
  while [ "${i}" -lt "${#DM}" ]; do
    SUM=$((SUM + ${DM:$i:1}))
    i=$((i + 1))
  done
  TODAY_PIN=$((SUM % 10))
  echo "${BOLD}管理口令（可选，但强烈建议给）${OFF}"
  echo "  作用：把设备上的「每看多久出题 / 要答对几道 / 累计时长」复位成 10 分钟 / 5 道 / 0，"
  echo "        并回读设备上真实生效的配置。没有它，这两件事都会被跳过。"
  echo "  从哪来：电视「家长设置」→ 过口令屏 →「${BOLD}规则页${OFF}」→「手机管理地址」里 ?t= 后面那 6 位。"
  echo "  ${YELLOW}注意：口令屏上那个当天日期口令（今天 $(date +%-m) 月 $(date +%-d) 日 = ${TODAY_PIN}）只能用来进家长设置，${OFF}"
  echo "  ${YELLOW}      不能当部署口令 —— 部署口令是 6 位，填一位数必被拒「token 不对」。${OFF}"
  echo "  ${BOLD}没有口令也行${OFF}：装完后进电视「家长设置 → 规则页」点「${BOLD}恢复默认阈值${OFF}」，效果一样。"
  echo -n "  直接回车 = 跳过复位，只装包："
  read -r PIN_IN || PIN_IN=""
  if [ -n "${PIN_IN}" ]; then
    export ADMIN_TOKEN="${PIN_IN}"
    echo "${GREEN}      已记录口令（共 ${#PIN_IN} 位），部署时会用它复位并回读。${OFF}"
    if [ "${#PIN_IN}" -lt 6 ]; then
      echo "${YELLOW}      提醒：只有 ${#PIN_IN} 位。管理口令固定 6 位，少了大概率会被接收端拒掉。${OFF}"
    fi
  else
    echo "${YELLOW}      已跳过复位：装完阈值沿用设备原值（全新安装默认 10 分钟 / 5 道）。${OFF}"
    echo "${YELLOW}      如果这台电视以前被改过「要答对几道题」，或者累计时长已经攒了很久，${OFF}"
    echo "${YELLOW}      跳过就等于没修 —— 装完第一次点应用会立刻被要求答题，答完才正常。${OFF}"
    echo "${YELLOW}      补救：装完进电视「家长设置 → 规则页」点「恢复默认阈值」，不用再回来重跑部署。${OFF}"
  fi
fi
echo

# ---------- 2. 部署 ----------
echo "[3/3] 开始部署（arm64 装机约 30-60 秒，中途不要关窗口）"
echo "-----------------------------------------------------"
./scripts/deploy.sh "${TV_IP}"
RC=$?
echo "-----------------------------------------------------"

if [ "${RC}" -eq 0 ]; then
  echo
  echo "${GREEN}${BOLD}部署完成。${OFF}"
  echo "接下来请按 ${BOLD}docs/03-部署与验收.md${OFF} 第 2 节的清单逐条验收："
  echo "  · 开机是否直接进新桌面（不闪屏）"
  echo "  · 顶栏能不能进「家长设置」"
  echo "  · 离开桌面 10 分钟是否弹题"
  echo "  · 是否必须答对 5 道才放行"
  echo "  · 打开视频 App 是否还闪退"
  echo
  echo "有问题就把电视上「家长设置 → 诊断」里的内容，或本窗口的输出发我。"
  echo
  echo "还想再取一次证（阈值到底生效没有 / 有没有覆盖层）：再双击 ${BOLD}scripts/诊断.command${OFF}，"
  echo "  它会把设备上真实生效的配置回读出来（同样会让你输一次口令）。"
else
  echo
  echo "${RED}${BOLD}部署未完成（退出码 ${RC}）。${OFF} 把上面的完整输出发我。"
fi

pause_exit "${RC}"
