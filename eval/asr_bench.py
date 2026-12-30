"""
转写质量评测：AliMeeting Eval 全部 8 场会议（远场第 1 声道）

在 meeting-asr 环境里、项目根目录下运行：
  python eval/asr_bench.py prepare              # 准备 8 场会议的单声道音频和标准答案
  python eval/asr_bench.py terms-draft          # 大模型从【标准答案】里起草术语表 → 人工核对后存为 eval/asr_terms.json
  python eval/asr_bench.py run base             # 不加热词
  python eval/asr_bench.py run self             # 两遍识别：大模型从第一遍结果里提取术语，作为热词再识别一遍
  python eval/asr_bench.py run oracle           # 用人工术语表当热词（理论上限，只用于对比）
  python eval/asr_bench.py run base-spk         # 加 -spk：告诉模型参会人数（上传时由用户填写）
  ASR_URL=http://127.0.0.1:18611 python eval/asr_bench.py run nano.base-spk   # nano. 开头：用 Fun-ASR-Nano 服务
  python eval/asr_bench.py correct base naive   # 大模型"纠错 + 润色"（不加约束）
  python eval/asr_bench.py correct base strict  # 大模型只改错字（严格提示词）；报告里另算一行"再加代码防护"
  python eval/asr_bench.py report               # 汇总所有结果

结果缓存在 data/eval/asr/<配置名>/<会议>.json，已有的不会重跑（删掉文件即可重跑）。
"""
import json
import os
import sys
import threading
import time
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

import requests
from rapidfuzz.distance import Levenshtein

import alimeeting
from alimeeting import normalize, parse_textgrid, textgrid_of
from asr_metrics import cer, speaker_mapping, term_stats, by_speaker

ROOT = alimeeting.ROOT
OUT = ROOT / "data/eval/asr"
TERMS_FILE = ROOT / "eval/asr_terms.json"
SELF_TERMS = OUT / "self_terms.json"
ASR_URL = os.getenv("ASR_URL", "http://127.0.0.1:18610")
CHUNK = 40          # 纠错时每次发给大模型的句子数
MAX_HOTWORDS = 30   # 热词太多会互相干扰，还会把普通词误纠成热词


# ---------------- 大模型调用（OpenAI 兼容协议，和后端用同一份 .env） ----------------

def _env() -> dict:
    env = {}
    f = ROOT / ".env"
    if f.exists():
        for line in f.read_text(encoding="utf-8").splitlines():
            if "=" in line and not line.lstrip().startswith("#"):
                k, v = line.split("=", 1)
                env[k.strip()] = v.strip().strip("'\"")
    env.update(os.environ)
    return env


ENV = _env()
LLM_BASE = ENV.get("LLM_BASE_URL", "https://api.deepseek.com").rstrip("/")
LLM_MODEL = ENV.get("LLM_MODEL", "deepseek-chat")
usage = {"prompt": 0, "completion": 0, "calls": 0}
usage_lock = threading.Lock()


def llm_json(system: str, user: str) -> dict:
    """调用大模型并要求返回 JSON；网络错误或 JSON 不合法时最多重试 4 次。
    注意：DeepSeek 的 JSON 模式要求提示词里出现"json"这个词，否则直接返回 400"""
    last = None
    for attempt in range(4):
        try:
            r = requests.post(f"{LLM_BASE}/chat/completions", timeout=300,
                              headers={"Authorization": f"Bearer {ENV['LLM_API_KEY']}"},
                              json={"model": LLM_MODEL, "temperature": 0,
                                    "response_format": {"type": "json_object"},
                                    "messages": [{"role": "system", "content": system},
                                                 {"role": "user", "content": user}]})
            r.raise_for_status()
            data = r.json()
            with usage_lock:
                usage["prompt"] += data["usage"]["prompt_tokens"]
                usage["completion"] += data["usage"]["completion_tokens"]
                usage["calls"] += 1
            return json.loads(data["choices"][0]["message"]["content"])
        except (requests.RequestException, ValueError, KeyError) as e:
            # 只记录状态码和错误类型：响应体里可能回显请求头，不能原样打印
            status = getattr(getattr(e, "response", None), "status_code", None)
            last = f"{type(e).__name__}{f' HTTP {status}' if status else ''}"
            if status in (400, 401, 402, 403):
                break  # 请求本身有问题（参数、余额、权限），重试没有用
            time.sleep(2 ** attempt)
    raise RuntimeError(f"大模型调用失败：{last}")


# ---------------- 数据 ----------------

def sessions() -> list[str]:
    return sorted(p.stem for p in (alimeeting.FAR / "audio_dir").glob("*.wav"))


