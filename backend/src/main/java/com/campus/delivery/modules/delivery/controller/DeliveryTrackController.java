package com.campus.delivery.modules.delivery.controller;

import com.campus.delivery.common.api.Result;
import com.campus.delivery.modules.delivery.service.DeliveryTrackService;
import com.campus.delivery.security.UserContext;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * 订单位置地图接口：商家、顾客、骑手坐标与进度/ETA。
 */
@Tag(name = "19-配送轨迹", description = "骑手地图：商家/顾客/骑手坐标、进度、距离与预计送达")
@RestController
@RequestMapping("/delivery")
@RequiredArgsConstructor
public class DeliveryTrackController {

    private final DeliveryTrackService deliveryTrackService;

    @Operation(summary = "订单配送轨迹", description = "仅订单参与者与管理员可查看")
    @GetMapping("/{orderId}/track")
    public Result<Map<String, Object>> track(@PathVariable String orderId) {
        return Result.ok(deliveryTrackService.track(
                orderId, UserContext.getUserId(), UserContext.getRole()));
    }
}
