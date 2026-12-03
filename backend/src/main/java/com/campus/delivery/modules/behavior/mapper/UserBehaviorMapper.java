package com.campus.delivery.modules.behavior.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.campus.delivery.modules.behavior.entity.UserBehavior;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

public interface UserBehaviorMapper extends BaseMapper<UserBehavior> {

    /** 近 N 小时按行为类型统计菜品热度（数据库侧聚合，走 idx_action_time） */
    @Select("""
            SELECT dish_id AS dishId, COUNT(*) AS count
            FROM user_behavior
            WHERE action = #{action} AND dish_id IS NOT NULL AND create_time >= #{since}
            GROUP BY dish_id
            ORDER BY count DESC
            LIMIT #{limit}
            """)
    List<Map<String, Object>> topDishes(@Param("action") String action,
                                        @Param("since") LocalDateTime since,
                                        @Param("limit") int limit);

    /** 某菜品近 N 小时的行为分布，用于「为什么推荐它」的解释 */
    @Select("""
            SELECT action, COUNT(*) AS count
            FROM user_behavior
            WHERE dish_id = #{dishId} AND create_time >= #{since}
            GROUP BY action
            """)
    List<Map<String, Object>> dishActionStats(@Param("dishId") String dishId,
                                              @Param("since") LocalDateTime since);
}
