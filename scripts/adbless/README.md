# 无 adb 二进制时的备选通道

`tv.py` 是一个纯 Python 的 ADB-over-TCP 客户端（`adb_shell`），不需要系统的 adb 可执行文件。
用途：macOS 弹「本地网络」隐私权限导致 adb 连不上、或现场电脑没装 platform-tools。

## 准备（只需一次）

```bash
cd scripts/adbless
python3 -m venv venv
./venv/bin/pip install -r requirements.txt
export TV_HOST=192.168.3.116        # 或 192.168.3.116:5555
```

## 常用

```bash
./venv/bin/python tv.py --probe                       # 连通性 + 机型 / Android 版本
./venv/bin/python tv.py 'pm list packages'           # 跑一条 shell 命令
./venv/bin/python tv.py --batch < commands.txt       # 一命令一行，共用一条连接
./venv/bin/python tv.py --push local.apk /data/local/tmp/x.apk   # 小文件
./venv/bin/python tv.py --screenshot shot.png        # 截屏
./venv/bin/python tv.py --reboot
```

大文件（APK 约 1 MB）用 `b64push.py` 分块传，远端 md5 校验通过才落到目标路径：

```bash
./venv/bin/python b64push.py ../../apk/KioskLauncher-g31.apk /data/local/tmp/g31.apk
./venv/bin/python tv.py 'pm install -r /data/local/tmp/g31.apk'
```

其余授权、`pm disable-user`、广播复位等命令与 `scripts/deploy.sh` 里的一致，逐条用 `tv.py '<命令>'` 执行即可。

> `ro.adb.secure=0` 的机器全程不弹授权窗。收工后仍要关掉电视上的 ADB 调试开关。
