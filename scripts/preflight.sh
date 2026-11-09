#!/usr/bin/env bash
# 电视答题锁 · 部署前连通性自检（不用 adb 也能跑）
#
#   ./scripts/preflight.sh                 # 用 mDNS 自动定位电视
#   ./scripts/preflight.sh <电视IP>         # 显式指定电视 IP（覆盖 mDNS 探测结果）
#   TV_HOST=<电视IP> ./scripts/preflight.sh
#
# 作用：把「连不上电视」拆成可区分的情况，按「取证 → 判定」给出下一步该做什么，
# 而不是抛一句笼统的 "connect failed"，也不武断下「路由器 AP 隔离」这种会带偏方向的结论。
#
# 为什么只做分级取证、不断言唯一根因：
#   同一台电脑在不同执行环境里（普通「终端.app」 vs 受限沙箱/安全软件）结果可能完全不同。
#   实测踩过：一条命令里能 ping 通网关、ping 不通同网段电视，但电视自己的 mDNS 广播又收到了。
#   所以本脚本先把各层证据摆出来，再给「去哪复跑」的判定，而不是把某个猜测当结论。
set -uo pipefail

ARG_IP="${1:-${TV_HOST:-}}"
ARG_IP="${ARG_IP%%:*}"          # 允许传 IP:port，只取 IP 部分
ME=""
GW=""
SUBNET=""
INSTANCE=""
TV_MAC=""
REACH=""
TV_HOSTNAME=""
MDNS_IP=""
TV_IP=""
ARP_STATE="missing"
ARP_MAC=""
P5555=0
P6088=0
P6089=0
P8099=0

echo "===== 电视答题锁 · 部署前自检 ====="
echo

# ---------- [1/6] 本机网络身份 ----------
echo "[1/6] 本机网络身份"
ME="$(ipconfig getifaddr en0 2>/dev/null || true)"
echo "  本机 IP(en0)      : ${ME:-未取到}"
GW="$(ipconfig getpacket en0 2>/dev/null | sed -n 's/.*router.*: *{*\([0-9][0-9.]*\).*/\1/p' | head -1)"
SUBNET="$(ipconfig getpacket en0 2>/dev/null | sed -n 's/.*subnet_mask.*: *\([0-9][0-9.]*\).*/\1/p' | head -1)"
echo "  网关(router)      : ${GW:-未取到}"
echo "  子网掩码(subnet)  : ${SUBNET:-未取到}"
echo "  默认路由(netstat) :"
netstat -rn 2>/dev/null | grep -E '^default' | sed 's/^/    /' || true
[ -z "${GW}" ] && GW="$(netstat -rn 2>/dev/null | awk '/^default/{print $2; exit}')"
echo "  → 采用网关        : ${GW:-未知}"
echo

# ---------- [2/6] 电视定位（mDNS 优先，比 IP 可靠） ----------
# 电视 IP 会漂移（实测 .185 → .106）。mDNS 里的主机名和 MAC 比「上一次记住的 IP」可靠。
# _airkan 是小米投屏服务，TXT 里带 mac=，用它反查 / 校验电视当前地址。
echo "[2/6] 电视定位（mDNS 优先）"
INSTANCE="$( (dns-sd -B _airkan._tcp local 2>&1 & P=$!; sleep 3; kill "${P}" 2>/dev/null) \
             | awk '/ Add /{ sub(/^.*_airkan\._tcp\.[[:space:]]*/, ""); print; exit }' || true)"
INSTANCE="${INSTANCE:-电视}"
echo "  _airkan 实例名    : ${INSTANCE}"
AIRKAN_L="$( (dns-sd -L "${INSTANCE}" _airkan._tcp local 2>&1 & P=$!; sleep 4; kill "${P}" 2>/dev/null) || true)"
TV_MAC="$(printf '%s\n' "${AIRKAN_L}" | sed -n 's/.* mac=\([0-9a-f:][0-9a-f:]*\).*/\1/p' | head -1)"
REACH="$(printf '%s\n' "${AIRKAN_L}" | sed -n 's/.*can be reached at \([^ ]*\).*/\1/p' | head -1)"
echo "  广播地址记录      : ${REACH:-未取到}"
TV_HOSTNAME=""
if [ -n "${REACH}" ]; then
  TV_HOSTNAME="${REACH%:*}"       # 去掉 :端口
  TV_HOSTNAME="${TV_HOSTNAME%.}"   # 去掉结尾的点
