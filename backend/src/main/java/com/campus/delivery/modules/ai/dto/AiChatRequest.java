package com.campus.delivery.modules.ai.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.io.Serializable;

/**
 * AI 对话入参（AI 点餐、语义搜索、智能客服共用）。
 *
 * <p>补的校验：以前一个约束注解都没有，{@code @Valid} 形同虚设 ——
 * {@code message} 可以是 null、空串、甚至几十万字符，直接变成 Token 账单。
 * 现在限制非空、最长 500 字（与评价内容一个量级），并给 limit 加上范围。
 */
@Data
public class AiChatRequest implements Serializable {

    /** 会话ID：智能客服多轮对话使用；为空时后端新建会话 */
    @Size(max = 64, message = "会话ID过长")
    private String sessionId;

    /** 用户自然语言输入 */
    @NotBlank(message = "请输入内容")
    @Size(max = 500, message = "输入内容不能超过 500 字")
    private String message;

    /** 限定店铺（可选，用于店铺内 AI 点餐） */
    @Size(max = 32, message = "店铺ID不合法")
    private String shopId;

    /** 返回条数上限 */
    @Min(value = 1, message = "返回条数至少为 1")
    @Max(value = 50, message = "返回条数最多 50")
    private Integer limit;
}