package com.campus.delivery.modules.search.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/** ES 同步配置：campus.es.* */
@Data
@Component
@ConfigurationProperties(prefix = "campus.es")
public class EsProperties {

    /** ES 没启动时设 false，搜索会回退 MySQL 全文索引 */
    private boolean enabled = true;

    /** 增量同步间隔（毫秒） */
    private long syncIntervalMs = 60_000;
}
