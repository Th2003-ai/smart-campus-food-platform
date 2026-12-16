package com.campus.delivery.modules.admin.service;

import com.campus.delivery.common.constant.RedisKeys;
import com.campus.delivery.modules.order.service.OrderService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * 管理端数据看板。主责：成员3（需求文档 5.4.4）。
 *
 * <p>取数说明：平台级统计需要跨多个业务域汇总，这里使用**只读**聚合查询
 * （{@link JdbcTemplate}）一次性取数，不修改任何业务数据；
 * 单个业务域的明细数据仍通过对应模块的 Service 获取（如订单趋势走 {@link OrderService}）。
 *
 * <p>性能约定：看板接口全部走缓存或聚合 SQL，避免逐条查询（需求文档 6.1：图表加载 ≤ 3s）。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class DashboardService {

    private final JdbcTemplate jdbcTemplate;
    private final OrderService orderService;
    private final RedisTemplate<String, Object> redisTemplate;

    /**
     * 看板总览缓存秒数。
     *
     * <p>为什么要缓存：{@code overview()} 里有 8 个 {@code COUNT(*)} 与一个全表
     * {@code SUM(total_amount)}，订单量上来后每次打开管理端首页都要跑一遍。
     * 看板数据晚 1 分钟完全可接受，所以加 60 秒缓存，并由
     * {@code DashboardWarmupTask} 定时刷新保持热数据。
     */
    @Value("${campus.dashboard.cache-seconds:60}")
    private long cacheSeconds;

    /**
     * 核心指标（带缓存）。
     *
     * <p>注意：{@code orders} 表没有 {@code deleted} 字段（软删除只用于
     * sys_user / user_address / shop / dish），订单的取消语义由 order_status = 5 表达，
     * 因此针对 orders 的统计一律不加 deleted 条件。
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> overview() {
        try {
            Object cached = redisTemplate.opsForValue().get(RedisKeys.DASHBOARD_OVERVIEW);
            if (cached instanceof Map<?, ?> map && !map.isEmpty()) {
                return (Map<String, Object>) map;
            }
        } catch (Exception e) {
            // 缓存不可用就实时算，看板不能因此打不开
            log.debug("读取看板缓存失败，改为实时统计: {}", e.getMessage());
        }
        return refreshOverview();
    }

    /** 强制重算并回填缓存（定时预热任务与缓存失效时调用） */
    public Map<String, Object> refreshOverview() {
        Map<String, Object> result = computeOverview();
        try {
            redisTemplate.opsForValue().set(RedisKeys.DASHBOARD_OVERVIEW, result,
                    Math.max(cacheSeconds, 5), TimeUnit.SECONDS);
        } catch (Exception e) {
            log.debug("写入看板缓存失败，忽略: {}", e.getMessage());
        }
        return result;
    }

    /** 实时聚合（不走缓存） */
    private Map<String, Object> computeOverview() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("orderCount", queryLong("SELECT COUNT(*) FROM orders"));
        result.put("salesAmount", queryDecimal("SELECT IFNULL(SUM(total_amount), 0) FROM orders WHERE order_status = 4"));
        result.put("studentCount", queryLong("SELECT COUNT(*) FROM student"));
        result.put("merchantCount", queryLong("SELECT COUNT(*) FROM merchant WHERE audit_status = 1"));
        result.put("shopCount", queryLong("SELECT COUNT(*) FROM shop WHERE deleted = 0"));
        result.put("riderCount", queryLong("SELECT COUNT(*) FROM rider WHERE audit_status = 1"));
        result.put("reviewCount", queryLong("SELECT COUNT(*) FROM review"));
        result.put("ticketWaiting", queryLong("SELECT COUNT(*) FROM ticket WHERE status = 0"));
        result.put("pendingMerchantAudit", queryLong("SELECT COUNT(*) FROM merchant WHERE audit_status = 0"));
        result.put("pendingRiderAudit", queryLong("SELECT COUNT(*) FROM rider WHERE audit_status = 0"));
        return result;
    }

    /** 订单量与销售额趋势（ECharts 折线图数据源） */
    public List<Map<String, Object>> orderTrend(Integer days) {
        return orderService.dailyTrend(days == null ? 7 : days);
    }

    /** 店铺销量排行（柱状图数据源） */
    public List<Map<String, Object>> shopRanking(int limit) {
        return jdbcTemplate.queryForList(
                "SELECT shop_name AS shopName, monthly_sales AS monthlySales, score "
                        + "FROM shop WHERE deleted = 0 ORDER BY monthly_sales DESC LIMIT ?", limit);
    }

    /** 菜品销量排行 */
    public List<Map<String, Object>> dishRanking(int limit) {
        return jdbcTemplate.queryForList(
                "SELECT d.dish_name AS dishName, d.monthly_sales AS monthlySales, s.shop_name AS shopName "
                        + "FROM dish d JOIN shop s ON d.shop_id = s.id "
                        + "WHERE d.deleted = 0 ORDER BY d.monthly_sales DESC LIMIT ?", limit);
    }

    /** 各品类订单占比（饼图数据源） */
    public List<Map<String, Object>> categoryShare() {
        return jdbcTemplate.queryForList(
                "SELECT sc.name AS categoryName, COUNT(o.id) AS orderCount "
                        + "FROM shop s LEFT JOIN shop_category sc ON s.category_id = sc.id "
                        + "LEFT JOIN orders o ON o.shop_id = s.id "
                        + "GROUP BY sc.name ORDER BY orderCount DESC");
    }

    /** 时段分布（柱状图数据源） */
    public List<Map<String, Object>> hourDistribution() {
        return jdbcTemplate.queryForList(
                "SELECT HOUR(create_time) AS hourOfDay, COUNT(*) AS orderCount "
                        + "FROM orders GROUP BY HOUR(create_time) ORDER BY hourOfDay");
    }

    /** 平台用户反馈热词（AI 提取的评价标签） */
    public List<Map<String, Object>> reviewTagCloud(int limit) {
        return jdbcTemplate.queryForList(
                "SELECT tag_name AS tagName, COUNT(*) AS tagCount FROM review_tag "
                        + "GROUP BY tag_name ORDER BY tagCount DESC LIMIT ?", limit);
    }

    // ------------------------------------------------------------------

    private Long queryLong(String sql) {
        Long value = jdbcTemplate.queryForObject(sql, Long.class);
        return value == null ? 0L : value;
    }

    private java.math.BigDecimal queryDecimal(String sql) {
        java.math.BigDecimal value = jdbcTemplate.queryForObject(sql, java.math.BigDecimal.class);
        return value == null ? java.math.BigDecimal.ZERO : value;
    }
}
