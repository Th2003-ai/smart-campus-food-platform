"""语音点餐服务（实时对话最小实现）。

链路：浏览器麦克风 → WebSocket 推 16k PCM → FunASR Paraformer 流式识别
     → 后端 /api/ai/order（通义千问）→ 文本回给浏览器朗读。

启动：
    python voice_service.py            # 默认 0.0.0.0:8010
    python voice_service.py --port 8011

协议（浏览器 ↔ 本服务）：
    浏览器发二进制：16k / 单声道 / int16 PCM，每帧约 100~200ms
    浏览器发文本：{"type": "end"} 表示一句话说完了
    本服务回文本：
        {"type": "partial", "text": "已识别到的中间结果"}
        {"type": "final",   "text": "整句话"}
        {"type": "answer",  "text": "AI 回复", "dishes": [...], "fallback": false}
        {"type": "error",   "message": "..."}
"""
from __future__ import annotations

import argparse
import asyncio
import logging
import os

import httpx
import numpy as np
import uvicorn
from fastapi import FastAPI, Query, WebSocket, WebSocketDisconnect
from fastapi.middleware.cors import CORSMiddleware

SAMPLE_RATE = 16000
# Paraformer 流式：每 600ms 喂一块（10 * 60ms）
CHUNK_SAMPLES = 9600
CHUNK_SIZE = [0, 10, 5]
ENCODER_LOOK_BACK = 4
DECODER_LOOK_BACK = 1

BACKEND = os.getenv("CAMPUS_API_BASE", "http://localhost:8080/api")

logging.basicConfig(level=logging.INFO, format="%(asctime)s %(levelname)s %(message)s")
log = logging.getLogger("voice")

app = FastAPI(title="campus voice service")
app.add_middleware(
    CORSMiddleware,
    allow_origins=["*"],
    allow_methods=["*"],
    allow_headers=["*"],
)

_model = None


def get_model():
    """首次调用时加载流式模型（约 1GB，第一次会从 ModelScope 下载）。"""
    global _model
    if _model is None:
        from funasr import AutoModel

        log.info("loading paraformer-zh-streaming ...")
        _model = AutoModel(
            model="paraformer-zh-streaming",
            model_revision="v2.0.4",
            disable_update=True,
            device="cpu",
        )
        log.info("model ready")
    return _model


@app.get("/health")
def health():
    return {"ok": True, "modelLoaded": _model is not None, "backend": BACKEND}


async def ask_backend(text: str, token: str) -> dict:
    """把识别结果丢给后端的 AI 点餐接口。"""
    headers = {"Content-Type": "application/json"}
    if token:
        headers["Authorization"] = f"Bearer {token}"
    body = {"message": text}
    async with httpx.AsyncClient(timeout=30) as client:
        resp = await client.post(f"{BACKEND}/ai/order", json=body, headers=headers)
        data = resp.json()
    if data.get("code") != 200:
        raise RuntimeError(data.get("message") or "AI 接口返回异常")
    payload = data.get("data") or {}
    dishes = []
    for d in payload.get("dishes") or []:
        dishes.append(
            {
                "id": d.get("id"),
                "name": d.get("dishName") or d.get("dish_name"),
                "price": d.get("price"),
                "shopName": d.get("shopName") or d.get("shop_name"),
            }
        )
    return {
        "text": payload.get("reply") or "",
        "dishes": dishes[:6],
        "fallback": bool(payload.get("fallback")),
    }


@app.websocket("/ws/voice")
async def voice_ws(ws: WebSocket, token: str = Query("")):
    await ws.accept()
    model = get_model()
    cache: dict = {}
    pending = np.zeros(0, dtype=np.float32)
    text_all = ""
    try:
        while True:
            message = await ws.receive()
            if message["type"] == "websocket.disconnect":
                break

            if message.get("bytes") is not None:
                pcm = np.frombuffer(message["bytes"], dtype=np.int16).astype(np.float32) / 32768.0
                pending = np.concatenate([pending, pcm])
                while len(pending) >= CHUNK_SAMPLES:
                    chunk, pending = pending[:CHUNK_SAMPLES], pending[CHUNK_SAMPLES:]
                    res = model.generate(
                        input=chunk,
                        cache=cache,
                        is_final=False,
                        chunk_size=CHUNK_SIZE,
                        encoder_chunk_look_back=ENCODER_LOOK_BACK,
                        decoder_chunk_look_back=DECODER_LOOK_BACK,
                    )
                    piece = "".join(r.get("text", "") for r in res)
                    if piece:
                        text_all += piece
                        await ws.send_json({"type": "partial", "text": text_all})
                continue

            # 文本控制帧
            raw = message.get("text") or ""
            if not raw:
                continue
            try:
                import json

                cmd = json.loads(raw)
            except Exception:
                cmd = {"type": raw.strip()}

            if cmd.get("type") == "end":
                if len(pending) > 0:
                    res = model.generate(
                        input=pending,
                        cache=cache,
                        is_final=True,
                        chunk_size=CHUNK_SIZE,
                        encoder_chunk_look_back=ENCODER_LOOK_BACK,
                        decoder_chunk_look_back=DECODER_LOOK_BACK,
                    )
                    text_all += "".join(r.get("text", "") for r in res)
                    pending = np.zeros(0, dtype=np.float32)
                sentence = text_all.strip()
                cache = {}
                text_all = ""
                if not sentence:
                    await ws.send_json({"type": "final", "text": ""})
                    continue
                await ws.send_json({"type": "final", "text": sentence})
                try:
                    answer = await ask_backend(sentence, token)
                    await ws.send_json({"type": "answer", **answer})
                except Exception as exc:  # noqa: BLE001
                    log.exception("backend call failed")
                    await ws.send_json({"type": "error", "message": str(exc)})
    except WebSocketDisconnect:
        pass
    except Exception as exc:  # noqa: BLE001
        log.exception("ws error")
        try:
            await ws.send_json({"type": "error", "message": str(exc)})
        except Exception:  # noqa: BLE001
            pass


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--host", default="0.0.0.0")
    parser.add_argument("--port", type=int, default=8010)
    args = parser.parse_args()
    uvicorn.run(app, host=args.host, port=args.port, log_level="info")


if __name__ == "__main__":
    main()