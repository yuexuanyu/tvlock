#!/usr/bin/env python3
"""拟音合成（foley）——按 lemo-opuscar TECHNIQUE §6 的思路，用 numpy/scipy 程序化生成。

为什么不下载音效库：① 来源与许可要逐个核对，交付物不能带不清不楚的素材；
② 我们只需要几种非常基础的拟音（点击、划过、落地、纸张、提示音），
   程序化生成反而可控（时长、力度、音高都能跟着画面调）。

信号设计原则（照 lemo 的：每个可见动作都要有声音，且材质要对）：
- click：短促高频瞬态，用于文字砸入、按钮按下
- whoosh：带通噪声扫频，用于镜头推移/转场
- thump：低频衰减正弦，用于画面砸落、重物
- paper：宽带噪声+短包络，用于卡片翻页
- ding：两个正弦音叠加，用于「答对/成功」
- riser：上行噪声+音高爬升，用于进入高潮前的推力
"""
from __future__ import annotations

import numpy as np
from scipy import signal

SR = 48000


def _env(n: int, attack: float, decay: float) -> np.ndarray:
    """指数包络：attack 秒起、decay 秒落。"""
    a = max(1, int(attack * SR))
    d = max(1, int(decay * SR))
    env = np.ones(n)
    if a < n:
        env[:a] = np.linspace(0, 1, a)
    if d < n:
        env[-d:] *= np.linspace(1, 0, d)
    return env


def _noise(n: int, seed: int = 0) -> np.ndarray:
    return np.random.default_rng(seed).normal(0, 1, n)


def click(dur: float = 0.05, freq: float = 3200, gain: float = 0.5, seed: int = 1) -> np.ndarray:
    n = int(dur * SR)
    t = np.arange(n) / SR
    tone = np.sin(2 * np.pi * freq * t) * np.exp(-t * 90)
    nz = _noise(n, seed) * np.exp(-t * 140) * 0.5
    return (tone + nz) * _env(n, 0.001, dur * 0.6) * gain


def whoosh(dur: float = 0.45, f0: float = 400, f1: float = 3500,
           gain: float = 0.35, seed: int = 2) -> np.ndarray:
    n = int(dur * SR)
    nz = _noise(n, seed)
    # 用时间可变的带通模拟扫频
    out = np.zeros(n)
    blk = max(64, n // 40)
    for i in range(0, n, blk):
        frac = i / max(1, n - 1)
        fc = f0 + (f1 - f0) * frac
        b, a = signal.butter(2, [max(80, fc * 0.7) / (SR / 2),
                                 min(SR / 2 - 100, fc * 1.4) / (SR / 2)], btype="band")
        seg = nz[i:i + blk]
        if len(seg) > 12:
            out[i:i + len(seg)] = signal.lfilter(b, a, seg)
    # 包络：中间最响
    env = np.sin(np.linspace(0, np.pi, n)) ** 2
    return out * env * gain


def thump(dur: float = 0.28, freq: float = 62, gain: float = 0.6) -> np.ndarray:
    n = int(dur * SR)
    t = np.arange(n) / SR
    f = freq * np.exp(-t * 6)          # 音高下滑，像落地
    body = np.sin(2 * np.pi * np.cumsum(f) / SR)
    return body * np.exp(-t * 14) * gain


def paper(dur: float = 0.22, gain: float = 0.22, seed: int = 3) -> np.ndarray:
    n = int(dur * SR)
    nz = _noise(n, seed)
    b, a = signal.butter(2, [1200 / (SR / 2), 7000 / (SR / 2)], btype="band")
    out = signal.lfilter(b, a, nz)
    # 纸张是「几下」而不是连续噪声
    env = np.zeros(n)
    for k in range(4):
        st = int(n * (0.05 + 0.22 * k))
        ln = int(n * 0.12)
        if st + ln < n:
            env[st:st + ln] += np.exp(-np.linspace(0, 5, ln))
    return out * env * gain


def ding(dur: float = 0.9, f1: float = 880, f2: float = 1320, gain: float = 0.35) -> np.ndarray:
    n = int(dur * SR)
    t = np.arange(n) / SR
    sig = (np.sin(2 * np.pi * f1 * t) * 0.6 + np.sin(2 * np.pi * f2 * t) * 0.4)
    return sig * np.exp(-t * 5) * gain


def riser(dur: float = 1.2, gain: float = 0.28, seed: int = 4) -> np.ndarray:
    n = int(dur * SR)
    t = np.arange(n) / SR
    nz = _noise(n, seed)
    b, a = signal.butter(2, 2000 / (SR / 2), btype="high")
    nz = signal.lfilter(b, a, nz)
    sweep = np.sin(2 * np.pi * np.cumsum(200 + 900 * (t / dur) ** 2) / SR) * 0.3
    env = (t / dur) ** 2.2
    return (nz * 0.7 + sweep) * env * gain


def write_wav(path: str, data: np.ndarray) -> None:
    import soundfile as sf
    peak = np.max(np.abs(data)) if len(data) else 1.0
    if peak > 0:
        data = data / peak * 0.85
    sf.write(path, data.astype(np.float32), SR, subtype="FLOAT")


def build(track_len_s: float, events: list[tuple[float, str, float]], out: str) -> None:
    """events: [(秒, 类型, 增益)]，类型取 click/whoosh/thump/paper/ding/riser。"""
    n = int(track_len_s * SR) + SR
    buf = np.zeros(n)
    cache: dict[tuple[str, float], np.ndarray] = {}
    for at, kind, gain in events:
        key = (kind, round(gain, 2))
        if key not in cache:
            gen = {"click": click, "whoosh": whoosh, "thump": thump,
                   "paper": paper, "ding": ding, "riser": riser}[kind]
            cache[key] = gen(gain=gain)
        s = cache[key]
        i = int(at * SR)
        end = min(n, i + len(s))
        if i < 0:
            continue
        buf[i:end] += s[:end - i]
    write_wav(out, buf)
    print(f"foley: {len(events)} 个事件 → {out}")


if __name__ == "__main__":
    import json, sys
    spec = json.load(open(sys.argv[1]))
    build(spec["duration"], [tuple(e) for e in spec["events"]], sys.argv[2])
