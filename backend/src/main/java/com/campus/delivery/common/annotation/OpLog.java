package com.campus.delivery.common.annotation;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 操作日志标注。
 *
 * <p>默认所有 POST / PUT / DELETE / PATCH 接口都会被自动记录；
 * 本注解只用于两种情况：
 * <ul>
 *   <li>覆盖自动推导的模块名或操作描述；</li>
 *   <li>在方法或控制器上标记 {@code ignore = true}，排除高频或无审计价值的接口。</li>
 * </ul>
 */
@Target({ElementType.METHOD, ElementType.TYPE})
@Retention(RetentionPolicy.RUNTIME)
@Documented
public @interface OpLog {

    /** 模块名，默认取控制器类名（去掉 Controller 后缀并转小写） */
    String module() default "";

    /** 操作描述，默认取 Swagger @Operation.summary，再退回方法名 */
    String action() default "";

    /** 是否忽略当前接口，true 表示不写操作日志 */
    boolean ignore() default false;
}
