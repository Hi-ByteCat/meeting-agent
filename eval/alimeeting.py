"""
AliMeeting 评测工具

数据集：AliMeeting（Yu et al., ICASSP 2022），CC BY-SA 4.0，https://www.openslr.org/119/
标注是 Praat 的 TextGrid 格式：每个说话人一层（tier），每层里是一段段带起止时间的文字。

用法（在 meeting-asr 环境里）：
  # 1. 准备测试音频（8 声道阵列录音取第 1 声道）和标准答案
  python eval/alimeeting.py prepare R8001_M8004_MS801
  # 2. 系统转写完成后，计算字错率
  python eval/alimeeting.py cer R8001_M8004_MS801 <会议ID>
"""
import json
import re
import subprocess
import sys
import urllib.request
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
FAR = ROOT / "data/datasets/AliMeeting/Eval_Ali/Eval_Ali_far"
OUT = ROOT / "data/datasets/AliMeeting/samples"
API = "http://127.0.0.1:18600/api/meetings"


def parse_textgrid(path: Path) -> list[dict]:
    """解析 TextGrid，返回按开始时间排序的 [{speaker, start, end, text}]"""
    segments, speaker, xmin, xmax = [], None, None, None
    for line in path.read_text(encoding="utf-8").splitlines():
        line = line.strip()
        if m := re.match(r'name = "(.*)"', line):
            speaker = m.group(1)
        elif m := re.match(r"xmin = ([\d.]+)", line):
            xmin = float(m.group(1))
        elif m := re.match(r"xmax = ([\d.]+)", line):
            xmax = float(m.group(1))
        elif m := re.match(r'text = "(.*)"', line):
            if m.group(1).strip():
                segments.append({"speaker": speaker, "start": xmin, "end": xmax, "text": m.group(1)})
    return sorted(segments, key=lambda s: s["start"])


def normalize(text: str) -> str:
    """算字错率前去掉标点和空格，只比较汉字、字母和数字（业界通行做法）"""
    return re.sub(r"[^\w]|_", "", text).lower()


def cer(ref: str, hyp: str) -> float:
    """字错率 CER = 编辑距离（替换 + 删除 + 插入的字数）/ 标准答案字数"""
    from rapidfuzz.distance import Levenshtein
    return Levenshtein.distance(ref, hyp) / max(len(ref), 1)


def textgrid_of(session: str) -> Path:
    # 音频名 R8001_M8004_MS801，标注名 R8001_M8004.TextGrid
    return FAR / "textgrid_dir" / (session.rsplit("_", 1)[0] + ".TextGrid")


def prepare(session: str) -> None:
    OUT.mkdir(parents=True, exist_ok=True)
    wav = OUT / f"{session}_ch0.wav"
    subprocess.run(["ffmpeg", "-nostdin", "-y", "-loglevel", "error",
                    "-i", str(FAR / "audio_dir" / f"{session}.wav"),
                    "-af", "pan=mono|c0=c0", "-ar", "16000", str(wav)], check=True)
    segs = parse_textgrid(textgrid_of(session))
    ref = OUT / f"{session}_ref.txt"
    ref.write_text("\n".join(f"[{s['start']:8.2f}-{s['end']:8.2f}] {s['speaker']}: {s['text']}" for s in segs),
                   encoding="utf-8")
    speakers = sorted({s["speaker"] for s in segs})
    chars = sum(len(normalize(s["text"])) for s in segs)
    print(f"音频：{wav}（{wav.stat().st_size / 1e6:.0f} MB）")
    print(f"标注：{ref}，{len(segs)} 句，{chars} 字，说话人 {len(speakers)} 个：{speakers}")


def evaluate(session: str, meeting_id: int) -> None:
    with urllib.request.urlopen(f"{API}/{meeting_id}/transcript") as r:
        hyp_segs = json.load(r)["data"]
    ref_segs = parse_textgrid(textgrid_of(session))
    ref = normalize("".join(s["text"] for s in ref_segs))
    hyp = normalize("".join(s["text"] for s in hyp_segs))
    ref_spk = {s["speaker"] for s in ref_segs}
    hyp_spk = {s["speaker"] for s in hyp_segs if s["speaker"] is not None}
    print(f"字错率 CER：{cer(ref, hyp):.2%}（标准答案 {len(ref)} 字，识别结果 {len(hyp)} 字）")
    print(f"说话人数：标注 {len(ref_spk)} 个，识别出 {len(hyp_spk)} 个")
    print(f"句子数：标注 {len(ref_segs)} 句，识别 {len(hyp_segs)} 句")


if __name__ == "__main__":
    cmd, session = sys.argv[1], sys.argv[2]
    if cmd == "prepare":
        prepare(session)
    elif cmd == "cer":
        evaluate(session, int(sys.argv[3]))
    else:
        sys.exit(__doc__)
