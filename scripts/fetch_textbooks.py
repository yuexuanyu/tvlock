#!/usr/bin/env python3
"""从国家中小学智慧教育平台官方 CDN 下载教材 PDF。

用法：
    python3 scripts/fetch_textbooks.py                 # 下载人教/苏教/沪教 小学语数英
    python3 scripts/fetch_textbooks.py --grade 二年级  # 只下一册
    python3 scripts/fetch_textbooks.py --list          # 只列清单不下载

原理（不需要爬网页、没有反爬）：
    1. 索引 https://s-file-1.ykt.cbern.com.cn/zxx/ndrs/resources/tch_material/version/data_version.json
       → 返回 part_100~103.json 四个分片地址，合计 3565 本教材元数据
    2. 单本详情 .../tch_material/details/{rid}.json
       → provider_list[0].name 是出版社，ti_items[].ti_storages[0] 是 PDF 直链
    3. 下载必须带 Range: bytes=0- 头，否则 403 AccessDenied（r1 可用，r2/r3 返回 401）

版权：平台给个人教学学习使用，不得分发、不得售卖。
"""
import argparse
import json
import os
import re
import sys
import urllib.parse
import urllib.request

INDEX = ("https://s-file-1.ykt.cbern.com.cn/zxx/ndrs/resources/"
         "tch_material/version/data_version.json")
DETAIL = ("https://s-file-1.ykt.cbern.com.cn/zxx/ndrv2/resources/"
          "tch_material/details/{rid}.json")
UA = ("Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
      "(KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36")
HEADERS = {"User-Agent": UA, "Referer": "https://basic.smartedu.cn/"}

WANT_PUB = ["人民教育出版社", "江苏凤凰教育出版社", "上海教育出版社"]
GRADES = ["一年级", "二年级", "三年级", "四年级", "五年级", "六年级"]
SUBJECTS = ["语文", "数学", "英语"]
SKIP = ["盲校", "聋校", "培智", "生活语文", "生活数学", "生活英语",
        "五•四", "五四", "高中", "初中", "七年级", "八年级", "九年级"]


def _get(url, timeout=60, extra=None):
    h = dict(HEADERS)
    if extra:
        h.update(extra)
    req = urllib.request.Request(url, headers=h)
    return urllib.request.urlopen(req, timeout=timeout)


def _json(url, timeout=60):
    with _get(url, timeout) as r:
        return json.loads(r.read().decode("utf-8"))


def load_catalog():
    """拉全部教材元数据（3565 条）。"""
    idx = _json(INDEX)
    items = []
    for part in (idx.get("urls") or "").split(","):
        part = part.strip()
        if not part:
            continue
        try:
            data = _json(part, timeout=120)
            if isinstance(data, list):
                items.extend(data)
        except Exception as e:
            print("  分片失败 %s: %s" % (part.split("/")[-1], str(e)[:60]),
                  file=sys.stderr)
    return items


def title_of(it):
    return (it.get("global_title") or {}).get("zh-CN", "")


def resolve(items, grades=None):
    """筛出目标教材 → [(科目, 出版社, 年级, 册次, PDF直链, rid)]。"""
    out, seen = [], set()
    for it in items:
        t = title_of(it)
        if not any(g in t for g in GRADES):
            continue
        if any(k in t for k in SKIP):
            continue
        subj = next((s for s in SUBJECTS if s in t), None)
        if not subj:
            continue
        grade = next((g for g in GRADES if g in t), "")
        vol = "上册" if "上册" in t else ("下册" if "下册" in t else "")
        if not grade or not vol:
            continue
        if grades and grade not in grades:
            continue
        try:
            d = _json(DETAIL.format(rid=it["id"]))
        except Exception:
            continue
        pubs = d.get("provider_list") or []
        pub = pubs[0].get("name") if pubs else ""
        if not any(w in pub for w in WANT_PUB):
            continue
        pdf = None
        for x in (d.get("ti_items") or []):
            if (x.get("ti_storage") or "").endswith(".pdf"):
                url = (x.get("ti_storages") or [None])[0]
                # r2/r3 返回 401，只用 r1
                if url and "-private" in url:
                    url = url.replace("r2-ndr", "r1-ndr").replace("r3-ndr", "r1-ndr")
                pdf = url
        if not pdf:
            continue
        key = (subj, pub, grade, vol)
        if key in seen:
            continue
        seen.add(key)
        out.append((subj, pub, grade, vol, pdf, it["id"]))
    return out


def short_pub(pub):
    if "人民教育" in pub:
        return "人教版"
    if "江苏凤凰" in pub:
        return "苏教版"
    if "上海教育" in pub:
        return "沪教版"
    return re.sub(r"出版社$", "", pub)


def download(books, outdir):
    os.makedirs(outdir, exist_ok=True)
    ok = fail = 0
    for subj, pub, grade, vol, url, _rid in books:
        d = os.path.join(outdir, short_pub(pub), subj)
        os.makedirs(d, exist_ok=True)
        path = os.path.join(d, grade + vol + ".pdf")
        if os.path.exists(path) and os.path.getsize(path) > 1_000_000:
            print("  跳过 %s（已存在）" % path)
            ok += 1
            continue
        try:
            # 关键：必须带 Range 头，否则 403
            with _get(url, timeout=600, extra={"Range": "bytes=0-"}) as r:
                with open(path, "wb") as f:
                    while True:
                        chunk = r.read(1 << 20)
                        if not chunk:
                            break
                        f.write(chunk)
            size = os.path.getsize(path) / 1e6
            print("  ✓ %s  %.1fMB" % (path, size))
            ok += 1
        except Exception as e:
            print("  ✗ %s  %s" % (path, str(e)[:70]))
            fail += 1
    return ok, fail


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--grade", action="append",
                    help="只下这个年级，如 --grade 二年级（可多次）")
    ap.add_argument("--out", default="教学资料", help="输出目录")
    ap.add_argument("--list", action="store_true", help="只列清单不下载")
    a = ap.parse_args()

    print("读取官方教材索引…")
    items = load_catalog()
    print("  共 %d 条教材元数据" % len(items))

    print("核对出版社（人教 / 江苏凤凰 / 上海教育）…")
    books = resolve(items, a.grade)
    print("  命中 %d 本\n" % len(books))

    for subj, pub, grade, vol, _u, _r in sorted(books, key=lambda x: (x[0], x[2], x[3])):
        print("  %-3s %-12s %s%s" % (subj, short_pub(pub), grade, vol))

    if a.list:
        return 0
    if not books:
        print("\n没找到目标教材。")
        return 1

    print("\n开始下载…")
    ok, fail = download(books, a.out)
    print("\n完成 %d 本，失败 %d 本" % (ok, fail))
    print("提示：教材仅供个人教学学习，不得分发或售卖。")
    return 0 if fail == 0 else 2


if __name__ == "__main__":
    sys.exit(main())
