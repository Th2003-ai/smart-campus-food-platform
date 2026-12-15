package com.campus.delivery.common.crypto;

import org.springframework.core.MethodParameter;
import org.springframework.web.bind.support.WebDataBinderFactory;
import org.springframework.web.context.request.NativeWebRequest;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;
import org.springframework.web.method.support.ModelAndViewContainer;

/** 解析 @DecryptParam：从请求参数取值并解密，明文参数原样透传 */
public class DecryptParamResolver implements HandlerMethodArgumentResolver {

    @Override
    public boolean supportsParameter(MethodParameter parameter) {
        return parameter.hasParameterAnnotation(DecryptParam.class)
                && String.class.equals(parameter.getParameterType());
    }

    @Override
    public Object resolveArgument(MethodParameter parameter, ModelAndViewContainer mavContainer,
                                  NativeWebRequest webRequest, WebDataBinderFactory binderFactory) {
        DecryptParam annotation = parameter.getParameterAnnotation(DecryptParam.class);
        if (annotation == null) {
            return null;
        }
        String raw = webRequest.getParameter(annotation.value());
        return raw == null ? null : AesEncryptor.decrypt(raw);
    }
}
