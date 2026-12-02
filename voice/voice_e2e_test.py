"""端到端自检：登录 → 建 WS → 推一段 wav → 断言拿到 final 和 answer。

用法：python voice_e2e_test.py [wav路径]
前置：后端 8080 在跑、语音服务 8010 在跑。
"""
import asyncio
import json
import sys

import httpx
import librosa
import numpy as np
import soundfile as sf
import websockets

BACKEND = "http://localhost:8080/api"
VOICE = "ws://localhost:8010/ws/voice"
USER = ("20210001", "Stu@Campus2026")


async def main(wav_path: str) -> int:
    async with httpx.AsyncClient(timeout=20) as client:
        resp = await client.post(
            f"{BACKEND}/auth/login",
            json={"username": USER[0], "password": USER[1]},
        )
        body = resp.json()
    if body.get("code") != 200:
        print("登录失败:", body)
        return 1
    token = body["data"]["token"]
    print("登录成功，token 长度", len(token))

    audio, sr = sf.read(wav_path, dtype="float32")
    if audio.ndim > 1:
        audio = audio.mean(axis=1)
    if sr != 16000:
        audio = librosa.resample(audio, orig_sr=sr, target_sr=16000)
    pcm = (np.clip(audio, -1, 1) * 32767).astype(np.int16)
    print(f"音频 {len(pcm) / 16000:.2f}s")

    partials: list[str] = []
    final_text = ""
    answer = None
    async with websockets.connect(f"{VOICE}?token={token}", max_size=None) as ws:
        # 模拟真人：每 100ms 推 1600 个采样点
        for i in range(0, len(pcm), 1600):
            await ws.send(pcm[i : i + 1600].tobytes())
            await asyncio.sleep(0.05)
        await ws.send(json.dumps({"type": "end"}))
        while True:
            raw = await asyncio.wait_for(ws.recv(), timeout=60)
            msg = json.loads(raw)
            if msg["type"] == "partial":
                partials.append(msg["text"])
            elif msg["type"] == "final":
                final_text = msg["text"]
            elif msg["type"] == "answer":
                answer = msg
                break
            elif msg["type"] == "error":
                print("服务报错:", msg["message"])
                return 1

    print("partial 次数:", len(partials))
    print("FINAL:", final_text)
    print("ANSWER:", (answer or {}).get("text", "")[:80])
    print("DISHES:", [(d["name"], d["price"]) for d in (answer or {}).get("dishes", [])])

    ok = "红烧牛肉面" in final_text and answer is not None and bool(answer.get("text"))
    print("CHECK:", "PASS" if ok else "FAIL")
    return 0 if ok else 1


if __name__ == "__main__":
    path = sys.argv[1] if len(sys.argv) > 1 else r"D:\DS\tmp\test.wav"
    sys.exit(asyncio.run(main(path)))