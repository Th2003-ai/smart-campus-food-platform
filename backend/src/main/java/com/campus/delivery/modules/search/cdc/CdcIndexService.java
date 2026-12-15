package com.campus.delivery.modules.search.cdc;

import com.campus.delivery.modules.search.service.EsSyncService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

/**
 * 把 binlog 事件应用到 ES。
 *
 * <p>只根据主键回表/删除，不解析整行字段：ES 文档始终以数据库当前值为准，
 * 避免 binlog 里旧值与新值混用。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CdcIndexService {

    private final EsSyncService esSyncService;

    public void apply(CdcEvent event) {
        if (event == null || event.getId() == null || event.getId().isBlank()) {
            return;
        }
        String id = event.getId();
        boolean deleted = "d".equalsIgnoreCase(event.getOp());
        String table = event.getTable() == null ? "" : event.getTable();

        switch (table) {
            case "dish" -> {
                if (deleted) {
                    esSyncService.deleteDish(id);
                } else {
                    esSyncService.indexDish(id);
                }
            }
            case "shop" -> {
                if (deleted) {
                    esSyncService.deleteShop(id);
                } else {
                    esSyncService.indexShop(id);
                }
            }
            case "knowledge_base" -> {
                if (deleted) {
                    esSyncService.deleteKnowledge(id);
                } else {
                    esSyncService.indexKnowledge(id);
                }
            }
            default -> {
                // 未纳入索引的表直接忽略
            }
        }
        log.debug("CDC 应用完成: table={}, op={}, id={}", table, event.getOp(), id);
    }
}
