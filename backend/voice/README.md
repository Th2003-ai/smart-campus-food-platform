# 语音点餐（实时对话最小实现）

链路：

```
浏览器麦克风 ──16k PCM──► voice_service.py ──流式识别──► FunASR Paraformer
                                  │
                                  └──► 后端 /api/ai/order（通义千问）──► 文字回答
                                                                          │
浏览器朗读（SpeechSynthesis）◄──────────────────────────────────────────┘
```

和「级联管线」工业做法一致（ASR → LLM → TTS），只是两端的语音部分换了便宜实现：
识别用本地 FunASR（真模型、真流式），合成用浏览器内置 TTS（零依赖、可离线）。

## 启动

1. 后端（8080）、Redis、MySQL 先起来（`D:\DS\演示-启动环境.bat`）
2. 装依赖（第一次，约 300MB）：

```powershell
pip install torch torchaudio --index-url https://download.pytorch.org/whl/cpu
pip install -r requirements.txt
```

3. 起语音服务（第一次会从 ModelScope 下载模型，约 1GB）：

```powershell
python voice_service.py --port 8010
```

看到 `model ready` 即就绪，`GET http://localhost:8010/health` 返回 `modelLoaded: true`。

4. 前端：`pnpm dev` 后打开 `http://localhost:5173/student/voice`（学生账号登录）。

## 演示台词

> 「我要一份红烧牛肉面和一个豆浆」

流程：麦克风 → 实时出现识别文字 → 说完了点按钮 → 千问解析出菜品 → 页面显示菜品卡片，同时语音朗读回答。

说话过程中再开口，会自动打断正在朗读的语音（barge-in）。

## 参数与边界

| 项 | 值 | 说明 |
|---|---|---|
| 采样率 | 16000 Hz 单声道 int16 | 浏览器 AudioContext 强制 16k |
| 识别分块 | 9600 采样点（600ms） | Paraformer streaming 的 `chunk_size=[0,10,5]` |
| 识别模型 | `paraformer-zh-streaming` v2.0.4 | CPU 上约 0.1~0.3s/块 |
| LLM | 后端 `/api/ai/order`（千问） | 失败时后端自动降级关键词检索（`fallback=true`） |
| TTS | 浏览器 SpeechSynthesis | 音色取决于系统；要更好音质可换 CosyVoice/edge-tts |

已知边界（后端上线前要补的）：

- 识别在 Python 侧，未接进 Spring；多实例部署要加鉴权与限流
- TTS 在浏览器侧，同一段文字在 Windows 与手机音色不同
- 未做断句自动结束（VAD 端点检测），现在是手动「说完了」按钮
- 不做声纹/情绪识别，也不做多轮上下文（每次一句话独立请求）

## 端口

| 服务 | 端口 |
|---|---|
| 语音服务 | 8010 |
| 后端 | 8080 |
| 前端 dev | 5173 |
| nginx 演示四端 | 8088–8091 |