def wav_of(session: str) -> Path:
    return alimeeting.OUT / f"{session}_ch0.wav"


def ref_of(session: str) -> list[dict]:
    return parse_textgrid(textgrid_of(session))


def transcript_text(segs: list[dict], limit: int = 30000) -> str:
    text = "\n".join(f"{s['speaker']}: {s['text']}" for s in sorted(segs, key=lambda s: s["start"]))
    return text[:limit]


def load(name: str, session: str) -> dict | None:
    f = OUT / name / f"{session}.json"
    return json.loads(f.read_text(encoding="utf-8")) if f.exists() else None


def save(name: str, session: str, data: dict) -> None:
    (OUT / name).mkdir(parents=True, exist_ok=True)
    (OUT / name / f"{session}.json").write_text(json.dumps(data, ensure_ascii=False, indent=1), encoding="utf-8")


# ---------------- 术语表 ----------------

TERMS_DRAFT_PROMPT = """下面是一场多人会议的人工转写。请列出会议中出现的专有名词和领域术语：
品牌、产品、机构、地名、人名、政策名称、专业术语、活动名称等——这些词被语音识别写错，会直接影响对会议内容的理解。
要求：1. 必须是原文中逐字出现过的写法；2. 每个 2 到 8 个字；3. 不要"今天""问题""价格"这类日常词；
4. 按重要程度排序，最多 30 个。输出 JSON：{"terms": ["...", "..."]}"""

SELF_TERMS_PROMPT = """下面是一场多人会议的【语音识别结果】，里面可能有同音字、近音字错误。
请先判断会议的主题和领域，再列出会议中出现的专有名词和领域术语（品牌、产品、机构、地名、人名、政策名称、专业术语等）的正确写法，
它们会作为"热词"提供给语音识别模型，让它在第二遍识别时更容易写对这些词。
要求：1. 只列确实在会议里出现过的词，不要联想会议里没说过的词；
2. 如果识别结果里某个词明显是术语的同音误写，输出它的正确写法；
3. 每个 2 到 8 个字，不要日常词，最多 30 个。
输出 JSON：{"topic": "一句话概括会议主题", "terms": ["...", "..."]}"""


def terms_draft() -> None:
    out = {}
    for s in sessions():
        ref = ref_of(s)
        ref_norm = normalize("".join(x["text"] for x in ref))
        terms = llm_json(TERMS_DRAFT_PROMPT, transcript_text(ref)).get("terms", [])
        out[s] = [t for t in dict.fromkeys(terms) if normalize(t) and normalize(t) in ref_norm]
        print(f"{s}: {len(out[s])} 个 —— {' '.join(out[s])}")
    f = OUT / "terms_draft.json"
    f.parent.mkdir(parents=True, exist_ok=True)
    f.write_text(json.dumps(out, ensure_ascii=False, indent=1), encoding="utf-8")
    print(f"草稿已写入 {f}，人工核对后存为 {TERMS_FILE}")


def self_terms(session: str) -> list[str]:
    """两遍识别的第一步：从第一遍（无热词）结果里提取术语。不看标准答案，线上也能这么做"""
    cache = json.loads(SELF_TERMS.read_text(encoding="utf-8")) if SELF_TERMS.exists() else {}
    if session not in cache:
        base = load("base", session)
        if base is None:
            sys.exit("请先运行 run base")
        res = llm_json(SELF_TERMS_PROMPT, transcript_text(base["segments"]))
        cache[session] = {"topic": res.get("topic", ""), "terms": list(dict.fromkeys(res.get("terms", [])))}
        SELF_TERMS.write_text(json.dumps(cache, ensure_ascii=False, indent=1), encoding="utf-8")
    return cache[session]["terms"]


def oracle_terms() -> dict[str, list[str]]:
    if not TERMS_FILE.exists():
        sys.exit(f"缺少 {TERMS_FILE}：先运行 terms-draft 并人工核对")
    return json.loads(TERMS_FILE.read_text(encoding="utf-8"))


# ---------------- 识别 ----------------

