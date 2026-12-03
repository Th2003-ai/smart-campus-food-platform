package com.campus.delivery.modules.behavior.controller;

import com.campus.delivery.common.api.Result;
import com.campus.delivery.modules.behavior.entity.UserBehavior;
import com.campus.delivery.modules.behavior.service.BehaviorService;
import com.campus.delivery.security.UserContext;
import io.swagger.v3.oas.annotations.Operation;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * 用户行为采集接口。
 *
 * <p>前端在菜品详情页打开时上报 VIEW，加购上报 ADD_CART，下单成功后上报 ORDER。
 * 采集到的行为既落库，也进 Kafka 供 Flink 实时统计。
 */
@RestController
@RequestMapping("/behavior")
@RequiredArgsConstructor
public class BehaviorController {

    private final BehaviorService behaviorService;

    @Operation(summary = "上报行为", description = "body: {dishId, shopId, action=VIEW/ADD_CART/ORDER/FAVORITE}")
    @PostMapping
    public Result<UserBehavior> record(@RequestBody Map<String, String> body) {
        return Result.ok(behaviorService.record(
                UserContext.getUserId(), UserContext.getRole(),
                body.get("dishId"), body.get("shopId"), body.get("action")));
    }

    @Operation(summary = "近 N 小时热门菜品", description = "数据库聚合，action 默认 VIEW")
    @GetMapping("/hot")
    public Result<List<Map<String, Object>>> hot(@RequestParam(defaultValue = "24") int hours,
                                                 @RequestParam(defaultValue = "10") int limit,
                                                 @RequestParam(required = false) String action) {
        return Result.ok(behaviorService.hotDishes(hours, limit, action));
    }

    @Operation(summary = "Flink 实时热度榜", description = "读 Redis cache:dish:hot:flink，由 Flink 30 秒窗口写入")
    @GetMapping("/flink-hot")
    public Result<List<Map<String, Object>>> flinkHot(@RequestParam(defaultValue = "10") int limit) {
        return Result.ok(behaviorService.flinkHot(limit));
    }

    @Operation(summary = "我的最近行为")
    @GetMapping("/mine")
    public Result<List<UserBehavior>> mine(@RequestParam(defaultValue = "20") int limit) {
        return Result.ok(behaviorService.mine(UserContext.getUserId(), limit));
    }
}
