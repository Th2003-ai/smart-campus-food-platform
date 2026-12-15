package com.campus.delivery.common.util;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 公共工具测试：密码哈希、敏感信息脱敏。
 */
class CommonUtilTest {

    // ------------------------------------------------------------------
    // PasswordGenerator
    // ------------------------------------------------------------------

    @Test
    @DisplayName("BCrypt：同一明文两次加密结果不同（加盐），但都能校验通过")
    void password_encodeAndMatches() {
        String raw = "pass123456";

        String hash1 = PasswordGenerator.encode(raw);
        String hash2 = PasswordGenerator.encode(raw);

        assertThat(hash1).isNotEqualTo(raw).isNotEqualTo(hash2);
        assertThat(PasswordGenerator.matches(raw, hash1)).isTrue();
        assertThat(PasswordGenerator.matches(raw, hash2)).isTrue();
        assertThat(PasswordGenerator.matches("wrong", hash1)).isFalse();
    }

    @Test
    @DisplayName("密码校验：空值/空密文一律不通过")
    void password_nullSafe() {
        assertThat(PasswordGenerator.matches(null, "x")).isFalse();
        assertThat(PasswordGenerator.matches("x", null)).isFalse();
        assertThat(PasswordGenerator.matches("x", "")).isFalse();
    }

    @Test
    @DisplayName("命令行入口：无参数打印用法，有参数输出密文与校验结果")
    void password_main() {
        PasswordGenerator.main(new String[0]);
        PasswordGenerator.main(new String[]{"pass123456"});
    }

    // ------------------------------------------------------------------
    // MaskUtil
    // ------------------------------------------------------------------

    @Test
    @DisplayName("手机号脱敏：保留前 3 后 4")
    void maskPhone() {
        assertThat(MaskUtil.phone("13800000000")).isEqualTo("138****0000");
        assertThat(MaskUtil.phone("12345678901")).isEqualTo("123****8901");
        assertThat(MaskUtil.phone("123")).isEqualTo("123");
        assertThat(MaskUtil.phone(null)).isNull();
    }

    @Test
    @DisplayName("身份证脱敏：保留前 4 后 4")
    void maskIdCard() {
        assertThat(MaskUtil.idCard("110101199001011234")).isEqualTo("1101**********1234");
        assertThat(MaskUtil.idCard("1234")).isEqualTo("1234");
        assertThat(MaskUtil.idCard(null)).isNull();
    }

    @Test
    @DisplayName("姓名脱敏：1 字原样、2 字留姓、长名留首尾")
    void maskName() {
        assertThat(MaskUtil.name("张")).isEqualTo("张");
        assertThat(MaskUtil.name("张三")).isEqualTo("张*");
        assertThat(MaskUtil.name("张三丰")).isEqualTo("张*丰");
        assertThat(MaskUtil.name("欧阳娜娜")).isEqualTo("欧**娜");
        assertThat(MaskUtil.name("")).isEmpty();
        assertThat(MaskUtil.name(null)).isNull();
    }

    @Test
    @DisplayName("邮箱脱敏：保留前 3 位与域名")
    void maskEmail() {
        assertThat(MaskUtil.email("abcdef@example.com")).isEqualTo("abc***@example.com");
        assertThat(MaskUtil.email("abc@example.com")).isEqualTo("***@example.com");
        assertThat(MaskUtil.email("abcd@example.com")).isEqualTo("abc***@example.com");
        assertThat(MaskUtil.email("no-at-sign")).isEqualTo("no-at-sign");
        assertThat(MaskUtil.email(null)).isNull();
    }
}