def run(name: str) -> None:
    model = requests.get(f"{ASR_URL}/health", timeout=10).json().get("model", "paraformer")
    if (model == "nano") != name.startswith("nano."):
        sys.exit(f"{ASR_URL} 上跑的是 {model}，和配置名 {name} 不一致（nano. 开头的配置要用 Nano 服务）")
    for s in sessions():
        if load(name, s):
            print(f"{name}/{s} 已有结果，跳过")
            continue
        # 配置名：[nano.]热词来源[-spk]，比如 nano.self-spk = Fun-ASR-Nano + 两遍识别的热词 + 告诉模型参会人数
        # （self 的热词都从 Paraformer 第一遍结果 base 里提取，两个模型用同一份，便于对比）
        source, _, suffix = name.removeprefix("nano.").partition("-")
        hotwords = {"base": lambda: [], "self": lambda: self_terms(s), "oracle": lambda: oracle_terms()[s]}[source]()
        hotwords = hotwords[:MAX_HOTWORDS]
        speaker_num = len({x["speaker"] for x in ref_of(s)}) if suffix == "spk" else None
        r = requests.post(f"{ASR_URL}/transcribe", timeout=3600,
                          json={"path": str(wav_of(s)), "hotwords": " ".join(hotwords), "speaker_num": speaker_num})
        r.raise_for_status()
        res = r.json()
        segs = [{"id": i, "speaker": x["speaker"], "start": x["start_ms"] / 1000, "end": x["end_ms"] / 1000,
                 "text": x["text"]} for i, x in enumerate(res["segments"])]
        save(name, s, {"session": s, "hotwords": hotwords, "speaker_num": speaker_num, "segments": segs,
                       "duration_sec": res["duration_sec"], "elapsed_sec": res["elapsed_sec"]})
        print(f"{name}/{s}: {len(segs)} 句，时长 {res['duration_sec']:.0f}s，耗时 {res['elapsed_sec']:.0f}s，热词 {len(hotwords)} 个")


# ---------------- 大模型纠错 ----------------

STRICT_PROMPT = """你是会议转写的校对员。输入是一场多人会议远场录音的语音识别结果，每行一句，格式为：编号|说话人|文本。
你的任务【只有一个】：改正语音识别造成的错字——同音字、近音字、专有名词或术语写错。
必须遵守：
1. 保留口语原貌：语气词（嗯、啊、呃、哦）、重复、口头禅、儿化音、不通顺的句子，一律不改；
2. 不增加、不删除内容，不改写句式，不调整语序；
3. 数字保持汉字写法，不要改成阿拉伯数字；
4. 没有把握就不改。宁可漏改，不要改错。
以 JSON 格式只输出有修改的句子（给出改正后的整句）：{"corrections": [{"id": 编号, "text": "改正后的整句"}]}；都不需要改就输出 {"corrections": []}。"""

NAIVE_PROMPT = """你是会议记录员。输入是一场多人会议的语音识别结果，每行一句，格式为：编号|说话人|文本。
请对内容进行纠错和润色：修正错别字和语病，使句子通顺易读。
以 JSON 格式只输出有修改的句子（给出修改后的整句）：{"corrections": [{"id": 编号, "text": "修改后的整句"}]}；都不需要改就输出 {"corrections": []}。"""


def guard(before: str, after: str) -> str | None:
    """代码层防护：返回拒绝原因，None 表示通过。

    提示词只是"请求"，模型不一定照做，所以在代码里再卡一道：
    纠错应该是小修小补，一句话改动超过 30%（短句至少允许改 2 个字），就当作改写，拒绝。
    """
    b, a = normalize(before), normalize(after)
    if not a:
        return "改成了空句"
    if Levenshtein.distance(b, a) > max(2, 0.3 * len(b)):
        return "改动过大"
    return None


def correct(src: str, mode: str) -> None:
    prompt = {"naive": NAIVE_PROMPT, "strict": STRICT_PROMPT}[mode]
    name = f"{src}+{mode}"
    glossary_note = ""
    for s in sessions():
        if load(name, s):
            print(f"{name}/{s} 已有结果，跳过")
            continue
        data = load(src, s)
        if data is None:
            sys.exit(f"请先运行 run {src}")
        # 术语表只用"从识别结果里提取的"那份（不看标准答案），保证线上可复现
        glossary = self_terms(s)
        glossary_note = "参考术语表（会议中可能出现的词的正确写法）：" + "、".join(glossary) + "\n\n"
        segs = data["segments"]
        chunks = [segs[i:i + CHUNK] for i in range(0, len(segs), CHUNK)]

        def ask(chunk: list[dict]) -> list[dict]:
            lines = "\n".join(f"{x['id']}|{x['speaker']}|{x['text']}" for x in chunk)
            ids = {x["id"] for x in chunk}
            res = llm_json(prompt, glossary_note + lines).get("corrections", [])
            return [c for c in res if isinstance(c, dict) and c.get("id") in ids and isinstance(c.get("text"), str)]

        with ThreadPoolExecutor(4) as pool:
            raw = [c for part in pool.map(ask, chunks) for c in part]
        by_id = {x["id"]: x for x in segs}
        corrections = []
        for c in raw:
            before = by_id[c["id"]]["text"]
            if normalize(before) == normalize(c["text"]):
                continue  # 只改了标点，不影响字错率，也不算一次纠错
            corrections.append({"id": c["id"], "before": before, "after": c["text"], "reject": guard(before, c["text"])})
        save(name, s, {**data, "source": src, "mode": mode, "glossary": glossary, "corrections": corrections})
        print(f"{name}/{s}: 修改 {len(corrections)} 句，其中防护拒绝 {sum(1 for c in corrections if c['reject'])} 句")
    print(f"大模型用量：{usage['calls']} 次调用，输入 {usage['prompt']} tokens，输出 {usage['completion']} tokens")


