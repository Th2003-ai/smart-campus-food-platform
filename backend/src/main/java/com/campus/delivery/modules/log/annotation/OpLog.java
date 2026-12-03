package com.campus.delivery.modules.log.annotation;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 操作日志注解。标在需要留痕的写接口上，由 {@code OpLogAspect} 落库到 operation_log。
 *
 * <pre>
 *   &#64;OpLog(module = "权限管理", action = "保存用户组权限")
 * </pre>
 */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface OpLog {

    /** 模块名，如「权限管理」 */
    String module();

    /** 动作描述，如「保存用户组权限」 */
    String action();
}
