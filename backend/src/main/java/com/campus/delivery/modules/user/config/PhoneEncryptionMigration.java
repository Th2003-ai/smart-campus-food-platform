package com.campus.delivery.modules.user.config;

import com.campus.delivery.common.crypto.AesEncryptor;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

/**
 * 手机号存量加密迁移：sys_user.phone、merchant.contact_phone、shop.phone。
 * 幂等，按表逐个字段处理；只处理未加密（不以 enc: 开头）的值。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class PhoneEncryptionMigration implements ApplicationRunner {

    private final JdbcTemplate jdbcTemplate;

    @Override
    public void run(ApplicationArguments args) {
        migrate("sys_user", "phone");
        migrate("merchant", "contact_phone");
        migrate("shop", "phone");
    }

    private void migrate(String table, String column) {
        try {
            List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                    "SELECT id, " + column + " FROM " + table);
            int changed = 0;
            for (Map<String, Object> row : rows) {
                Object value = row.get(column);
                if (value == null) {
                    continue;
                }
                String raw = String.valueOf(value);
                String enc = AesEncryptor.encrypt(raw);
                if (!raw.equals(enc)) {
                    jdbcTemplate.update("UPDATE " + table + " SET " + column + "=? WHERE id=?",
                            enc, String.valueOf(row.get("id")));
                    changed++;
                }
            }
            if (changed > 0) {
                log.info("手机号存量加密完成: {}.{} {} 条", table, column, changed);
            }
        } catch (Exception e) {
            log.warn("手机号加密迁移失败 {}.{}: {}", table, column, e.getMessage());
        }
    }
}
