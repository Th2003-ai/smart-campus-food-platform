package com.campus.delivery.modules.ai.client;

/**
 * 流式输出时「客户端已断开」的信号。
 *
 * <p>为什么会发生：学生关掉页面、切网、前端 60 秒超时 abort，都会让 SSE 连接断开。
 * 此时上游模型还在继续生成——继续读流既浪费 Token 也占着线程。
 * 服务层检测到 emitter 关闭后抛出本异常，{@link LlmClient} 会立刻中止读取并断开上游连接。
 *
 * <p>为什么不用业务异常表示：业务异常会被上层当成「AI 不可用」从而触发降级逻辑，
 * 但客户端已经不在了，降级结果没人接收。用独立异常让调用方直接安静返回。
 */
public class AiStreamAbortedException extends RuntimeException {

    public AiStreamAbortedException(String message) {
        super(message);
    }
}