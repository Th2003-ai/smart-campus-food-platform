package com.campus.delivery.modules.log.aspect;

import com.campus.delivery.modules.log.annotation.OpLog;
import com.campus.delivery.modules.log.service.OperationLogService;
import lombok.RequiredArgsConstructor;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.aspectj.lang.reflect.MethodSignature;
import org.springframework.stereotype.Component;

import java.lang.reflect.Method;

/**
 * {@code @OpLog} 切面：记录方法入参、耗时、成功/失败与操作人。
 *
 * <p>放在业务方法外层而不是拦截器里，是为了拿到「方法名 + 参数」这种拦截器拿不到的语义。
 */
@Aspect
@Component
@RequiredArgsConstructor
public class OpLogAspect {

    private final OperationLogService operationLogService;

    @Around("@annotation(opLog)")
    public Object around(ProceedingJoinPoint point, OpLog opLog) throws Throwable {
        long start = System.currentTimeMillis();
        try {
            Object result = point.proceed();
            operationLogService.save(opLog.module(), opLog.action(), targetId(point),
                    point.getArgs(), (int) (System.currentTimeMillis() - start), true, null);
            return result;
        } catch (Throwable e) {
            operationLogService.save(opLog.module(), opLog.action(), targetId(point),
                    point.getArgs(), (int) (System.currentTimeMillis() - start), false, e.getMessage());
            throw e;
        }
    }

    /** 优先取名为 id / 第一个 String 参数作为操作对象，便于按对象回溯 */
    private String targetId(ProceedingJoinPoint point) {
        MethodSignature signature = (MethodSignature) point.getSignature();
        Method method = signature.getMethod();
        String[] names = signature.getParameterNames();
        Object[] args = point.getArgs();
        if (names == null || args == null) {
            return null;
        }
        for (int i = 0; i < names.length && i < args.length; i++) {
            if (args[i] == null) {
                continue;
            }
            String name = names[i].toLowerCase();
            if (name.equals("id") || name.endsWith("id")) {
                String value = String.valueOf(args[i]);
                return value.length() > 32 ? value.substring(0, 32) : value;
            }
        }
        return null;
    }
}
