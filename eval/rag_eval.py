"""
RAG 检索评测：对比 BM25 / 向量 / 混合 / 混合+重排序 四种检索方式。

  python eval/rag_eval.py [--scope global|meeting] [--k 5]

指标（面试会问怎么评估 RAG）：
  - Hit@k：前 k 条里至少有一条相关片段的问题占比（召回能力）
  - MRR：第一条相关片段排名的倒数的平均值（排得靠不靠前；第 1 名得 1 分，第 2 名 0.5，没找到 0）
  scope=global：在全部会议里检索（更难，要排除另一场会议的干扰）；scope=meeting：限定在对应会议里检索

另外统计"可回答 / 不可回答"问题的最高精排分数，用来确定拒答阈值。
"""
import argparse
import json
import statistics
import time
import urllib.parse
import urllib.request
from pathlib import Path

BASE = "http://127.0.0.1:18600"
MODES = ["BM25", "VECTOR", "HYBRID", "HYBRID_RERANK"]


def get(path, **params):
    url = BASE + path + ("?" + urllib.parse.urlencode(params) if params else "")
    with urllib.request.urlopen(url, timeout=60) as r:
        return json.load(r)["data"]


def meeting_ids():
    """会议标题 → id（标题里带 AliMeeting 会话名，如 R8001_M8004_MS801）"""
    ids = {}
    for m in get("/api/meetings", page=1, size=100)["records"]:
        for key in ("R8001", "R8009"):
            if key in m["title"] or key in (m.get("originalFilename") or ""):
                ids[key] = m["id"]
    return ids


def first_relevant_rank(hits, meeting_id, gold):
    gold = set(gold)
    for i, h in enumerate(hits, 1):
        d = h["doc"]
        if d["meeting_id"] == meeting_id and gold & set(d.get("refs") or []):
            return i
    return None


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--scope", default="global", choices=["global", "meeting"])
    ap.add_argument("--k", type=int, default=5)
    args = ap.parse_args()

    data = json.loads((Path(__file__).parent / "rag_questions.json").read_text(encoding="utf-8"))
    ids = meeting_ids()
    print(f"会议：{ids}，范围：{args.scope}，k={args.k}，问题数：{len(data['answerable'])}\n")

    print(f"{'检索方式':<15}{'Hit@1':>8}{'Hit@3':>8}{'Hit@' + str(args.k):>8}{'MRR':>8}{'平均耗时':>10}")
    misses = {}
    for mode in MODES:
        ranks, cost = [], []
        for item in data["answerable"]:
            mid = ids[item["meeting"]]
            params = {"q": item["q"], "mode": mode, "k": args.k}
            if args.scope == "meeting":
                params["meetingId"] = mid
            t = time.time()
            hits = get("/api/rag/search", **params)
            cost.append(time.time() - t)
            r = first_relevant_rank(hits, mid, item["gold"])
            ranks.append(r)
            if r is None:
                misses.setdefault(mode, []).append(item["q"])
        n = len(ranks)
        hit = lambda k: sum(1 for r in ranks if r and r <= k) / n
        mrr = sum(1 / r for r in ranks if r) / n
        print(f"{mode:<15}{hit(1):>8.1%}{hit(3):>8.1%}{hit(args.k):>8.1%}{mrr:>8.3f}{statistics.mean(cost) * 1000:>8.0f}ms")

    for mode, qs in misses.items():
        print(f"\n{mode} 未命中（{len(qs)}）：" + "；".join(qs))

    # 拒答阈值：看两类问题的最高精排分数分布
    def top_score(q):
        hits = get("/api/rag/search", q=q, mode="HYBRID_RERANK", k=1)
        return hits[0]["score"] if hits else 0.0

    pos = sorted(top_score(i["q"]) for i in data["answerable"])
    neg = sorted(top_score(q) for q in data["unanswerable"])
    print(f"\n可回答问题的最高精排分：最低 {pos[0]:.3f}，中位数 {statistics.median(pos):.3f}")
    print("  最低的 5 个：" + "、".join(f"{s:.3f}" for s in pos[:5]))
    print(f"不可回答问题的最高精排分：" + "、".join(f"{s:.3f}" for s in neg))


if __name__ == "__main__":
    main()