def apply(data: dict, guarded: bool) -> list[dict]:
    fixes = {c["id"]: c["after"] for c in data.get("corrections", []) if not (guarded and c["reject"])}
    return [{**x, "text": fixes.get(x["id"], x["text"])} for x in data["segments"]]


def correction_effect(ref: list[dict], data: dict, guarded: bool) -> tuple[int, int, int]:
    """逐条看每处修改是改对了还是改坏了：只应用这一处修改，看对应说话人的编辑距离变小（改对）还是变大（改坏）"""
    base = data["segments"]
    _, _, mapping = speaker_mapping(ref, base)
    inverse = {h: r for r, h in mapping.items() if h is not None}
    ref_spk, hyp_spk = by_speaker(ref), by_speaker(base)
    fixed = broken = neutral = 0
    for c in data.get("corrections", []):
        if guarded and c["reject"]:
            continue
        seg = next(x for x in base if x["id"] == c["id"])
        spk = str(seg["speaker"])
        r = ref_spk.get(inverse.get(spk), "")
        group = [x for x in base if str(x["speaker"]) == spk]
        after = "".join(normalize(c["after"] if x["id"] == c["id"] else x["text"])
                        for x in sorted(group, key=lambda x: x["start"]))
        delta = Levenshtein.distance(r, after) - Levenshtein.distance(r, hyp_spk[spk])
        fixed += delta < 0
        broken += delta > 0
        neutral += delta == 0
    return fixed, broken, neutral


# ---------------- 报告 ----------------

def report() -> None:
    terms = json.loads(TERMS_FILE.read_text(encoding="utf-8")) if TERMS_FILE.exists() else {}
    rows = []
    for d in sorted(p for p in OUT.iterdir() if p.is_dir()):
        variants = [(d.name, False)]
        if d.name.endswith("+strict"):
            variants.append((d.name + "+guard", True))
        for label, guarded in variants:
            acc = dict(e=0, n=0, ce=0, cn=0, hit=0, tot=0, false=0, fixed=0, broken=0, neutral=0, sess=0)
            for s in sessions():
                data = load(d.name, s)
                if data is None:
                    continue
                ref = ref_of(s)
                hyp = apply(data, guarded)
                e, n = cer(ref, hyp)
                ce, cn, _ = speaker_mapping(ref, hyp)
                hit, tot, false = term_stats(ref, hyp, terms.get(s, []))
                f, b, z = correction_effect(ref, data, guarded) if "corrections" in data else (0, 0, 0)
                for k, v in zip(acc, (e, n, ce, cn, hit, tot, false, f, b, z, 1)):
                    acc[k] += v
            if acc["sess"]:
                rows.append((label, acc))
    print("| 配置 | 会议数 | CER | cpCER | 术语识别率 | 术语误报 | 修改句数（改对/改坏/无影响） |")
    print("|---|---|---|---|---|---|---|")
    for label, a in rows:
        term = f"{a['hit'] / a['tot']:.1%}（{a['hit']}/{a['tot']}）" if a["tot"] else "-"
        edits = a["fixed"] + a["broken"] + a["neutral"]
        eff = f"{edits}（{a['fixed']}/{a['broken']}/{a['neutral']}）" if edits else "-"
        print(f"| {label} | {a['sess']} | {a['e'] / a['n']:.2%} | {a['ce'] / a['cn']:.2%} | {term} | {a['false']} | {eff} |")


if __name__ == "__main__":
    if len(sys.argv) < 2:
        sys.exit(__doc__)
    cmd = sys.argv[1]
    if cmd == "prepare":
        for s in sessions():
            if not wav_of(s).exists():
                alimeeting.prepare(s)
        print("准备完成：", " ".join(sessions()))
    elif cmd == "terms-draft":
        terms_draft()
    elif cmd == "run":
        run(sys.argv[2])
    elif cmd == "correct":
        correct(sys.argv[2], sys.argv[3])
    elif cmd == "report":
        report()
    else:
        sys.exit(__doc__)