fi
echo "  电视主机名        : ${TV_HOSTNAME:-未取到}"
if [ -n "${TV_HOSTNAME}" ]; then
  # dns-sd -G 输出： Add 标志 <TTL 在最末列>，IPv4 在倒数第二列，所以取 $(NF-1)。
  MDNS_IP="$( (dns-sd -G v4 "${TV_HOSTNAME}" 2>&1 & P=$!; sleep 3; kill "${P}" 2>/dev/null) \
              | awk '/ Add /{print $(NF-1)}' | grep -E '^[0-9]+\.[0-9]+\.[0-9]+\.[0-9]+$' | head -1 || true)"
fi
echo "  mDNS 解析 IPv4    : ${MDNS_IP:-未取到}"
# 采用地址：显式参数优先，否则用 mDNS 结果
if [ -n "${ARG_IP}" ]; then
  TV_IP="${ARG_IP}"
  if [ -n "${MDNS_IP}" ] && [ "${MDNS_IP}" != "${ARG_IP}" ]; then
    echo "  ⚠ 你给的是 ${ARG_IP}，mDNS 解析到 ${MDNS_IP}；以你给的为准，端口不通时可改试 ${MDNS_IP}"
  fi
else
  TV_IP="${MDNS_IP}"
fi
echo "  → 电视 = ${TV_IP:-未定位}，MAC = ${TV_MAC:-未知}"
if [ -z "${TV_IP}" ]; then
  echo "  ✗ 无法定位电视：mDNS 没解析到、你也没传 IP。"
  echo "    请显式传 IP：./scripts/preflight.sh <电视IP>（电视 设置 → 网络 里可查）"
  exit 2
fi
echo

# ---------- [3/6] 二层是否可达（ARP）—— 区分「设备不在」和「端口被拦」的关键 ----------
echo "[3/6] 二层是否可达（ARP）"
ARP_LINE="$(arp -n "${TV_IP}" 2>/dev/null || true)"
echo "  ${ARP_LINE:-无 ARP 记录}"
if printf '%s\n' "${ARP_LINE}" | grep -qi 'incomplete'; then
  ARP_STATE="missing"
  echo "  ✗ 电视不响应 ARP：可能已关机 / 掉线 / 不在同一 WiFi"
elif [ -n "${ARP_LINE}" ]; then
  ARP_STATE="ok"
  ARP_MAC="$(printf '%s\n' "${ARP_LINE}" | sed -n 's/.* at \([0-9a-f:][0-9a-f:]*\) .*/\1/p' | head -1)"
  if [ -n "${TV_MAC}" ] && [ -n "${ARP_MAC}" ]; then
    if [ "${ARP_MAC}" = "${TV_MAC}" ]; then
      echo "  ✓ 电视在线：ARP MAC ${ARP_MAC} 与 mDNS 一致"
    else
      echo "  ✓ 电视在线：ARP MAC ${ARP_MAC}（注意：与 mDNS 的 ${TV_MAC} 不一致，疑似 IP 被别的设备占用）"
    fi
  else
    echo "  ✓ 电视在线：ARP MAC ${ARP_MAC:-未知}"
  fi
else
  ARP_STATE="missing"
  echo "  ✗ 没有任何 ARP 记录：电视可能不在线"
fi
echo

# ---------- [4/6] 三层 / 四层探测 ----------
# 6088 是电视自己在 mDNS 里广播的投屏端口，它是判据：连它都不通，基本可排除「电视侧故障」。
echo "[4/6] 三层 / 四层探测"
PING_OUT="$(ping -c 2 -W 2000 "${TV_IP}" 2>&1 || true)"
if printf '%s\n' "${PING_OUT}" | grep -qE '[1-9][0-9]* packets received'; then
  echo "  ICMP: ✓ 通"
else
  echo "  ICMP: ✗ 不通（100% 丢包 / 超时 / No route to host）"
fi
for PORT in 5555 6088 6089 8099; do
  if nc -z -G 3 -w 3 "${TV_IP}" "${PORT}" 2>/dev/null; then
    echo "  TCP ${PORT}: ✓ 开放"
    case "${PORT}" in
      5555) P5555=1 ;;
      6088) P6088=1 ;;
      6089) P6089=1 ;;
      8099) P8099=1 ;;
    esac
  else
    echo "  TCP ${PORT}: ✗ 不通"
  fi
done
echo

