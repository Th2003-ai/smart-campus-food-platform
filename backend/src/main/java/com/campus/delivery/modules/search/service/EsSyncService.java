package com.campus.delivery.modules.search.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.campus.delivery.modules.ai.entity.KnowledgeBase;
import com.campus.delivery.modules.ai.mapper.KnowledgeBaseMapper;
import com.campus.delivery.modules.dish.entity.Dish;
import com.campus.delivery.modules.dish.mapper.DishMapper;
import com.campus.delivery.modules.search.config.EsProperties;
import com.campus.delivery.modules.search.document.DishDoc;
import com.campus.delivery.modules.search.document.KnowledgeDoc;
import com.campus.delivery.modules.search.document.ShopDoc;
import com.campus.delivery.modules.shop.entity.Shop;
import com.campus.delivery.modules.shop.mapper.ShopMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.data.elasticsearch.core.ElasticsearchOperations;
import org.springframework.data.elasticsearch.core.IndexOperations;
import org.springframework.data.elasticsearch.core.SearchHits;
import org.springframework.data.elasticsearch.core.query.Query;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 数据库 → Elasticsearch 同步。
 *
 * <p>三种同步方式：
 * <ol>
 *   <li>启动后：索引为空时全量同步；</li>
 *   <li>定时：每 {@code campus.es.sync-interval-ms} 按 update_time 增量同步；</li>
 *   <li>手动：管理端 {@code POST /api/admin/es/sync} 全量重建，用于首次导入或修数据。</li>
 * </ol>
 *
 * <p>删除操作用定时增量捕获不到，靠手动全量重建兜底。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class EsSyncService {

    private final EsProperties properties;
    private final ElasticsearchOperations operations;
    private final DishMapper dishMapper;
    private final ShopMapper shopMapper;
    private final KnowledgeBaseMapper knowledgeBaseMapper;

    /** 上次增量同步时间（进程内；重启后由全量/增量补齐） */
    private volatile LocalDateTime lastSync = LocalDateTime.now().minusDays(1);

    public boolean enabled() {
        return properties.isEnabled();
    }

    public LocalDateTime lastSync() {
        return lastSync;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void onReady() {
        if (!enabled()) {
            log.info("Elasticsearch 未启用（campus.es.enabled=false），搜索使用 MySQL 全文索引");
            return;
        }
        try {
            if (safeCount(DishDoc.class) <= 0 || safeCount(ShopDoc.class) <= 0
                    || safeCount(KnowledgeDoc.class) <= 0) {
                syncAll();
            } else {
                log.info("Elasticsearch 索引已存在，跳过全量同步");
            }
        } catch (Exception e) {
            log.warn("Elasticsearch 启动同步失败（不影响启动，搜索回退 MySQL）: {}", e.getMessage());
        }
    }

    /** 定时增量同步 */
    @Scheduled(fixedDelayString = "${campus.es.sync-interval-ms:60000}",
            initialDelayString = "${campus.es.sync-interval-ms:60000}")
    public void scheduledSync() {
        if (!enabled()) {
            return;
        }
        try {
            // ES 中途启动：索引为空时补一次全量
            if (safeCount(DishDoc.class) <= 0) {
                syncAll();
                return;
            }
            incrementalSync();
        } catch (Exception e) {
            log.warn("Elasticsearch 增量同步失败: {}", e.getMessage());
        }
    }

    /** 全量重建三个索引 */
    public synchronized Map<String, Object> syncAll() {
        LocalDateTime start = LocalDateTime.now();
        recreate(DishDoc.class);
        recreate(ShopDoc.class);
        recreate(KnowledgeDoc.class);

        int dishes = saveAllDishes();
        int shops = saveAllShops();
        int knowledge = saveAllKnowledge();

        lastSync = start;
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("dish", dishes);
        result.put("shop", shops);
        result.put("knowledge", knowledge);
        result.put("lastSync", lastSync);
        log.info("Elasticsearch 全量同步完成: dish={}, shop={}, knowledge={}", dishes, shops, knowledge);
        return result;
    }

    /** 按 update_time 增量同步 */
    public synchronized Map<String, Object> incrementalSync() {
        LocalDateTime batchStart = LocalDateTime.now();

        List<Dish> dishes = dishMapper.selectList(new LambdaQueryWrapper<Dish>()
                .gt(Dish::getUpdateTime, lastSync)
                .orderByAsc(Dish::getUpdateTime)
                .last("LIMIT 1000"));
        List<Shop> shops = shopMapper.selectList(new LambdaQueryWrapper<Shop>()
                .gt(Shop::getUpdateTime, lastSync)
                .orderByAsc(Shop::getUpdateTime)
                .last("LIMIT 1000"));
        List<KnowledgeBase> knowledge = knowledgeBaseMapper.selectList(new LambdaQueryWrapper<KnowledgeBase>()
                .gt(KnowledgeBase::getUpdateTime, lastSync)
                .orderByAsc(KnowledgeBase::getUpdateTime)
                .last("LIMIT 1000"));

        if (!dishes.isEmpty()) {
            operations.save(dishes.stream().map(this::toDoc).toList());
        }
        if (!shops.isEmpty()) {
            operations.save(shops.stream().map(this::toDoc).toList());
        }
        if (!knowledge.isEmpty()) {
            operations.save(knowledge.stream().map(this::toDoc).toList());
        }

        lastSync = batchStart;
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("dish", dishes.size());
        result.put("shop", shops.size());
        result.put("knowledge", knowledge.size());
        result.put("lastSync", lastSync);
        return result;
    }

    /** 索引状态：文档数 + 同步时间 */
    public Map<String, Object> status() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("enabled", enabled());
        result.put("lastSync", lastSync);
        result.put("dish", safeCount(DishDoc.class));
        result.put("shop", safeCount(ShopDoc.class));
        result.put("knowledge", safeCount(KnowledgeDoc.class));
        return result;
    }

    /** 单个菜品变更时实时写入（新增/改价/上下架） */
    public void indexDish(String dishId) {
        if (!enabled() || dishId == null) {
            return;
        }
        try {
            Dish dish = dishMapper.selectById(dishId);
            if (dish == null) {
                deleteDish(dishId);
                return;
            }
            operations.save(toDoc(dish));
        } catch (Exception e) {
            log.debug("ES 写入菜品失败（忽略，定时同步兜底）: {}", e.getMessage());
        }
    }

    public void indexShop(String shopId) {
        if (!enabled() || shopId == null) {
            return;
        }
        try {
            Shop shop = shopMapper.selectById(shopId);
            if (shop == null) {
                deleteShop(shopId);
                return;
            }
            operations.save(toDoc(shop));
        } catch (Exception e) {
            log.debug("ES 写入店铺失败（忽略）: {}", e.getMessage());
        }
    }

    public void indexKnowledge(String knowledgeId) {
        if (!enabled() || knowledgeId == null) {
            return;
        }
        try {
            KnowledgeBase kb = knowledgeBaseMapper.selectById(knowledgeId);
            if (kb == null) {
                deleteKnowledge(knowledgeId);
                return;
            }
            operations.save(toDoc(kb));
        } catch (Exception e) {
            log.debug("ES 写入知识库失败（忽略）: {}", e.getMessage());
        }
    }

    /** 删除菜品文档（逻辑删除后从索引移除） */
    public void deleteDish(String dishId) {
        if (!enabled() || dishId == null) {
            return;
        }
        try {
            operations.delete(dishId, DishDoc.class);
        } catch (Exception e) {
            log.debug("ES 删除菜品失败（忽略）: {}", e.getMessage());
        }
    }

    /** 删除店铺文档 */
    public void deleteShop(String shopId) {
        if (!enabled() || shopId == null) {
            return;
        }
        try {
            operations.delete(shopId, ShopDoc.class);
        } catch (Exception e) {
            log.debug("ES 删除店铺失败（忽略）: {}", e.getMessage());
        }
    }

    /** 删除知识库文档 */
    public void deleteKnowledge(String knowledgeId) {
        if (!enabled() || knowledgeId == null) {
            return;
        }
        try {
            operations.delete(knowledgeId, KnowledgeDoc.class);
        } catch (Exception e) {
            log.debug("ES 删除知识库失败（忽略）: {}", e.getMessage());
        }
    }

    // ------------------------------------------------------------------

    private void recreate(Class<?> docType) {
        IndexOperations index = operations.indexOps(docType);
        if (index.exists()) {
            index.delete();
        }
        // 使用实体 @Field 上的 IK 分词器与字段类型生成显式 mapping，而不是动态映射
        index.createWithMapping();
    }

    private long count(Class<?> docType) {
        Long value = operations.count(Query.findAll(), docType);
        return value == null ? 0 : value;
    }

    private long safeCount(Class<?> docType) {
        try {
            return count(docType);
        } catch (Exception e) {
            return -1;
        }
    }

    private int saveAllDishes() {
        List<Dish> rows = dishMapper.selectList(new LambdaQueryWrapper<Dish>()
                .eq(Dish::getDeleted, 0));
        if (rows.isEmpty()) {
            return 0;
        }
        List<DishDoc> docs = new ArrayList<>(rows.size());
        for (Dish dish : rows) {
            docs.add(toDoc(dish));
        }
        operations.save(docs);
        return docs.size();
    }

    private int saveAllShops() {
        List<Shop> rows = shopMapper.selectList(new LambdaQueryWrapper<Shop>());
        if (rows.isEmpty()) {
            return 0;
        }
        List<ShopDoc> docs = new ArrayList<>(rows.size());
        for (Shop shop : rows) {
            docs.add(toDoc(shop));
        }
        operations.save(docs);
        return docs.size();
    }

    private int saveAllKnowledge() {
        List<KnowledgeBase> rows = knowledgeBaseMapper.selectList(new LambdaQueryWrapper<>());
        if (rows.isEmpty()) {
            return 0;
        }
        List<KnowledgeDoc> docs = new ArrayList<>(rows.size());
        for (KnowledgeBase kb : rows) {
            docs.add(toDoc(kb));
        }
        operations.save(docs);
        return docs.size();
    }

    private DishDoc toDoc(Dish dish) {
        DishDoc doc = new DishDoc();
        doc.setId(dish.getId());
        doc.setShopId(dish.getShopId());
        doc.setDishName(dish.getDishName());
        doc.setTags(dish.getTags());
        doc.setDescription(dish.getDescription());
        doc.setIngredients(dish.getIngredients());
        doc.setPrice(dish.getPrice());
        doc.setMonthlySales(dish.getMonthlySales());
        doc.setScore(dish.getScore());
        doc.setStatus(dish.getStatus());
        return doc;
    }

    private ShopDoc toDoc(Shop shop) {
        ShopDoc doc = new ShopDoc();
        doc.setId(shop.getId());
        doc.setShopName(shop.getShopName());
        doc.setDescription(shop.getDescription());
        doc.setAddress(shop.getAddress());
        doc.setBusinessStatus(shop.getBusinessStatus());
        doc.setBanStatus(shop.getBanStatus());
        doc.setScore(shop.getScore());
        doc.setMonthlySales(shop.getMonthlySales());
        return doc;
    }

    private KnowledgeDoc toDoc(KnowledgeBase kb) {
        KnowledgeDoc doc = new KnowledgeDoc();
        doc.setId(kb.getId());
        doc.setCategory(kb.getCategory());
        doc.setQuestion(kb.getQuestion());
        doc.setAnswer(kb.getAnswer());
        doc.setKeywords(kb.getKeywords());
        doc.setHitCount(kb.getHitCount());
        doc.setStatus(kb.getStatus());
        return doc;
    }
}
