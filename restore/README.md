# 还原依据（装机前存证）

这一目录是"能不能干净还原到装机前"的凭据，**不要删**。

| 文件 | 内容 |
|---|---|
| `packages-disabled-by-us.txt` | 本产品停用的 19 个包（9 遥测/广告推送 + 8 预装 + 2 清理工具箱/待机屏保广告）。全部只 `disable-user`，从未卸载 |
| `packages-keep-disabled.txt` | 动手前就已是停用状态的 2 个包，**还原时绝不能误开** |
| `settings-original.txt` | 装机前 3 个动画缩放原值 |
| `evidence/` | 原始存证：`debloat.txt`、batch1/2/3、3 份 `recovery-*.json`（逐条记录原始状态为 enabled）、`probe_raw.txt` 全量包列表、`getprop.txt`、`settings_secure.txt`、`third_party.txt`、`home.txt` |
| `state/` | 每次执行 `deploy.sh` 自动生成的装机前快照，按 `IP-时间戳.txt` 命名。换机型/固件时以最新快照核对，不照抄样机清单 |

适用机型：小米电视 S55 / L55M9-S / MiTV-MFTR0 / 固件 V816.0.32.0.RFTMBTV。
**换机型必须重新存证再动手**：同型号不同固件的包名会变（历史已踩过这个坑）。

## 用法

```bash
# 完整还原：原厂桌面 + 19 个包（广告与预装全回来）+ 动画设置 + 卸载守护应用 + 重启
./scripts/restore.sh 192.168.1.185 --full --reboot

# 只恢复桌面、保留去广告状态与守护应用
./scripts/restore.sh 192.168.1.185

# 完整还原但保留守护应用（便于二次激活）
./scripts/restore.sh 192.168.1.185 --full --keep-app
```

脚本结束会打印还原回执：当前 HOME、仍停用的包列表。`--full` 后应只剩 `packages-keep-disabled.txt` 里那 2 个包。

> 完整还原需要一次 ADB 通道（或家长在设置里手动启用）。这台机器每次真重启会自动关 ADB，所以需要时请先开一次。
> 详见 `docs/08-授权与完整还原规格.md` 第五节。
