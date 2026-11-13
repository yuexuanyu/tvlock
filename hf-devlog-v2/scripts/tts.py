#!/usr/bin/env python3
"""用 edge-tts 生成旁白（lemo TECHNIQUE §4 的推荐做法）。

为什么用 edge-tts：中文效果自然、免费、无需本地大模型。
代价：需要网络。离线时回退到「无旁白 + 只留字幕 + 拟音 + 音乐」。

文本纪律（lemo §4）：
- 数字在 TTS 文本里写汉字（「二十六」），字幕里写数字（26）
- 每行独立成 wav，并记录时长，供时间轴使用
"""
from __future__ import annotations

import asyncio
import json
import subprocess
import sys
from pathlib import Path

VOICE = "zh-CN-YunxiNeural"      # 男声，纪录片口吻；女声 zh-CN-XiaoxiaoNeural
RATE = "-4%"                     # 稍慢，讲解类


async def one(text: str, out: Path) -> None:
    import edge_tts
    comm = edge_tts.Communicate(text, VOICE, rate=RATE)
    await comm.save(str(out))


def probe(p: Path) -> float:
    return float(subprocess.run(
        ["ffprobe", "-v", "error", "-show_entries", "format=duration",
         "-of", "csv=p=0", str(p)], capture_output=True, text=True).stdout.strip())


def main(spec_path: str, out_dir: str) -> None:
    spec = json.load(open(spec_path))
    d = Path(out_dir)
    d.mkdir(parents=True, exist_ok=True)
    rows = []
    for i, text in enumerate(spec["lines"], start=1):
        p = d / f"v{i:02d}.mp3"
        if not p.exists() or p.stat().st_size < 2000:
            asyncio.run(one(text, p))
        rows.append({"i": i, "text": text, "file": p.name, "dur": round(probe(p), 3)})
        print(f"v{i:02d} {rows[-1]['dur']:>5.2f}s {text}")
    json.dump(rows, open(d / "voice.json", "w"), ensure_ascii=False, indent=1)
    print(f"\n共 {len(rows)} 行，总时长 {sum(r['dur'] for r in rows):.1f}s")


if __name__ == "__main__":
    main(sys.argv[1], sys.argv[2])
