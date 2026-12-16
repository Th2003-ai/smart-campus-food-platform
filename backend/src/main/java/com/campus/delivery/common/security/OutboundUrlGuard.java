package com.campus.delivery.common.security;

import com.campus.delivery.common.exception.BusinessException;
import com.campus.delivery.common.api.ResultCode;

import java.net.URI;
import java.util.Locale;

/** 出站 URL 安全校验：仅允许 http/https 公网地址，阻止 localhost/内网/元数据地址（SSRF 防护）。 */
public final class OutboundUrlGuard {

    private OutboundUrlGuard() {
    }

    public static void validate(String url) {
        if (url == null || url.isBlank()) {
            throw new BusinessException(ResultCode.PARAM_ERROR.getCode(), "外部服务地址不能为空");
        }
        try {
            URI uri = URI.create(url.trim());
            String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
            if (!"http".equals(scheme) && !"https".equals(scheme)) {
                throw new IllegalArgumentException("unsupported scheme");
            }
            String host = uri.getHost();
            if (host == null || host.isBlank()) {
                throw new IllegalArgumentException("missing host");
            }
            String h = host.toLowerCase(Locale.ROOT);
            if ("localhost".equals(h) || "127.0.0.1".equals(h) || "::1".equals(h)
                    || h.startsWith("10.") || h.startsWith("192.168.")
                    || h.startsWith("169.254.") || h.startsWith("0.0.0.0")) {
                throw new IllegalArgumentException("private host");
            }
            if (h.startsWith("172.")) {
                String[] parts = h.split("\\.");
                if (parts.length > 1) {
                    int second = Integer.parseInt(parts[1]);
                    if (second >= 16 && second <= 31) {
                        throw new IllegalArgumentException("private host");
                    }
                }
            }
        } catch (Exception e) {
            throw new BusinessException(ResultCode.PARAM_ERROR.getCode(), "外部服务地址不合法");
        }
    }
}
