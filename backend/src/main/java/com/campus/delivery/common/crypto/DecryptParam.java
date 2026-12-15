package com.campus.delivery.common.crypto;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 接口参数解密注解：标注在 String 参数上，框架先解密（支持 enc: 前缀）再交给业务校验。
 *
 * <p>用途：前端对敏感查询参数（如关键词/手机号）加密传输时，后端自动解密，
 * 业务代码拿到的就是明文，后续仍走正常的参数校验。
 */
@Target(ElementType.PARAMETER)
@Retention(RetentionPolicy.RUNTIME)
public @interface DecryptParam {

    /** 请求参数名 */
    String value();
}
