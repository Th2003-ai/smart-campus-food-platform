package com.campus.delivery.modules.search.service;

import com.campus.delivery.common.api.PageResult;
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
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.elasticsearch.core.ElasticsearchOperations;
import org.springframework.data.elasticsearch.core.SearchHits;
import org.springframework.data.elasticsearch.core.query.StringQuery;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Elasticsearch 检索：菜品 / 店铺 / 知识库。
 *
 * <p>使用 {@link StringQuery} 直接构造 ES 查询 JSON：
 * 既不依赖 {@code co.elastic.clients} 的 DSL（避免 IDE 依赖索引问题），
 * 又能保留 {@code operator=and} 的精确匹配。
 *
 * <p>StringQuery 的 source 是「query 子句」，不是完整 search body。
 * ES 不可用或关闭时返回空列表/null，由调用方回退 MySQL 全文索引。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class EsSearchService {

    private final EsProperties properties;
    private final ElasticsearchOperations operations;
    private final ObjectMapper objectMapper;
    private final DishMapper dishMapper;
    private final ShopMapper shopMapper;
    private final KnowledgeBaseMapper knowledgeBaseMapper;

    @Value("${spring.elasticsearch.uris:http://localhost:9200}")
    private String esUris;

    private static final HttpClient HTTP_CLIENT = HttpClient.newHttpClient();

    public boolean enabled() {
        return properties.isEnabled();
    }

    public List<Dish> searchDishes(String keyword, String shopId, int limit) {
        if (!enabled() || !StringUtils.hasText(keyword)) {
            return List.of();
        }
        try {
            String filter = StringUtils.hasText(shopId)
                    ? ",{\"term\":{\"shopId.keyword\":\"" + escape(shopId) + "\"}}"
                    : "";
            String json = "{\"bool\":{"
                    + "\"must\":[{\"multi_match\":{\"query\":" + quote(keyword.trim())
                    + ",\"fields\":[\"dishName^3\",\"tags^2\",\"description\",\"ingredients\"],\"operator\":\"and\"}}],"
                    + "\"filter\":[{\"term\":{\"status\":1}}" + filter + "]"
                    + "}}";
            StringQuery query = new StringQuery(json, PageRequest.of(0, limit));
            SearchHits<DishDoc> hits = operations.search(query, DishDoc.class);
            return load(hits, DishDoc::getId, Dish::getId, dishMapper);
        } catch (Exception e) {
            log.warn("ES 菜品检索失败，回退 MySQL: {}", e.getMessage());
            return List.of();
        }
    }

    public PageResult<Shop> searchShops(String keyword, long pageNum, long pageSize) {
        if (!enabled() || !StringUtils.hasText(keyword)) {
            return null;
        }
        try {
            String json = "{\"bool\":{"
                    + "\"must\":[{\"multi_match\":{\"query\":" + quote(keyword.trim())
                    + ",\"fields\":[\"shopName^3\",\"description\"],\"operator\":\"and\"}}],"
                    + "\"filter\":[{\"term\":{\"banStatus\":0}}]"
                    + "}}";
            StringQuery query = new StringQuery(json,
                    PageRequest.of((int) Math.max(0, pageNum - 1), (int) pageSize));
            SearchHits<ShopDoc> hits = operations.search(query, ShopDoc.class);
            List<Shop> list = load(hits, ShopDoc::getId, Shop::getId, shopMapper);
            return PageResult.of(hits.getTotalHits(), pageNum, pageSize, list);
        } catch (Exception e) {
            log.warn("ES 店铺检索失败，回退 MySQL: {}", e.getMessage());
            return null;
        }
    }

    public List<KnowledgeBase> searchKnowledge(String keyword, int limit) {
        if (!enabled() || !StringUtils.hasText(keyword)) {
            return List.of();
        }
        try {
            String json = "{\"bool\":{"
                    + "\"must\":[{\"multi_match\":{\"query\":" + quote(keyword.trim())
                    + ",\"fields\":[\"question^3\",\"keywords^2\",\"answer\"],\"operator\":\"and\"}}],"
                    + "\"filter\":[{\"term\":{\"status\":1}}]"
                    + "}}";
            StringQuery query = new StringQuery(json, PageRequest.of(0, limit));
            SearchHits<KnowledgeDoc> hits = operations.search(query, KnowledgeDoc.class);
            return load(hits, KnowledgeDoc::getId, KnowledgeBase::getId, knowledgeBaseMapper);
        } catch (Exception e) {
            log.warn("ES 知识库检索失败，回退 MySQL: {}", e.getMessage());
            return List.of();
        }
    }

    /** JSON 字符串转义 */
    private String quote(String value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception e) {
            return "\"\"";
        }
    }

    /** 只允许字母数字，避免手工拼接 filter 时注入 */
    private String escape(String value) {
        return value.replaceAll("[^A-Za-z0-9_-]", "");
    }

    /**
     * 深分页：使用 ES search_after，避免 from/size 在 10000 条后报 max_result_window。
     *
     * <p>排序：相关度 desc → 月售 desc → id.keyword asc；首页 searchAfter 为空，
     * 下一页把上一页返回的 nextSearchAfter 原样传回即可。返回仍然回表 MySQL。
     */
    public Map<String, Object> searchDishesAfter(String keyword, String shopId, int size, String searchAfter) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("list", List.of());
        result.put("nextSearchAfter", null);
        result.put("hasMore", false);
        result.put("total", 0);
        if (!enabled() || !StringUtils.hasText(keyword)) {
            return result;
        }
        try {
            int pageSize = Math.min(Math.max(size, 1), 100);
            String filter = StringUtils.hasText(shopId)
                    ? ",{\"term\":{\"shopId.keyword\":\"" + escape(shopId) + "\"}}"
                    : "";
            String sort = "\"sort\":[{\"_score\":\"desc\"},{\"monthlySales\":\"desc\"},{\"id.keyword\":\"asc\"}]";
            String after = "";
            if (StringUtils.hasText(searchAfter)) {
                JsonNode node = objectMapper.readTree(searchAfter);
                if (node.isArray() && node.size() == 3) {
                    after = ",\"search_after\":" + node.toString();
                }
            }
            String json = "{\"size\":" + pageSize + ","
                    + "\"query\":{\"bool\":{"
                    + "\"must\":[{\"multi_match\":{\"query\":" + quote(keyword.trim())
                    + ",\"fields\":[\"dishName^3\",\"tags^2\",\"description\",\"ingredients\"],\"operator\":\"and\"}}],"
                    + "\"filter\":[{\"term\":{\"status\":1}}" + filter + "]}}"
                    + "," + sort + after + "}";

            String uri = esUris.split(",")[0].trim();
            HttpRequest request = HttpRequest.newBuilder(URI.create(uri + "/campus_dish/_search"))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(json, StandardCharsets.UTF_8))
                    .build();
            HttpResponse<String> response = HTTP_CLIENT.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() / 100 != 2) {
                log.warn("ES 深分页查询失败: status={}, body={}", response.statusCode(),
                        response.body().length() > 300 ? response.body().substring(0, 300) : response.body());
                return result;
            }
            JsonNode root = objectMapper.readTree(response.body());
            JsonNode hits = root.path("hits").path("hits");
            List<String> ids = new ArrayList<>();
            String next = null;
            for (JsonNode hit : hits) {
                String id = hit.path("_source").path("id").asText();
                if (StringUtils.hasText(id)) {
                    ids.add(id);
                }
                if (hit.path("sort").isArray()) {
                    next = hit.path("sort").toString();
                }
            }
            List<Dish> dishes = loadDishesByIds(ids);
            result.put("list", dishes);
            result.put("total", root.path("hits").path("total").path("value").asLong(0));
            result.put("hasMore", hits.size() == pageSize && next != null);
            result.put("nextSearchAfter", next);
            return result;
        } catch (Exception e) {
            log.warn("ES 深分页查询失败，返回空结果: {}", e.getMessage());
            return result;
        }
    }

    /** 按 ID 顺序回表查菜品 */
    private List<Dish> loadDishesByIds(List<String> ids) {
        if (ids.isEmpty()) {
            return List.of();
        }
        Map<String, Dish> byId = dishMapper.selectBatchIds(ids).stream()
                .collect(Collectors.toMap(Dish::getId, Function.identity(), (a, b) -> a));
        return ids.stream().map(byId::get).filter(Objects::nonNull).toList();
    }

    /** 按 ES 命中顺序从数据库加载实体，避免 ES 文档字段与表结构漂移 */
    private <D, E> List<E> load(SearchHits<D> hits, Function<D, String> docId,
                                Function<E, String> entityId,
                                com.baomidou.mybatisplus.core.mapper.BaseMapper<E> mapper) {        List<String> ids = hits.getSearchHits().stream()
                .map(hit -> docId.apply(hit.getContent()))
                .filter(Objects::nonNull)
                .toList();
        if (ids.isEmpty()) {
            return List.of();
        }
        Map<String, E> byId = mapper.selectBatchIds(ids).stream()
                .collect(Collectors.toMap(entityId, Function.identity(), (a, b) -> a));
        return ids.stream().map(byId::get).filter(Objects::nonNull).toList();
    }
}
