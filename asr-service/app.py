"""
语音识别服务（ASR = Automatic Speech Recognition）

FunASR 流水线：
  1. VAD（语音活动检测）：把长录音切成一段段有人说话的片段，跳过静音
  2. Paraformer：把每段语音识别成文字（非自回归模型，速度快）；SeACo 版本支持热词
  3. 标点模型：给文字加标点、断句
  4. CAM++（说话人识别）：给每句话标上是第几个说话人

接口：
  GET  /health      健康检查
  POST /transcribe  {"path": "/abs/path/to/file.mp4", "hotwords": "张三 李四", "speaker_num": 4}

为什么传文件路径而不是上传文件？Java 服务和本服务在同一台机器上，共享磁盘，
传路径可以避免把几百 MB 的视频再通过 HTTP 传一遍。以后如果分开部署，改成传对象存储（MinIO/OSS）的地址即可。
"""
import logging
import os
import subprocess
import tempfile
import threading
import time
from contextlib import asynccontextmanager
from pathlib import Path

import math
import numpy as np
import torch
from fastapi import FastAPI, HTTPException
from pydantic import BaseModel, Field

logging.basicConfig(level=logging.INFO, format="%(asctime)s %(levelname)s %(message)s")
log = logging.getLogger("asr")

DEVICE = os.getenv("ASR_DEVICE", "cuda:0")
# 只允许读取这些目录下的文件，防止接口被用来读服务器上的任意文件。
# 多个目录用冒号分隔：线上只放上传目录；跑评测时临时加上数据集目录
ALLOWED_ROOTS = [Path(p).resolve() for p in os.getenv("ASR_ALLOWED_ROOT", "../data/uploads").split(os.pathsep) if p]
ENABLE_SPK = os.getenv("ASR_ENABLE_SPK", "1") == "1"

# 识别模型可切换（评测见 eval/asr_bench.py）：
#   paraformer：SeACo-Paraformer，非自回归，快，要配标点模型
#   nano：Fun-ASR-Nano，基于大语言模型的端到端识别，自带标点，需要较新的 PyTorch（环境 meeting-asr-nano）
ASR_MODEL = os.getenv("ASR_MODEL", "paraformer")
MODEL_ASR = {"paraformer": "iic/speech_seaco_paraformer_large_asr_nat-zh-cn-16k-common-vocab8404-pytorch",
             "nano": "FunAudioLLM/Fun-ASR-Nano-2512"}[ASR_MODEL]
MODEL_VAD = "iic/speech_fsmn_vad_zh-cn-16k-common-pytorch"
MODEL_PUNC = "iic/punc_ct-transformer_cn-en-common-vocab471067-large"
MODEL_SPK = "iic/speech_campplus_sv_zh-cn_16k-common"

model = None
# 一个模型实例同一时间只跑一个推理：GPU 上并发推理不会更快，还可能显存溢出
infer_lock = threading.Lock()


@asynccontextmanager
async def lifespan(_: FastAPI):
    global model
    from funasr import AutoModel  # 放在这里导入：启动慢的部分集中在一处

    t = time.time()
    kwargs = dict(model=MODEL_ASR, vad_model=MODEL_VAD, device=DEVICE, disable_update=True)
    if ASR_MODEL == "paraformer":
        kwargs["punc_model"] = MODEL_PUNC
    if ENABLE_SPK:
        kwargs["spk_model"] = MODEL_SPK
    model = AutoModel(**kwargs)
    log.info("模型加载完成：model=%s, device=%s, 说话人识别=%s, 耗时 %.1fs", ASR_MODEL, DEVICE, ENABLE_SPK, time.time() - t)
    yield


app = FastAPI(title="meeting-asr", lifespan=lifespan)


class TranscribeRequest(BaseModel):
    path: str
    hotwords: str | None = None
    # 参会人数（可选）。说话人聚类默认自己估计人数，多人远场录音里常把几个人并成一个；
    # 用户一般知道开会有几个人，告诉模型后聚类就按这个人数来分
    speaker_num: int | None = Field(default=None, ge=1, le=20)


class Segment(BaseModel):
    start_ms: int
    end_ms: int
    speaker: int | None
    text: str


class SpeakerEmbedding(BaseModel):
    speaker: int
    embedding: list[float]


class TranscribeResponse(BaseModel):
    duration_sec: float
    text: str
    segments: list[Segment]
    elapsed_sec: float
    speaker_embeddings: list[SpeakerEmbedding] = Field(default_factory=list)


class VoiceprintRequest(BaseModel):
    path: str


class VoiceprintResponse(BaseModel):
    embedding: list[float]
    dim: int


@app.get("/health")
def health():
    return {"status": "UP" if model is not None else "LOADING", "model": ASR_MODEL, "device": DEVICE, "speaker": ENABLE_SPK}


def run(cmd: list[str]) -> subprocess.CompletedProcess:
    return subprocess.run(cmd, capture_output=True, text=True, timeout=600)


def to_wav16k(src: Path, dst: Path) -> None:
    """用 ffmpeg 抽取音轨并统一成模型要求的格式：16kHz、单声道、wav。视频和音频都走这一步。"""
    r = run(["ffmpeg", "-nostdin", "-y", "-loglevel", "error", "-i", str(src),
             "-vn", "-ac", "1", "-ar", "16000", "-f", "wav", str(dst)])
    if r.returncode != 0:
        # ffmpeg 的报错里带着服务器上的绝对路径，会被存进会议的错误信息、展示给前端，只保留文件名
        detail = r.stderr.strip().replace(str(src), src.name).replace(str(dst), dst.name)
        raise HTTPException(422, f"无法解析音视频文件：{detail[-300:]}")


