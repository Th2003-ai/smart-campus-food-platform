package com.campus.delivery.common.enums;

import com.campus.delivery.common.exception.BusinessException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 订单状态机规则测试：枚举映射、合法流转、终态判断。
 */
class OrderStatusTest {

    @Test
    @DisplayName("状态码映射：0~6 与数据库一致")
    void of() {
        assertThat(OrderStatus.of(0)).isEqualTo(OrderStatus.PENDING_ACCEPT);
        assertThat(OrderStatus.of(1)).isEqualTo(OrderStatus.PREPARING);
        assertThat(OrderStatus.of(2)).isEqualTo(OrderStatus.PENDING_PICKUP);
        assertThat(OrderStatus.of(3)).isEqualTo(OrderStatus.DELIVERING);
        assertThat(OrderStatus.of(4)).isEqualTo(OrderStatus.FINISHED);
        assertThat(OrderStatus.of(5)).isEqualTo(OrderStatus.CANCELED);
        assertThat(OrderStatus.of(6)).isEqualTo(OrderStatus.APPEALING);
        assertThat(OrderStatus.PENDING_ACCEPT.getDesc()).isEqualTo("待接单");
    }

    @Test
    @DisplayName("空状态 / 非法状态：抛业务异常")
    void of_invalid() {
        assertThatThrownBy(() -> OrderStatus.of(null))
                .isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo(30001);
        assertThatThrownBy(() -> OrderStatus.of(99))
                .isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo(30002);
    }

    @Test
    @DisplayName("允许的下一跳：不可逆跳，配送中只能到已完成")
    void allowedNext() {
        assertThat(OrderStatus.PENDING_ACCEPT.allowedNext())
                .containsExactlyInAnyOrder(OrderStatus.PREPARING, OrderStatus.CANCELED);
        assertThat(OrderStatus.PREPARING.allowedNext())
                .containsExactlyInAnyOrder(OrderStatus.PENDING_PICKUP, OrderStatus.CANCELED);
        assertThat(OrderStatus.PENDING_PICKUP.allowedNext())
                .containsExactlyInAnyOrder(OrderStatus.DELIVERING, OrderStatus.FINISHED, OrderStatus.CANCELED);
        assertThat(OrderStatus.DELIVERING.allowedNext())
                .containsExactly(OrderStatus.FINISHED);
        assertThat(OrderStatus.FINISHED.allowedNext())
                .containsExactly(OrderStatus.APPEALING);
        assertThat(OrderStatus.APPEALING.allowedNext())
                .containsExactlyInAnyOrder(OrderStatus.FINISHED, OrderStatus.CANCELED);
        assertThat(OrderStatus.CANCELED.allowedNext()).isEqualTo(Set.of());
    }

    @Test
    @DisplayName("canTransferTo：空目标/逆跳返回 false，合法返回 true")
    void canTransferTo() {
        assertThat(OrderStatus.PENDING_ACCEPT.canTransferTo(OrderStatus.PREPARING)).isTrue();
        assertThat(OrderStatus.PENDING_ACCEPT.canTransferTo(OrderStatus.FINISHED)).isFalse();
        assertThat(OrderStatus.PENDING_ACCEPT.canTransferTo(null)).isFalse();
        assertThat(OrderStatus.FINISHED.canTransferTo(OrderStatus.PREPARING)).isFalse();
    }

    @Test
    @DisplayName("终态判断：已取消是终态，已完成仍可申诉")
    void isFinal() {
        assertThat(OrderStatus.CANCELED.isFinal()).isTrue();
        assertThat(OrderStatus.FINISHED.isFinal()).isFalse();
        assertThat(OrderStatus.DELIVERING.isFinal()).isFalse();
    }
}