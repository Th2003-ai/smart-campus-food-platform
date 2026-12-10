package com.campus.delivery.modules.delivery.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.campus.delivery.common.api.ResultCode;
import com.campus.delivery.common.constant.RedisKeys;
import com.campus.delivery.common.exception.BusinessException;
import com.campus.delivery.modules.delivery.entity.Rider;
import com.campus.delivery.modules.delivery.mapper.RiderMapper;
import com.campus.delivery.modules.order.entity.Order;
import com.campus.delivery.modules.order.mapper.OrderMapper;
import com.campus.delivery.modules.shop.entity.Merchant;
import com.campus.delivery.modules.shop.entity.Shop;
import com.campus.delivery.modules.shop.mapper.MerchantMapper;
import com.campus.delivery.modules.shop.mapper.ShopMapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestClient;

import java.time.Duration;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 骑手路径地图：返回商家、顾客、骑手坐标与进度/距离/ETA。
 *
 * <p>坐标使用高德 GCJ-02。骑手位置优先取 Redis 实时上报
 * （{@code rider:location:{riderId}}），没有就用「取餐后按时间插值」模拟。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class DeliveryTrackService {

    private static final double EARTH_RADIUS_KM = 6371.0;
    /** 模拟配送总时长（分钟） */
    private static final double TOTAL_MINUTES = 20.0;
    /** 校园内平均速度：15km/h ≈ 0.25km/min */
    private static final double KM_PER_MINUTE = 0.25;

    private final OrderMapper orderMapper;
    private final ShopMapper shopMapper;
    private final MerchantMapper merchantMapper;
    private final RiderMapper riderMapper;
    private final StringRedisTemplate stringRedisTemplate;
    private final RestClient restClient = RestClient.create();
    private final ObjectMapper objectMapper = new ObjectMapper();

    /** 高德 Web 服务 Key（仅后端使用）：骑行路线规划 */
    @Value("${campus.map.amap-key:c31c555011a366013894864587ddf6e9}")
    private String amapKey;

    @Value("${campus.map.center-lat:30.565176}")
    private double centerLat;
    @Value("${campus.map.center-lng:104.201600}")
    private double centerLng;
    @Value("${campus.map.customer-lat:30.561812}")
    private double customerLat;
    @Value("${campus.map.customer-lng:104.204659}")
    private double customerLng;

    /** 骑手上报实时位置（TTL 2 分钟，过期后回到模拟轨迹） */
    public void saveLocation(String riderId, Double lat, Double lng) {
        if (!StringUtils.hasText(riderId) || lat == null || lng == null) {
            return;
        }
        stringRedisTemplate.opsForValue().set(
                RedisKeys.RIDER_LOCATION + riderId,
                lat + "," + lng,
                Duration.ofMinutes(2));
    }

    /** 订单轨迹：只有订单参与者（学生/商户/骑手）与管理员可看 */
    public Map<String, Object> track(String orderId, String userId, String role) {
        Order order = orderMapper.selectById(orderId);
        if (order == null) {
            throw new BusinessException(ResultCode.NOT_FOUND);
        }
        requireAccess(order, userId, role);

        Shop shop = StringUtils.hasText(order.getShopId()) ? shopMapper.selectById(order.getShopId()) : null;
        double shopLat = shop != null && shop.getLat() != null ? shop.getLat().doubleValue() : centerLat;
        double shopLng = shop != null && shop.getLng() != null ? shop.getLng().doubleValue() : centerLng;
        // 顾客坐标：暂无地址表，先用校区默认点（可在配置里改）
        double toLat = customerLat;
        double toLng = customerLng;

        int status = order.getOrderStatus() == null ? 0 : order.getOrderStatus();
        // 待取餐（骑手已接单）显示“赶往商家”；配送中/已完成显示“商家→顾客”
        String stage = status >= 3 ? "DELIVERING" : "PICKUP";
        double progress = progressOf(order, status);

        // 先解析骑手实时位置（Redis 优先）
        Rider rider = StringUtils.hasText(order.getRiderId()) ? riderMapper.selectById(order.getRiderId()) : null;
        Double riderLat = null;
        Double riderLng = null;
        boolean online = false;
        if (rider != null) {
            String value = stringRedisTemplate.opsForValue().get(RedisKeys.RIDER_LOCATION + rider.getId());
            if (StringUtils.hasText(value) && value.contains(",")) {
                String[] parts = value.split(",");
                try {
                    riderLat = Double.valueOf(parts[0]);
                    riderLng = Double.valueOf(parts[1]);
                    online = true;
                } catch (NumberFormatException ignored) {
                    // 位置格式异常时走模拟轨迹
                }
            }
        }

        Map<String, Object> route;
        List<List<Double>> polyline;
        double distanceKm;
        double fullMinutes;
        double remainingKm;
        long etaMinutes;

        if ("PICKUP".equals(stage)) {
            // 骑手 → 商家；没有实时定位时从校区中心出发模拟，保证有可见路线
            double fromLat = riderLat != null ? riderLat : centerLat;
            double fromLng = riderLng != null ? riderLng : centerLng;
            route = loadRoute(order.getId() + ":pickup", fromLat, fromLng, shopLat, shopLng);
            polyline = route.get("polyline") instanceof List<?> raw
                    ? (List<List<Double>>) raw : List.of();
            distanceKm = route.get("distanceKm") instanceof Number n ? n.doubleValue()
                    : haversine(fromLat, fromLng, shopLat, shopLng);
            fullMinutes = route.get("durationMin") instanceof Number d ? d.doubleValue()
                    : distanceKm / KM_PER_MINUTE;
            remainingKm = Math.max(0.05, distanceKm);
            etaMinutes = Math.max(1, Math.round(fullMinutes));
            progress = 0.5;
            if (riderLat == null || riderLng == null) {
                riderLat = fromLat;
                riderLng = fromLng;
            }
        } else {
            // 商家 → 顾客
            route = loadRoute(order.getId(), shopLat, shopLng, toLat, toLng);
            polyline = route.get("polyline") instanceof List<?> raw
                    ? (List<List<Double>>) raw : List.of();
            distanceKm = route.get("distanceKm") instanceof Number n ? n.doubleValue()
                    : haversine(shopLat, shopLng, toLat, toLng);
            fullMinutes = route.get("durationMin") instanceof Number d ? d.doubleValue()
                    : distanceKm / KM_PER_MINUTE;
            remainingKm = Math.max(0.05, distanceKm * (1 - progress));
            etaMinutes = Math.max(1, Math.round(fullMinutes * (1 - progress)));
            if (riderLat == null || riderLng == null) {
                if (polyline.size() > 1) {
                    int index = Math.min(polyline.size() - 1,
                            Math.max(0, (int) Math.floor(progress * (polyline.size() - 1))));
                    List<Double> point = polyline.get(index);
                    riderLng = point.get(0);
                    riderLat = point.get(1);
                } else {
                    riderLat = shopLat + (toLat - shopLat) * progress;
                    riderLng = shopLng + (toLng - shopLng) * progress;
                }
            }
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("orderId", orderId);
        result.put("orderStatus", status);
        result.put("stage", stage);
        result.put("progress", Math.round(progress * 1000) / 1000.0);
        result.put("distanceKm", Math.round(distanceKm * 100) / 100.0);
        result.put("remainingKm", Math.round(remainingKm * 100) / 100.0);
        result.put("etaMinutes", etaMinutes);
        result.put("polyline", polyline);
        result.put("routeAvailable", !polyline.isEmpty());
        result.put("centerLat", centerLat);
        result.put("centerLng", centerLng);

        Map<String, Object> shopNode = new LinkedHashMap<>();
        shopNode.put("id", order.getShopId());
        shopNode.put("name", shop == null ? "商家" : shop.getShopName());
        shopNode.put("address", shop == null ? "" : shop.getAddress());
        shopNode.put("lat", shopLat);
        shopNode.put("lng", shopLng);
        result.put("shop", shopNode);

        Map<String, Object> customer = new LinkedHashMap<>();
        customer.put("name", StringUtils.hasText(order.getReceiver()) ? order.getReceiver() : "同学");
        customer.put("address",
                StringUtils.hasText(order.getAddress()) ? order.getAddress() : "四川师范大学成龙校区东苑");
        customer.put("lat", toLat);
        customer.put("lng", toLng);
        result.put("customer", customer);

        Map<String, Object> riderNode = new LinkedHashMap<>();
        riderNode.put("id", rider == null ? null : rider.getId());
        riderNode.put("name", rider == null ? null : rider.getRealName());
        riderNode.put("lat", riderLat);
        riderNode.put("lng", riderLng);
        riderNode.put("online", online);
        result.put("rider", riderNode);
        return result;
    }

    /**
     * 调用高德 Web 服务做骑行路线规划，解析成折线坐标并缓存 10 分钟。
     *
     * <p>用后端 Key 调 REST 接口，前端只负责绘制，避免 JS 路线服务的
     * 权限/安全密钥差异导致「地图能出来、路线规划失败」。
     */
    @SuppressWarnings("unchecked")
    private Map<String, Object> loadRoute(String orderId, double shopLat, double shopLng,
                                          double toLat, double toLng) {
        String cacheKey = "map:route:" + orderId;
        try {
            String cached = stringRedisTemplate.opsForValue().get(cacheKey);
            if (StringUtils.hasText(cached)) {
                return objectMapper.readValue(cached, Map.class);
            }
        } catch (Exception e) {
            log.debug("读取路线缓存失败: {}", e.getMessage());
        }

        Map<String, Object> result = new LinkedHashMap<>();
        try {
            String url = String.format(
                    "https://restapi.amap.com/v3/direction/riding"
                            + "?origin=%s,%s&destination=%s,%s&key=%s",
                    shopLng, shopLat, toLng, toLat, amapKey);
            String body = restClient.get().uri(url).retrieve().body(String.class);
            JsonNode root = objectMapper.readTree(body);
            if (!"1".equals(root.path("status").asText())) {
                log.warn("高德骑行路线规划失败: {}", root.path("info").asText());
                return result;
            }
            JsonNode path = root.path("route").path("paths").path(0);
            List<List<Double>> polyline = new ArrayList<>();
            for (JsonNode ride : path.path("rides")) {
                for (String point : ride.path("polyline").asText().split(";")) {
                    String[] parts = point.split(",");
                    if (parts.length == 2) {
                        polyline.add(List.of(Double.valueOf(parts[0]), Double.valueOf(parts[1])));
                    }
                }
            }
            if (polyline.isEmpty()) {
                return result;
            }
            result.put("polyline", polyline);
            result.put("distanceKm", path.path("distance").asDouble(0) / 1000.0);
            result.put("durationMin", path.path("duration").asDouble(0) / 60.0);
            try {
                stringRedisTemplate.opsForValue().set(cacheKey,
                        objectMapper.writeValueAsString(result), Duration.ofMinutes(10));
            } catch (Exception ignore) {
                // 缓存失败不影响本次返回
            }
        } catch (Exception e) {
            log.warn("骑行路线请求异常: {}", e.getMessage());
        }
        return result;
    }

    private void requireAccess(Order order, String userId, String role) {
        if ("ADMIN".equalsIgnoreCase(role)) {
            return;
        }
        if (userId != null && userId.equals(order.getUserId())) {
            return;
        }
        if (order.getShopId() != null) {
            Shop shop = shopMapper.selectById(order.getShopId());
            if (shop != null && StringUtils.hasText(shop.getMerchantId())) {
                Merchant merchant = merchantMapper.selectById(shop.getMerchantId());
                if (merchant != null && userId != null && userId.equals(merchant.getUserId())) {
                    return;
                }
            }
        }
        if (order.getRiderId() != null) {
            Rider rider = riderMapper.selectById(order.getRiderId());
            if (rider != null && userId != null && userId.equals(rider.getUserId())) {
                return;
            }
        }
        throw new BusinessException(ResultCode.FORBIDDEN);
    }

    private double progressOf(Order order, int status) {
        if (status == 4) {
            return 1.0;
        }
        if (status != 3) {
            return 0.0;
        }
        LocalDateTime start = order.getUpdateTime() != null ? order.getUpdateTime() : order.getCreateTime();
        if (start == null) {
            return 0.0;
        }
        long minutes = ChronoUnit.MINUTES.between(start, LocalDateTime.now());
        return Math.min(0.95, Math.max(0.05, minutes / TOTAL_MINUTES));
    }

    private double haversine(double lat1, double lng1, double lat2, double lng2) {
        double dLat = Math.toRadians(lat2 - lat1);
        double dLng = Math.toRadians(lng2 - lng1);
        double a = Math.sin(dLat / 2) * Math.sin(dLat / 2)
                + Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2))
                * Math.sin(dLng / 2) * Math.sin(dLng / 2);
        return EARTH_RADIUS_KM * 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a));
    }
}
