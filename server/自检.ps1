# 电视看护服务端 · 部署后自检
#
#   .\自检.ps1                              # 检查本机
#   .\自检.ps1 -Url https://tv.xxx.com      # 检查公网地址
#
# 如果提示「禁止运行脚本」，先执行一次：
#   Set-ExecutionPolicy -Scope Process -ExecutionPolicy Bypass
#
# 它只做只读检查，不改任何数据、不创建账号。

param(
    [string]$Url = "http://127.0.0.1:8099"
)

$ErrorActionPreference = "Stop"
$ok = 0
$bad = 0

function Pass($msg) { Write-Host "  [OK]   $msg" -ForegroundColor Green; $script:ok++ }
function Fail($msg) { Write-Host "  [X]    $msg" -ForegroundColor Red;   $script:bad++ }

Write-Host ""
Write-Host "检查目标：$Url"
Write-Host "--------------------------------------------"

# 1) 健康检查
try {
    $r = Invoke-RestMethod -Uri "$Url/health" -TimeoutSec 8
    if ($r.ok -eq $true) { Pass "服务在跑（/health 返回 ok）" }
    else { Fail "服务返回了，但 ok 不是 true：$($r | ConvertTo-Json -Compress)" }
} catch {
    Fail "连不上 /health：$($_.Exception.Message)"
    Write-Host ""
    Write-Host "排查顺序：" -ForegroundColor Yellow
    Write-Host "  1. docker compose ps 看容器是不是 Up (healthy)"
    Write-Host "  2. docker compose logs --tail 30 看有没有报错"
    Write-Host "  3. 公网地址的话，隧道进程还在不在（tailscale funnel / cloudflared）"
    Write-Host ""
    exit 1
}

# 2) 首页能打开，并且是登录页或注册页
try {
    $page = Invoke-WebRequest -Uri $Url -TimeoutSec 8 -UseBasicParsing
    if ($page.StatusCode -ne 200) {
        Fail "首页返回 $($page.StatusCode)"
    } elseif ($page.Content -match "创建账号") {
        Pass "首页正常（还没有账号，显示「创建账号」）"
    } elseif ($page.Content -match "登录") {
        Pass "首页正常（显示登录页）"
    } else {
        Fail "首页内容不对，可能连到了别的服务"
    }
} catch {
    Fail "首页打不开：$($_.Exception.Message)"
}

# 3) 绑定页要求先登录（未登录应跳转到首页，而不是直接给出表单）
try {
    $b = Invoke-WebRequest -Uri "$Url/bind" -TimeoutSec 8 -UseBasicParsing -MaximumRedirection 0
    if ($b.StatusCode -eq 200) { Fail "未登录也能打开 /bind，权限可能有问题" }
} catch {
    $code = $_.Exception.Response.StatusCode.value__
    if ($code -eq 303 -or $code -eq 302 -or $code -eq 301) { Pass "未登录访问 /bind 会跳转（权限正常）" }
    else { Fail "访问 /bind 返回了意外状态：$code" }
}

# 4) 设备接口应当拒绝空请求
try {
    Invoke-WebRequest -Uri "$Url/api/v1/poll" -Method POST -Body "{}" `
        -ContentType "application/json" -TimeoutSec 8 -UseBasicParsing | Out-Null
    Fail "空请求竟然被设备接口接受了，鉴权可能失效"
} catch {
    $code = $_.Exception.Response.StatusCode.value__
    if ($code -eq 401 -or $code -eq 400) { Pass "设备接口拒绝未签名请求（鉴权正常）" }
    else { Fail "设备接口返回了意外状态：$code" }
}

Write-Host "--------------------------------------------"
if ($bad -eq 0) {
    Write-Host "自检通过：$ok 项" -ForegroundColor Green
    Write-Host ""
    Write-Host "下一步："
    Write-Host "  1. 电视上配置服务器地址（README-部署.md 第 5 节）"
    Write-Host "  2. 手机打开 $Url ，注册账号并输入电视上的 6 位绑定码"
    exit 0
} else {
    Write-Host "有 $bad 项不通过，请按上面的提示排查" -ForegroundColor Red
    exit 1
}