# ---------- [5/6] 出站对照 —— 区分「电视的问题」和「执行环境出站被限制」 ----------
echo "[5/6] 出站对照（区分「电视的问题」和「执行环境出站被限制」）"
# 网关由上面的默认路由自动推导，**不要硬编码网段**。
# 旧版写死 192.168.1.1，用户把网络改成 3 网段后会误报「网关不通」。
GW_PING="${GW:-}"
if [ -z "${GW_PING}" ]; then
  GW_PING="$(netstat -rn -f inet 2>/dev/null | awk '/^default/{print $2; exit}')"
fi
if [ -n "${GW_PING}" ] && ping -c 1 -W 2000 "${GW_PING}" 2>&1 | grep -qE '[1-9][0-9]* packets received'; then
  echo "  网关 ${GW_PING}: ✓ 通"
elif [ -n "${GW_PING}" ]; then
  echo "  网关 ${GW_PING}: ✗ 不通"
else
  echo "  网关: 未能推导，跳过（不影响后续判断）"
fi
if ping -c 1 -W 2000 223.5.5.5 2>&1 | grep -qE '[1-9][0-9]* packets received'; then
  echo "  公网 223.5.5.5: ✓ 通"
else
  echo "  公网 223.5.5.5: ✗ 不通"
fi
# 随机取 2 个「非网关、非本机、非电视」的同网段主机探 80，只打印不断言。
PEERS="$(arp -an 2>/dev/null | grep -v incomplete \
         | grep -oE '\([0-9]+\.[0-9]+\.[0-9]+\.[0-9]+\)' | tr -d '()' \
         | grep -vE '\.(0|255)$' \
         | grep -v "^${GW}$" | grep -v "^${ME}$" | grep -v "^${TV_IP}$" | sort -u || true)"
SAMPLE="$(printf '%s\n' "${PEERS}" | awk 'NF{print rand()"\t"$0}' | sort -n | awk -F'\t' 'NF>=2{print $2}' | head -2)"
echo "  同网段随机对照（仅参考，不作断言）:"
if [ -z "${SAMPLE}" ]; then
  echo "    （ARP 表里没有可对照的其它主机）"
else
  while IFS= read -r PEER; do
    [ -z "${PEER}" ] && continue
    if nc -z -G 2 -w 2 "${PEER}" 80 2>/dev/null; then
      echo "    ${PEER}:80 ✓ 通"
    else
      echo "    ${PEER}:80 ✗ 不通"
    fi
  done <<< "${SAMPLE}"
fi
echo

# ---------- [6/6] 判定与下一步（提示性，用「判定」而非「根因」措辞） ----------
echo "[6/6] 判定与下一步"
if [ "${ARP_STATE}" != "ok" ]; then
  echo "  ✗ 电视当前不在线：请确认电视已开机，且连的是同一个 WiFi（别连访客网络）。"
  echo "    电视 → 设置 → 网络 里确认 IP，再 ./scripts/preflight.sh <电视IP> 复查。"
  exit 1
fi
if [ "${P5555}" -eq 1 ]; then
  echo "  ✓ 通道可用：TCP 5555 已通。直接跑：./scripts/deploy.sh ${TV_IP}"
  exit 0
fi
if [ "${P6088}" -eq 0 ]; then
  echo "  ⚠ 电视在线（ARP 有 MAC），但 5555 与 6088 都不通。"
  echo "    最可能是「执行命令的这个进程出站被限制」（沙箱 / 安全软件），而不是路由器或电视故障："
  echo "    连电视自己在 mDNS 里广播的 6088 都连不上，基本可排除电视侧问题。"
  echo "    下一步：在本机「终端.app」里手工复跑本脚本确认——"
  echo "      · 终端里 5555 通、这里不通 → 是执行环境限制，不是网络故障；"
  echo "      · 终端里也不通 → 再查电视 ADB 开关、以及电视和电脑是否同一 WiFi。"
  exit 1
fi
# 到这里：ARP 有 MAC、6088 通、5555 不通 → 网络没问题，是 ADB 开关没真正生效。
echo "  ✗ 电视在线、网络没问题，但 5555 不通 —— 判定为「电视的 ADB 调试开关没真正生效」。"
echo "    这台小米 S55 每次断电重启会自动关 ADB。"
echo "    去电视：设置 → 账号与安全 → ADB 调试 → 关一次再开（或断电重开后再开一次）。"
echo "    开好后 ./scripts/preflight.sh ${TV_IP} 复查，5555 显示开放再部署。"
[ -n "${TV_MAC}" ] && echo "  （参考：电视 MAC ${TV_MAC}；电视自广播 6088 通，说明网络链路正常）"
exit 1
