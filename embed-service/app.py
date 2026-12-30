"""
向量化 + 重排序服务（RAG 用）

  POST /embed   {"texts": [...], "is_query": false}  → {"vectors": [[...]], "dim": 1024}
  POST /rerank  {"query": "...", "docs": [...]}      → {"scores": [...]}
  GET  /health

两个模型的分工（面试常问"为什么要重排序"）：
  - 向量模型 bge-large-zh-v1.5（双塔 / Bi-Encoder）：问题和文档各自独立编码成向量，文档向量可以提前算好存进库，
    检索时只算一次问题向量，再做向量相似度搜索，很快，适合从海量文档里"粗筛"
  - 重排序模型 bge-reranker-v2-m3（交叉编码 / Cross-Encoder）：把"问题 + 文档"拼在一起输入模型，
    能看到两者之间逐字的交互，判断更准，但每对都要算一次，只适合对粗筛出来的几十条做"精排"

为什么单独做一个服务，不放进 asr-service：两边依赖冲突（FunASR 需要 torch 2.5，新版 transformers 需要 2.6+），
所以各用一个 conda 环境；拆开以后也能各自独立重启、扩容。
"""
import logging
import os
import threading
import time
from contextlib import asynccontextmanager

from fastapi import FastAPI, HTTPException
from pydantic import BaseModel, Field

logging.basicConfig(level=logging.INFO, format="%(asctime)s %(levelname)s %(message)s")
log = logging.getLogger("embed")

DEVICE = os.getenv("EMBED_DEVICE", "cuda:0")
EMBED_MODEL = "BAAI/bge-large-zh-v1.5"
RERANK_MODEL = "BAAI/bge-reranker-v2-m3"
# bge-zh 的官方建议：短问题检索长段落时，问题前面加这句指令，文档不加
QUERY_INSTRUCTION = "为这个句子生成表示以用于检索相关文章："

embedder = None
reranker = None
lock = threading.Lock()


@asynccontextmanager
async def lifespan(_: FastAPI):
    global embedder, reranker
    from modelscope import snapshot_download
    from sentence_transformers import CrossEncoder, SentenceTransformer

    t = time.time()
    # 已下载过的模型直接用本地缓存（和 asr-service 一样放在 ~/.cache/modelscope）
    embedder = SentenceTransformer(snapshot_download(EMBED_MODEL), device=DEVICE)
    reranker = CrossEncoder(snapshot_download(RERANK_MODEL), device=DEVICE, max_length=512)
    # 半精度：显存减半、速度更快，对检索效果几乎没有影响
    embedder.half()
    reranker.model.half()
    log.info("模型加载完成：device=%s，向量维度=%d，耗时 %.1fs",
             DEVICE, embedder.get_sentence_embedding_dimension(), time.time() - t)
    yield


app = FastAPI(title="meeting-embed", lifespan=lifespan)


class EmbedRequest(BaseModel):
    texts: list[str] = Field(max_length=256)
    is_query: bool = False


class RerankRequest(BaseModel):
    query: str
    docs: list[str] = Field(max_length=100)


@app.get("/health")
def health():
    ok = embedder is not None and reranker is not None
    return {"status": "UP" if ok else "LOADING", "device": DEVICE,
            "dim": embedder.get_sentence_embedding_dimension() if ok else None}


@app.post("/embed")
def embed(req: EmbedRequest):
    if embedder is None:
        raise HTTPException(503, "模型还在加载")
    texts = [QUERY_INSTRUCTION + t for t in req.texts] if req.is_query else req.texts
    with lock:
        # normalize：向量归一化成单位长度，之后余弦相似度 = 点积，ES 里用 cosine 即可
        vecs = embedder.encode(texts, batch_size=32, normalize_embeddings=True, convert_to_numpy=True)
    return {"vectors": vecs.astype("float32").tolist(), "dim": int(vecs.shape[1]) if len(texts) else 0}


@app.post("/rerank")
def rerank(req: RerankRequest):
    if reranker is None:
        raise HTTPException(503, "模型还在加载")
    if not req.docs:
        return {"scores": []}
    with lock:
        # 输出经过 sigmoid，范围 0~1，可以当作"相关概率"设阈值
        scores = reranker.predict([(req.query, d) for d in req.docs], batch_size=32, convert_to_numpy=True)
    return {"scores": [float(s) for s in scores]}