def duration_of(path: Path) -> float:
    r = run(["ffprobe", "-v", "error", "-show_entries", "format=duration", "-of", "csv=p=0", str(path)])
    try:
        return float(r.stdout.strip())
    except ValueError:
        return 0.0


def normalize_vec(vec) -> list[float] | None:
    arr = np.asarray(vec, dtype=np.float32).reshape(-1)
    if arr.size == 0:
        return None
    norm = float(np.linalg.norm(arr))
    if not math.isfinite(norm) or norm < 1e-8:
        return None
    return [round(float(x), 6) for x in (arr / norm).tolist()]


def extract_speaker_embeddings(result: dict) -> list[SpeakerEmbedding]:
    """从 FunASR 的 return_spk_center=True 结果里取出每个说话人的归一化 CAM++ 声纹中心。"""
    centers = result.get("spk_embedding_center")
    if centers is None:
        return []
    arr = np.asarray(centers, dtype=np.float32)
    if arr.ndim == 1:
        arr = arr.reshape(1, -1)
    out: list[SpeakerEmbedding] = []
    for idx in range(arr.shape[0]):
        normed = normalize_vec(arr[idx])
        if normed is not None:
            out.append(SpeakerEmbedding(speaker=idx, embedding=normed))
    return out


@app.post("/transcribe", response_model=TranscribeResponse)
def transcribe(req: TranscribeRequest):
    # 注意这里用 def 而不是 async def：推理是阻塞的 CPU/GPU 计算，
    # FastAPI 会把 def 接口放到线程池里执行，不会卡住事件循环（/health 仍能及时响应）
    if model is None:
        raise HTTPException(503, "模型还在加载")
    src = Path(req.path).resolve()
    if not any(src.is_relative_to(root) for root in ALLOWED_ROOTS):
        raise HTTPException(403, "不允许访问该路径")
    if not src.is_file():
        raise HTTPException(404, "文件不存在")

    t = time.time()
    with tempfile.TemporaryDirectory(prefix="asr-") as tmp:
        wav = Path(tmp) / "audio.wav"
        to_wav16k(src, wav)
        duration = duration_of(wav)
        try:
            with infer_lock:
                extra: dict = {}
                if ENABLE_SPK:
                    extra["return_spk_center"] = True
                    if req.speaker_num:
                        extra["preset_spk_num"] = req.speaker_num
                if ASR_MODEL == "nano":
                    # itn=False：数字保持汉字写法，和 Paraformer 的输出风格一致（也和评测标注一致）
                    extra.update(hotwords=(req.hotwords or "").split(), itn=False)
                else:
                    extra["hotword"] = req.hotwords or ""
                res = model.generate(input=str(wav), batch_size_s=300, **extra)
        except torch.OutOfMemoryError:
            # 共享服务器上别人的程序可能突然占满显存。返回 503（暂时不可用）而不是 500，
            # 调用方看到 503 就知道这是临时问题，可以稍后重试
            torch.cuda.empty_cache()
            log.warning("显存不足：%s", src.name)
            raise HTTPException(503, "GPU 显存不足（可能被其他程序占用），请稍后重试")
    elapsed = time.time() - t

    r = res[0] if res else {}
    text = r.get("text", "")
    segments = [
        Segment(start_ms=int(s["start"]), end_ms=int(s["end"]),
                speaker=s.get("spk"), text=s.get("text") or s.get("sentence", ""))
        for s in (r.get("sentence_info") or [])
    ]
    if not segments and text:  # 没开说话人识别时没有分句信息，整段作为一句
        segments = [Segment(start_ms=0, end_ms=int(duration * 1000), speaker=None, text=text)]
    speaker_embeddings = extract_speaker_embeddings(r) if ENABLE_SPK else []

    # RTF（实时率）= 处理耗时 / 音频时长，越小越快。简历上可以写这个指标
    rtf = elapsed / duration if duration else 0
    log.info("转写完成：%s 时长 %.1fs 耗时 %.1fs RTF=%.3f 句数=%d 声纹=%d",
             src.name, duration, elapsed, rtf, len(segments), len(speaker_embeddings))
    return TranscribeResponse(duration_sec=duration, text=text, segments=segments,
                              elapsed_sec=elapsed, speaker_embeddings=speaker_embeddings)


@app.post("/voiceprint/extract", response_model=VoiceprintResponse)
def extract_voiceprint(req: VoiceprintRequest):
    """对单人语音片段直接提取 CAM++ 声纹向量（用于独立登记声纹档案）。"""
    if model is None:
        raise HTTPException(503, "模型还在加载")
    if not ENABLE_SPK or getattr(model, "spk_model", None) is None:
        raise HTTPException(400, "当前未启用说话人声纹模型")
    src = Path(req.path).resolve()
    if not any(src.is_relative_to(root) for root in ALLOWED_ROOTS):
        raise HTTPException(403, "不允许访问该路径")
    if not src.is_file():
        raise HTTPException(404, "文件不存在")

    with tempfile.TemporaryDirectory(prefix="vp-") as tmp:
        wav = Path(tmp) / "sample.wav"
        to_wav16k(src, wav)
        try:
            with infer_lock:
                spk_res = model.inference(str(wav), input_len=None, model=model.spk_model, kwargs=model.spk_kwargs)
        except torch.OutOfMemoryError:
            torch.cuda.empty_cache()
            raise HTTPException(503, "GPU 显存不足，请稍后重试")

    if not spk_res or "spk_embedding" not in spk_res[0]:
        raise HTTPException(422, "无法从音频中提取有效声纹")
    emb = spk_res[0]["spk_embedding"].detach().cpu().float().mean(dim=0).numpy()
    normed = normalize_vec(emb)
    if normed is None:
        raise HTTPException(422, "提取到的声纹向量无效")
    return VoiceprintResponse(embedding=normed, dim=len(normed))
