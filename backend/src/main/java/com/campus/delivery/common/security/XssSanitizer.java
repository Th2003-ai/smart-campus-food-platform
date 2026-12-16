package com.campus.delivery.common.security;

import java.util.regex.Pattern;

/** 轻量 XSS 清洗：移除脚本/iframe 与事件处理器、javascript: 协议。前端仍使用 Vue 转义作为第二道防线。 */
public final class XssSanitizer {

    private static final Pattern SCRIPT = Pattern.compile("(?is)<\\s*script[^>]*>.*?<\\s*/\\s*script\\s*>");
    private static final Pattern IFRAME = Pattern.compile("(?is)<\\s*(iframe|object|embed)[^>]*>.*?<\\s*/\\s*\\1\\s*>");
    private static final Pattern EVENT = Pattern.compile("(?i)\\son[a-z]+\\s*=\\s*(\"[^\"]*\"|'[^']*'|[^\\s>]+)");
    private static final Pattern JS = Pattern.compile("(?i)javascript\\s*:");
    private static final Pattern TAG = Pattern.compile("(?is)<\\s*/?\\s*(script|iframe|object|embed)[^>]*>");

    private XssSanitizer() {
    }

    public static String clean(String value) {
        if (value == null || value.isEmpty()) {
            return value;
        }
        String out = SCRIPT.matcher(value).replaceAll("");
        out = IFRAME.matcher(out).replaceAll("");
        out = TAG.matcher(out).replaceAll("");
        out = EVENT.matcher(out).replaceAll("");
        out = JS.matcher(out).replaceAll("");
        return out;
    }
}
