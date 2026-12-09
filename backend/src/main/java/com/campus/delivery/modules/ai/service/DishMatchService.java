package com.campus.delivery.modules.ai.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.campus.delivery.modules.ai.dto.DishLinkageVO;
import com.campus.delivery.modules.ai.dto.DishMatchVO;
import com.campus.delivery.modules.ai.dto.DishPrediction;
import com.campus.delivery.modules.dish.entity.Dish;
import com.campus.delivery.modules.dish.mapper.DishMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 把识别结果联动到食堂在售菜品。
 *
 * <p>匹配依据是 {@code dish.cfn_class}（ChineseFoodNet 类别编号）而不是菜名文本：
 * 「宫保鸡丁 / 爆炒鸡丁」这类近亲菜用字符串匹配很容易错配，用类别编号是精确关联。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class DishMatchService {

    private static final int MAX_ALTERNATIVES = 4;

    private final DishMapper dishMapper;

    /**
     * @param best       概率最高的候选
     * @param candidates top-K 候选（按概率降序）
     * @param shopId     限定食堂；为空表示全平台
     */
    public DishLinkageVO link(DishPrediction best, List<DishPrediction> candidates, String shopId) {
        boolean scoped = StringUtils.hasText(shopId);
        Map<String, DishPrediction> byCode = new LinkedHashMap<>();
        for (DishPrediction p : candidates) {
            if (p.getCode() != null) {
                byCode.putIfAbsent(p.getCode(), p);
            }
        }

        List<Dish> found = byCode.isEmpty() ? List.of()
                : dishMapper.selectList(new LambdaQueryWrapper<Dish>()
                        .in(Dish::getCfnClass, byCode.keySet())
                        .eq(scoped, Dish::getShopId, shopId)
                        .orderByDesc(Dish::getStatus)
                        .orderByDesc(Dish::getMonthlySales));

        Map<String, List<Dish>> byClass = new LinkedHashMap<>();
        for (Dish d : found) {
            byClass.computeIfAbsent(d.getCfnClass(), k -> new ArrayList<>()).add(d);
        }

        DishPrediction bestPred = byCode.getOrDefault(best.getCode(), best);
        List<DishMatchVO> dishes = toVOs(byClass.getOrDefault(best.getCode(), List.of()), bestPred);
        boolean matched = !dishes.isEmpty();
        boolean orderable = dishes.stream().anyMatch(d -> Boolean.TRUE.equals(d.getOrderable()));

        List<DishMatchVO> alternatives = new ArrayList<>();
        for (Map.Entry<String, DishPrediction> e : byCode.entrySet()) {
            if (e.getKey().equals(best.getCode())) {
                continue;
            }
            for (Dish d : byClass.getOrDefault(e.getKey(), List.of())) {
                if (isOrderable(d)) {
                    alternatives.add(toVO(d, e.getValue()));
                }
            }
            if (alternatives.size() >= MAX_ALTERNATIVES) {
                break;
            }
        }
        alternatives = alternatives.stream().limit(MAX_ALTERNATIVES).toList();

        Long count = dishMapper.selectCount(new LambdaQueryWrapper<Dish>()
                .isNotNull(Dish::getCfnClass)
                .eq(scoped, Dish::getShopId, shopId));

        return DishLinkageVO.builder()
                .recognizedName(best.getName())
                .recognizedCode(best.getCode())
                .matched(matched)
                .orderable(orderable)
                .message(buildMessage(best, dishes, alternatives, matched, orderable, scoped))
                .dishes(dishes)
                .alternatives(alternatives)
                .recognizableDishCount(count == null ? 0 : count.intValue())
                .build();
    }

    private String buildMessage(DishPrediction best, List<DishMatchVO> dishes,
                                List<DishMatchVO> alternatives, boolean matched, boolean orderable,
                                boolean scoped) {
        String where = scoped ? "本店" : "食堂";
        if (orderable) {
            String names = names(dishes.stream().filter(d -> Boolean.TRUE.equals(d.getOrderable())).toList(), 2);
            return where + "在售：" + names + "，可直接加入购物车";
        }
        if (matched) {
            return where + "有「" + best.getName() + "」，但当前已下架或售罄";
        }
        if (!alternatives.isEmpty()) {
            return where + "暂无「" + best.getName() + "」，你可以看看这些相近的菜："
                    + names(alternatives, 3);
        }
        return where + "暂无「" + best.getName() + "」"
                + (scoped ? "，可以换一家食堂" : "") + "，或手动搜索";
    }

    private static String names(List<DishMatchVO> list, int limit) {
        Set<String> names = list.stream()
                .map(DishMatchVO::getDishName)
                .filter(Objects::nonNull)
                .collect(Collectors.toCollection(LinkedHashSet::new));
        return names.stream().limit(limit).collect(Collectors.joining("、"));
    }

    private static boolean isOrderable(Dish d) {
        return d.getStatus() != null && d.getStatus() == 1
                && d.getStock() != null && d.getStock() > 0;
    }

    private static List<DishMatchVO> toVOs(List<Dish> list, DishPrediction pred) {
        return list.stream().map(d -> toVO(d, pred)).toList();
    }

    private static DishMatchVO toVO(Dish d, DishPrediction pred) {
        return DishMatchVO.builder()
                .dishId(d.getId())
                .dishName(d.getDishName())
                .price(d.getPrice())
                .image(d.getImage())
                .shopId(d.getShopId())
                .categoryId(d.getCategoryId())
                .description(d.getDescription())
                .tags(d.getTags())
                .cfnClass(d.getCfnClass())
                .className(pred == null ? null : pred.getName())
                .stock(d.getStock())
                .status(d.getStatus())
                .monthlySales(d.getMonthlySales())
                .score(d.getScore())
                .orderable(isOrderable(d))
                .classProbability(pred == null ? null : pred.getProbability())
                .build();
    }
}
