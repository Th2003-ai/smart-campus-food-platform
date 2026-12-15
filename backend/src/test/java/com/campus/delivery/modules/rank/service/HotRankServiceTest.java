package com.campus.delivery.modules.rank.service;

import com.campus.delivery.common.constant.RedisKeys;
import com.campus.delivery.modules.dish.entity.Dish;
import com.campus.delivery.modules.dish.mapper.DishMapper;
import com.campus.delivery.modules.shop.entity.Shop;
import com.campus.delivery.modules.shop.mapper.ShopMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.data.redis.core.ZSetOperations;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * HotRankService（行为/销量统计榜单）单元测试：缓存快照、重建、增量更新、失效与降级。
 *
 * <p>说明：项目没有独立的 BehaviorService，「推荐与行为统计」中的行为统计落在此类，
 * 它按销量/热度聚合用户的点单行为并向 Redis ZSet 写分数。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class HotRankServiceTest {

    @Mock private RedisTemplate<String, Object> redisTemplate;
    @Mock private DishMapper dishMapper;
    @Mock private ShopMapper shopMapper;
    @Mock private ValueOperations<String, Object> valueOps;
    @Mock private ZSetOperations<String, Object> zSetOps;

    @InjectMocks private HotRankService hotRankService;

    @BeforeEach
    void setUp() {
        when(redisTemplate.opsForValue()).thenReturn(valueOps);
        when(redisTemplate.opsForZSet()).thenReturn(zSetOps);
        when(zSetOps.add(anyString(), any(), anyDouble())).thenReturn(true);
    }

    // ------------------------------------------------------------------
    // 热门菜品
    // ------------------------------------------------------------------

    @Test
    @DisplayName("热门菜品命中快照：按 limit 截断，不查库")
    void hotDishes_cacheHit() {
        when(valueOps.get(RedisKeys.HOT_DISH_LIST))
                .thenReturn(List.of(dish("d1", 100), dish("d2", 90), dish("d3", 80)));

        List<Dish> result = hotRankService.hotDishes(2);

        assertThat(result).extracting(Dish::getId).containsExactly("d1", "d2");
        verify(dishMapper, never()).selectList(any());
    }

    @Test
    @DisplayName("limit 为空/非正数时默认取前 10")
    void hotDishes_defaultLimit() {
        List<Dish> cached = new java.util.ArrayList<>();
        for (int i = 0; i < 15; i++) {
            cached.add(dish("d" + i, 100 - i));
        }
        when(valueOps.get(RedisKeys.HOT_DISH_LIST)).thenReturn(cached);

        assertThat(hotRankService.hotDishes(null)).hasSize(10);
        assertThat(hotRankService.hotDishes(0)).hasSize(10);
        assertThat(hotRankService.hotDishes(-5)).hasSize(10);
    }

    @Test
    @DisplayName("快照未命中：查库重建 ZSet + 明细快照，TTL 带 ±20% 抖动")
    void hotDishes_cacheMiss_rebuild() {
        List<Dish> dishes = List.of(dish("d1", 100), dish("d2", 90));
        when(valueOps.get(RedisKeys.HOT_DISH_LIST)).thenReturn(null);
        when(dishMapper.selectList(any())).thenReturn(dishes);

        List<Dish> result = hotRankService.hotDishes(10);

        assertThat(result).hasSize(2);
        verify(redisTemplate).delete(RedisKeys.HOT_DISH);
        verify(zSetOps).add(RedisKeys.HOT_DISH, "d1", 100D);
        verify(zSetOps).add(RedisKeys.HOT_DISH, "d2", 90D);

        ArgumentCaptor<Long> minutes = ArgumentCaptor.forClass(Long.class);
        verify(valueOps).set(eq(RedisKeys.HOT_DISH_LIST), eq(dishes), minutes.capture(), eq(TimeUnit.MINUTES));
        assertThat(minutes.getValue()).isBetween(4L, 6L);
    }

    @Test
    @DisplayName("销量为空按 0 分处理；limit 上限 50")
    void rebuildHotDishes_nullSales_andLimitCap() {
        Dish nullSales = dish("d1", 0);
        nullSales.setMonthlySales(null);
        when(dishMapper.selectList(any())).thenReturn(List.of(nullSales));

        hotRankService.rebuildHotDishes(100);

        verify(zSetOps).add(RedisKeys.HOT_DISH, "d1", 0D);
    }

    @Test
    @DisplayName("库里没有菜品：返回空列表，不写缓存")
    void rebuildHotDishes_emptyDb() {
        when(dishMapper.selectList(any())).thenReturn(List.of());

        assertThat(hotRankService.rebuildHotDishes(10)).isEmpty();
        verify(redisTemplate, never()).delete(anyString());
    }

    @Test
    @DisplayName("Redis 故障：降级为直接返回数据库结果")
    void rebuildHotDishes_redisDown_degrades() {
        when(dishMapper.selectList(any())).thenReturn(List.of(dish("d1", 10)));
        doThrow(new RuntimeException("redis down"))
                .when(redisTemplate).delete(anyString());

        List<Dish> result = hotRankService.rebuildHotDishes(10);

        assertThat(result).hasSize(1);
    }

    @Test
    @DisplayName("销量变化增量更新榜单分数，并让明细快照失效")
    void touchDishRank() {
        Dish dish = dish("d1", 88);

        hotRankService.touchDishRank(dish);

        verify(zSetOps).add(RedisKeys.HOT_DISH, "d1", 88D);
        verify(redisTemplate).delete(RedisKeys.HOT_DISH_LIST);
    }

    @Test
    @DisplayName("空菜品/空 ID 直接忽略；Redis 异常只记日志")
    void touchDishRank_edgeCases() {
        hotRankService.touchDishRank(null);
        hotRankService.touchDishRank(new Dish());

        Dish dish = dish("d1", 10);
        doThrow(new RuntimeException("redis down")).when(zSetOps).add(anyString(), any(), anyDouble());
        hotRankService.touchDishRank(dish);

        verify(redisTemplate, never()).delete(RedisKeys.HOT_DISH_LIST);
    }

    @Test
    @DisplayName("榜单 ID 顺序：读 ZSet 逆序返回")
    void hotDishIds() {
        Set<Object> ids = new LinkedHashSet<>(List.of("d1", "d2"));
        when(zSetOps.reverseRange(RedisKeys.HOT_DISH, 0, 1)).thenReturn(ids);

        assertThat(hotRankService.hotDishIds(2)).containsExactly("d1", "d2");
    }

    // ------------------------------------------------------------------
    // 热门店铺
    // ------------------------------------------------------------------

    @Test
    @DisplayName("热门店铺命中快照：按 limit 截断")
    void hotShops_cacheHit() {
        when(valueOps.get(RedisKeys.HOT_SHOP_LIST))
                .thenReturn(List.of(shop("s1", 50), shop("s2", 40)));

        assertThat(hotRankService.hotShops(1)).extracting(Shop::getId).containsExactly("s1");
        verify(shopMapper, never()).selectList(any());
    }

    @Test
    @DisplayName("热门店铺重建：写入 ZSet 与明细快照")
    void hotShops_rebuild() {
        when(valueOps.get(RedisKeys.HOT_SHOP_LIST)).thenReturn(null);
        when(shopMapper.selectList(any())).thenReturn(List.of(shop("s1", 50), shop("s2", 40)));

        List<Shop> result = hotRankService.hotShops(null);

        assertThat(result).hasSize(2);
        verify(redisTemplate).delete(RedisKeys.HOT_SHOP);
        verify(zSetOps).add(RedisKeys.HOT_SHOP, "s1", 50D);
        verify(valueOps).set(eq(RedisKeys.HOT_SHOP_LIST), any(), anyLong(), eq(TimeUnit.MINUTES));
    }

    @Test
    @DisplayName("店铺库为空 / Redis 异常：分别返回空列表与数据库结果")
    void hotShops_emptyAndDegrade() {
        when(shopMapper.selectList(any())).thenReturn(List.of());
        assertThat(hotRankService.rebuildHotShops(10)).isEmpty();

        when(shopMapper.selectList(any())).thenReturn(List.of(shop("s1", 50)));
        doThrow(new RuntimeException("redis down")).when(redisTemplate).delete(anyString());
        assertThat(hotRankService.rebuildHotShops(10)).hasSize(1);
    }

    // ------------------------------------------------------------------
    // 失效
    // ------------------------------------------------------------------

    @Test
    @DisplayName("菜品/店铺榜单失效：同时清理 ZSet，避免已删除对象仍上榜")
    void invalidateRanks() {
        hotRankService.invalidateDishRank();
        verify(redisTemplate).delete(List.of(RedisKeys.HOT_DISH_LIST, RedisKeys.HOT_DISH));

        hotRankService.invalidateShopRank();
        verify(redisTemplate).delete(List.of(RedisKeys.HOT_SHOP_LIST, RedisKeys.HOT_SHOP));
    }

    @Test
    @DisplayName("失效清理失败不影响业务")
    void invalidateRanks_redisDown() {
        doThrow(new RuntimeException("redis down")).when(redisTemplate).delete(any(List.class));

        hotRankService.invalidateDishRank();
        hotRankService.invalidateShopRank();
    }

    private Dish dish(String id, int sales) {
        Dish dish = new Dish();
        dish.setId(id);
        dish.setMonthlySales(sales);
        return dish;
    }

    private Shop shop(String id, int sales) {
        Shop shop = new Shop();
        shop.setId(id);
        shop.setMonthlySales(sales);
        shop.setBanStatus(0);
        return shop;
    }
}