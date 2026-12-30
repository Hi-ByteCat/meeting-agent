"""
语音识别评测指标

段落统一格式：{"speaker": 说话人, "start": 开始秒数, "text": 文字}

1. CER（字错率）：所有句子按开始时间拼成一整段再比对。
   缺点：多人同时说话时，叠在一起的几句话谁先谁后，标注和识别结果很容易不一致，
   顺序一乱就会被算成大量错误，所以多人会议的 CER 会被高估。
2. cpCER（concatenated minimum-permutation CER，M2MeT 挑战赛用的指标）：
   每个说话人的话各自拼起来，再找"标注说话人 ↔ 识别说话人"的最佳对应（匈牙利算法），
   用对应后的总编辑距离除以总字数。不受不同人之间的先后顺序影响，
   但说话人分错了也会算错，所以它同时考察"识别对了没有"和"是谁说的"。
3. 术语识别率：会议里的专有名词（品牌、机构、专业术语）识别对了多少。
   这些词字数少，在 CER 里几乎看不出来，但写错了对摘要和检索的影响最大。
"""
import numpy as np
from rapidfuzz.distance import Levenshtein
from scipy.optimize import linear_sum_assignment

from alimeeting import normalize


def concat(segs: list[dict]) -> str:
    return "".join(normalize(s["text"]) for s in sorted(segs, key=lambda s: s["start"]))


def by_speaker(segs: list[dict]) -> dict[str, str]:
    groups: dict[str, list[dict]] = {}
    for s in segs:
        groups.setdefault(str(s["speaker"]), []).append(s)
    return {k: concat(v) for k, v in groups.items()}


def cer(ref_segs: list[dict], hyp_segs: list[dict]) -> tuple[int, int]:
    """返回 (编辑距离, 标准答案字数)。多场会议汇总时把两项分别相加再相除（按字数加权）"""
    ref = concat(ref_segs)
    return Levenshtein.distance(ref, concat(hyp_segs)), len(ref)


def speaker_mapping(ref_segs: list[dict], hyp_segs: list[dict]) -> tuple[int, int, dict[str, str | None]]:
    """cpCER：返回 (编辑距离, 字数, {标注说话人: 对应的识别说话人})。

    说话人数不一样多时，用空字符串补齐成方阵：
    标注说话人对应到"空" = 他的话全被漏掉（全部算删除）；
    识别出多余的说话人对应到"空" = 他的话全是多出来的（全部算插入）。
    """
    ref, hyp = by_speaker(ref_segs), by_speaker(hyp_segs)
    rk, hk = list(ref), list(hyp)
    n = max(len(rk), len(hk))
    cost = np.zeros((n, n), dtype=np.int64)
    for i in range(n):
        for j in range(n):
            cost[i, j] = Levenshtein.distance(ref[rk[i]] if i < len(rk) else "",
                                              hyp[hk[j]] if j < len(hk) else "")
    rows, cols = linear_sum_assignment(cost)
    mapping = {rk[i]: (hk[j] if j < len(hk) else None) for i, j in zip(rows, cols) if i < len(rk)}
    return int(cost[rows, cols].sum()), sum(len(v) for v in ref.values()), mapping


def term_stats(ref_segs: list[dict], hyp_segs: list[dict], terms: list[str]) -> tuple[int, int, int]:
    """返回 (识别对的次数, 标注中出现的次数, 误报次数)。

    逐个术语统计出现次数：识别对 = min(标注次数, 识别次数)；
    误报 = 识别结果里比标注多出来的次数（热词加得太猛，会把发音相近的普通词也"纠正"成术语）。
    """
    ref, hyp = concat(ref_segs), concat(hyp_segs)
    hit = total = false = 0
    for t in {normalize(t) for t in terms}:
        rc, hc = ref.count(t), hyp.count(t)
        hit += min(rc, hc)
        total += rc
        false += max(0, hc - rc)
    return hit, total, false
