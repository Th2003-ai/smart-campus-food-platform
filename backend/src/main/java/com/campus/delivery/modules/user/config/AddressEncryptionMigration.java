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
import java.util.Objects;

/**
 * 存量收货地址加密迁移：只处理尚未加密（不以 enc: 开头）的字段，幂等可重复执行。
 * 启动时通过原生 JDBC 读写，绕开 TypeHandler，保证先把数据库里的明文写密再读。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AddressEncryptionMigration implements ApplicationRunner {

    private final JdbcTemplate jdbcTemplate;

    @Override
    public void run(ApplicationArguments args) {
        try {
            List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                    "SELECT id, receiver, phone, detail FROM user_address");
            int changed = 0;
            for (Map<String, Object> row : rows) {
                String id = String.valueOf(row.get("id"));
                String receiver = str(row.get("receiver"));
                String phone = str(row.get("phone"));
                String detail = str(row.get("detail"));
                String encReceiver = AesEncryptor.encrypt(receiver);
                String encPhone = AesEncryptor.encrypt(phone);
                String encDetail = AesEncryptor.encrypt(detail);
                if (!Objects.equals(receiver, encReceiver) || !Objects.equals(phone, encPhone)
                        || !Objects.equals(detail, encDetail)) {
                    jdbcTemplate.update(
                            "UPDATE user_address SET receiver=?, phone=?, detail=? WHERE id=?",
                            encReceiver, encPhone, encDetail, id);
                    changed++;
                }
            }
            if (changed > 0) {
                log.info("收货地址存量数据加密完成: {} 条", changed);
            }
        } catch (Exception e) {
            log.warn("收货地址加密迁移失败（不影响启动）: {}", e.getMessage());
        }
    }

    private String str(Object value) {
        return value == null ? null : String.valueOf(value);
    }
}
