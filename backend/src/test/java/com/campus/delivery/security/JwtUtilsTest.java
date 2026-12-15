package com.campus.delivery.security;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * JwtUtils 单元测试：Token 签发/解析/剩余有效期/过期处理。
 */
class JwtUtilsTest {

    private JwtUtils jwtUtils;

    @BeforeEach
    void setUp() {
        jwtUtils = new JwtUtils();
        ReflectionTestUtils.setField(jwtUtils, "secret", "campus-delivery-unit-test-secret-key-0123456789");
        ReflectionTestUtils.setField(jwtUtils, "expireMinutes", 720L);
    }

    @Test
    @DisplayName("签发后可解析出用户ID、账号、角色、端、昵称")
    void generateAndParse() {
        LoginUser user = new LoginUser("u1", "s001", "STUDENT", "STUDENT", "张三");

        String token = jwtUtils.generateToken(user);
        LoginUser parsed = jwtUtils.parseToken(token);

        assertThat(token).isNotBlank();
        assertThat(parsed.getUserId()).isEqualTo("u1");
        assertThat(parsed.getUsername()).isEqualTo("s001");
        assertThat(parsed.getRole()).isEqualTo("STUDENT");
        assertThat(parsed.getPortal()).isEqualTo("STUDENT");
        assertThat(parsed.getNickname()).isEqualTo("张三");
    }

    @Test
    @DisplayName("非法/被篡改 Token：解析失败返回 null，不抛异常")
    void parseInvalidToken_returnsNull() {
        assertThat(jwtUtils.parseToken("not-a-jwt")).isNull();
        assertThat(jwtUtils.parseToken("a.b.c")).isNull();
        assertThat(jwtUtils.parseToken("")).isNull();
    }

    @Test
    @DisplayName("剩余有效期：正常 Token 为正且不超过配置时长")
    void remainingSeconds() {
        String token = jwtUtils.generateToken(new LoginUser("u1", "s001", "STUDENT", "STUDENT", "张三"));

        long remaining = jwtUtils.getRemainingSeconds(token);

        assertThat(remaining).isPositive().isLessThanOrEqualTo(720L * 60);
        assertThat(jwtUtils.getExpireMinutes()).isEqualTo(720L);
    }

    @Test
    @DisplayName("已过期 Token：解析为 null，剩余有效期为 0")
    void expiredToken() {
        ReflectionTestUtils.setField(jwtUtils, "expireMinutes", -1L);
        String token = jwtUtils.generateToken(new LoginUser("u1", "s001", "STUDENT", "STUDENT", "张三"));

        assertThat(jwtUtils.parseToken(token)).isNull();
        assertThat(jwtUtils.getRemainingSeconds(token)).isZero();
    }

    @Test
    @DisplayName("非法 Token 的剩余有效期为 0")
    void remainingSeconds_invalidToken() {
        assertThat(jwtUtils.getRemainingSeconds("bad-token")).isZero();
    }
}