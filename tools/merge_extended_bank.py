#!/usr/bin/env python3
"""把 /sdcard/question-bank 的扩展格式（stage + 学段内年级）合并进 App 的题库。

映射：PRIMARY→level 1；JUNIOR→1+g（2..4）；SENIOR→4+g（5..7）；UNIVERSITY→8。
只取字段齐全、选项 4 个（带 A.–D. 前缀）、答案字母合法的题目；按题干去重。
"""
import json, sys

SRC = "/sdcard/question-bank/data/processed/all_candidates_d2plus.jsonl"
DST = "app/src/edu/assets/question_bank.json"

def level_of(stage, g):
    try: g = int(g)
    except: g = 0
    if stage == "PRIMARY": return 1
    if stage == "JUNIOR": return min(4, max(2, 1 + g)) if g else 2
    if stage == "SENIOR": return min(7, max(5, 4 + g)) if g else 5
    if stage == "UNIVERSITY": return 8
    return None

def valid(o):
    q = (o.get("q") or "").strip()
    if not q: return False
    opts = o.get("o")
    if not isinstance(opts, list) or len(opts) != 4: return False
    for i, s in enumerate(opts):
        if not isinstance(s, str) or not s.startswith("ABCD"[i] + "."): return False
    a = (o.get("a") or "").upper()
    if not a or any(c not in "ABCD" for c in a): return False
    d = o.get("d")
    if d not in (1, 2, 3): return False
    return True

bank = json.load(open(DST, encoding="utf-8"))
seen = {(x.get("q") or "").strip() for x in bank}
added = skipped = 0
for line in open(SRC, encoding="utf-8"):
    line = line.strip()
    if not line: continue
    try: o = json.loads(line)
    except Exception: skipped += 1; continue
    if not valid(o): skipped += 1; continue
    lv = level_of(o.get("stage"), o.get("g"))
    if lv is None: skipped += 1; continue
    q = o["q"].strip()
    if q in seen: skipped += 1; continue
    seen.add(q)
    bank.append({
        "g": lv,
        "sem": o.get("sem", 0) if o.get("sem") in (0, 1, 2) else 0,
        "s": o.get("s", "数学"),
        "st": o.get("st", "ALL") if o.get("st") in ("ALL", "SCIENCE", "HUMANITIES") else "ALL",
        "t": o.get("t") or o.get("s", ""),
        "d": o["d"],
        "q": q,
        "o": o["o"],
        "a": o["a"].upper(),
        "e": o.get("e", ""),
        "src": o.get("src", "extended"),
    })
    added += 1

json.dump(bank, open(DST, "w", encoding="utf-8"), ensure_ascii=False, separators=(",", ":"))
print(f"原有 {len(bank)-added} 条，新增 {added} 条，跳过 {skipped} 条，合计 {len(bank)} 条")
