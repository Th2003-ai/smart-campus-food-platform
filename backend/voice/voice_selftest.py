"""离线自检：把一段 wav 按 600ms 分块喂给流式模型，验证识别链路。

用法：python voice_selftest.py D:\DS\tmp\test.wav
"""
import sys

import numpy as np
import soundfile as sf
import librosa
from funasr import AutoModel

CHUNK = 9600
CHUNK_SIZE = [0, 10, 5]


def main(path: str) -> int:
    audio, sr = sf.read(path, dtype="float32")
    if audio.ndim > 1:
        audio = audio.mean(axis=1)
    if sr != 16000:
        audio = librosa.resample(audio, orig_sr=sr, target_sr=16000)
    print(f"音频 {len(audio) / 16000:.2f}s @16k")

    model = AutoModel(
        model="paraformer-zh-streaming",
        model_revision="v2.0.4",
        disable_update=True,
        device="cpu",
    )
    cache: dict = {}
    text = ""
    for i in range(0, len(audio), CHUNK):
        piece_audio = audio[i : i + CHUNK]
        res = model.generate(
            input=piece_audio,
            cache=cache,
            is_final=False,
            chunk_size=CHUNK_SIZE,
            encoder_chunk_look_back=4,
            decoder_chunk_look_back=1,
        )
        piece = "".join(r.get("text", "") for r in res)
        if piece:
            text += piece
            print("partial:", text)
    print("FINAL:", text)

    expect = "红烧牛肉面"
    ok = expect in text
    print("CHECK:", "PASS" if ok else "FAIL", f"(期望包含「{expect}」)")
    return 0 if ok else 1


if __name__ == "__main__":
    sys.exit(main(sys.argv[1] if len(sys.argv) > 1 else r"D:\DS\tmp\test.wav"))