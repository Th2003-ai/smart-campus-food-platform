package com.campus.delivery.modules.behavior.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.campus.delivery.common.exception.BusinessException;
import com.campus.delivery.common.api.ResultCode;
import com.campus.delivery.modules.behavior.entity.UserBehavior;
import com.campus.delivery.modules.behavior.mapper.UserBehaviorMapper;
import com.campus.delivery.modules.mq.MqConstants;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 用户行为采集与热度查询。
 *
 * <p>链路：接口 -> {@code user_behavior} 表（可回溯）-> Kafka {@code t.behavior}
 * -> Flink 30s 窗口统计 -> Redis {@code cache:dish:hot:flink}。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class BehaviorService {

    public static final String ACTION_VIEW = "VIEW";
    public static final String ACTION_CART = "ADD_CART";
    public static final String ACTION_ORDER = "ORDER";
    public static final String ACTION_FAVORITE = "FAVORITE";

    /** Flink 作业输出的实时热度榜 */
    public static final String FLINK_HOT_KEY = "cache:dish:hot:flink";

    private static final Set<String> ACTIONS =
            Set.of(ACTION_VIEW, ACTION_CART, ACTION_ORDER, ACTION_FAVORITE);

    private final UserBehaviorMapper mapper;
    private final StringRedisTemplate redis;
    private final KafkaTemplate<String, Object> kafkaTemplate;

    @Value("${campus.mq.kafka.enabled:false}")
    private boolean kafkaEnabled;

    /** 记录一条行为；不阻断业务（Kafka 不可用只告警） */
    public UserBehavior record(String userId, String role, String dishId, String shopId, String action) {
        String act = action == null ? ACTION_VIEW : action.trim().toUpperCase();
        if (!ACTIONS.contains(act)) {
            throw new BusinessException(ResultCode.PARAM_ERROR.getCode(), "action 只能是 VIEW/ADD_CART/ORDER/FAVORITE");
        }
        if (dishId == null || dishId.isBlank()) {
            throw new BusinessException(ResultCode.PARAM_ERROR.getCode(), "dishId 不能为空");
        }
        UserBehavior b = new UserBehavior();
        b.setUserId(userId);
        b.setRole(role);
        b.setDishId(dishId);
        b.setShopId(shopId);
        b.setAction(act);
        b.setCreateTime(LocalDateTime.now());
        mapper.insert(b);
        publish(b);
        return b;
    }

    private void publish(UserBehavior b) {
        if (!kafkaEnabled) {
            return;
        }
        try {
            Map<String, Object> msg = new LinkedHashMap<>();
            msg.put("behaviorId", b.getId());
            msg.put("userId", b.getUserId());
            msg.put("dishId", b.getDishId());
            msg.put("shopId", b.getShopId());
            msg.put("action", b.getAction());
            msg.put("ts", System.currentTimeMillis());
            kafkaTemplate.send(MqConstants.BEHAVIOR_TOPIC, b.getDishId(), msg);
        } catch (Exception e) {
            log.warn("【行为采集】Kafka 投递失败，已落库不丢数据: dishId={}, err={}", b.getDishId(), e.getMessage());
        }
    }

    /** 近 N 小时热门菜品（直接查库，作为 Flink 之外的对照口径） */
    public List<Map<String, Object>> hotDishes(int hours, int limit, String action) {
        String act = action == null ? ACTION_VIEW : action.trim().toUpperCase();
        return mapper.topDishes(act, LocalDateTime.now().minusHours(Math.max(1, hours)), Math.max(1, limit));
    }

    /** Flink 实时热度榜（Redis ZSet） */
    public List<Map<String, Object>> flinkHot(int limit) {
        Set<org.springframework.data.redis.core.ZSetOperations.TypedTuple<String>> tuples =
                redis.opsForZSet().reverseRangeWithScores(FLINK_HOT_KEY, 0, Math.max(1, limit) - 1);
        List<Map<String, Object>> list = new ArrayList<>();
        if (tuples == null) {
            return list;
        }
        int rank = 1;
        for (var t : tuples) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("rank", rank++);
            row.put("dishId", t.getValue());
            row.put("heat", t.getScore() == null ? 0 : t.getScore().longValue());
            list.add(row);
        }
        return list;
    }

    /** 我的最近行为 */
    public List<UserBehavior> mine(String userId, int limit) {
        return mapper.selectList(new LambdaQueryWrapper<UserBehavior>()
                .eq(UserBehavior::getUserId, userId)
                .orderByDesc(UserBehavior::getCreateTime)
                .last("LIMIT " + Math.max(1, Math.min(limit, 200))));
    }
}
