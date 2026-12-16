package com.campus.delivery.modules.payment.service;

import com.campus.delivery.common.exception.BusinessException;
import com.campus.delivery.modules.order.entity.Order;
import com.campus.delivery.modules.order.mapper.OrderMapper;
import com.campus.delivery.modules.payment.entity.PaymentRecord;
import com.campus.delivery.modules.payment.mapper.PaymentRecordMapper;
import com.campus.delivery.modules.user.mapper.StudentMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * PaymentService 单元测试：金额扣减、余额不足回滚、条件退款幂等、支付流水。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class PaymentServiceTest {

    @Mock private StudentMapper studentMapper;
    @Mock private PaymentRecordMapper paymentRecordMapper;
    @Mock private OrderMapper orderMapper;

    @InjectMocks private PaymentService paymentService;

    @Test
    @DisplayName("余额支付：按订单总额扣款并写支付流水")
    void charge_balance_success() {
        Order order = order("o1", "u1", new BigDecimal("27.50"), 1);
        when(studentMapper.deductBalance("u1", new BigDecimal("27.50"))).thenReturn(1);

        paymentService.charge(order, "u1");

        verify(studentMapper).deductBalance("u1", new BigDecimal("27.50"));
        ArgumentCaptor<PaymentRecord> captor = ArgumentCaptor.forClass(PaymentRecord.class);
        verify(paymentRecordMapper).insert(captor.capture());
        PaymentRecord record = captor.getValue();
        assertThat(record.getOrderId()).isEqualTo("o1");
        assertThat(record.getUserId()).isEqualTo("u1");
        assertThat(record.getAmount()).isEqualByComparingTo("27.50");
        assertThat(record.getPayType()).isEqualTo(1);
        assertThat(record.getStatus()).isEqualTo(1);
        assertThat(record.getTradeNo()).startsWith("BAL").hasSize(19);
    }

    @Test
    @DisplayName("余额不足：抛 30050，订单整体回滚，不写流水")
    void charge_balanceNotEnough() {
        Order order = order("o1", "u1", new BigDecimal("100.00"), 1);
        when(studentMapper.deductBalance(any(), any())).thenReturn(0);

        BusinessException ex = org.assertj.core.api.Assertions.catchThrowableOfType(
                () -> paymentService.charge(order, "u1"), BusinessException.class);
        assertThat(ex.getCode()).isEqualTo(30050);
        assertThat(ex.getMessage()).contains("100.00");
        verify(paymentRecordMapper, never()).insert(any());
    }

    @Test
    @DisplayName("模拟第三方支付：不扣余额，只写流水")
    void charge_thirdParty() {
        Order order = order("o1", "u1", new BigDecimal("27.50"), 2);

        paymentService.charge(order, "u1");

        verify(studentMapper, never()).deductBalance(any(), any());
        ArgumentCaptor<PaymentRecord> captor = ArgumentCaptor.forClass(PaymentRecord.class);
        verify(paymentRecordMapper).insert(captor.capture());
        assertThat(captor.getValue().getTradeNo()).startsWith("MOCK");
        assertThat(captor.getValue().getPayType()).isEqualTo(2);
    }

    @Test
    @DisplayName("payType/金额为空：默认余额支付、金额按 0 处理")
    void charge_nullFields_defaults() {
        Order order = order("o1", "u1", null, null);
        when(studentMapper.deductBalance("u1", BigDecimal.ZERO)).thenReturn(1);

        paymentService.charge(order, "u1");

        verify(studentMapper).deductBalance("u1", BigDecimal.ZERO);
    }

    @Test
    @DisplayName("退款：仅当 pay_status 1→2 抢到退款权才回补余额，天然防重复退款")
    void refund_balance_success() {
        Order order = order("o1", "u1", new BigDecimal("27.50"), 1);
        when(orderMapper.markRefunded("o1")).thenReturn(1);
        when(studentMapper.addBalance("u1", new BigDecimal("27.50"))).thenReturn(1);
        when(paymentRecordMapper.selectOne(any())).thenReturn(new PaymentRecord());

        assertThat(paymentService.refund(order, "取消")).isTrue();

        verify(studentMapper).addBalance("u1", new BigDecimal("27.50"));
        assertThat(order.getPayStatus()).isEqualTo(2);
        verify(paymentRecordMapper).updateById(any(PaymentRecord.class));
    }

    @Test
    @DisplayName("重复退款：条件更新影响 0 行，直接返回 false 且不再加钱")
    void refund_alreadyRefunded() {
        Order order = order("o1", "u1", new BigDecimal("27.50"), 1);
        when(orderMapper.markRefunded("o1")).thenReturn(0);

        assertThat(paymentService.refund(order, "重复")).isFalse();

        verify(studentMapper, never()).addBalance(any(), any());
    }

    @Test
    @DisplayName("空订单/空订单 ID：无需退款")
    void refund_invalidOrder() {
        assertThat(paymentService.refund(null, "x")).isFalse();
        assertThat(paymentService.refund(new Order(), "x")).isFalse();
    }

    @Test
    @DisplayName("模拟第三方退款：不操作余额，只更新流水")
    void refund_thirdParty() {
        Order order = order("o1", "u1", new BigDecimal("27.50"), 2);
        when(orderMapper.markRefunded("o1")).thenReturn(1);
        when(paymentRecordMapper.selectOne(any())).thenReturn(null);

        assertThat(paymentService.refund(order, "拒单")).isTrue();

        verify(studentMapper, never()).addBalance(any(), any());
        verify(paymentRecordMapper, never()).updateById(any());
    }

    private Order order(String id, String userId, BigDecimal total, Integer payType) {
        Order order = new Order();
        order.setId(id);
        order.setOrderNo("OD" + id);
        order.setUserId(userId);
        order.setTotalAmount(total);
        order.setPayType(payType);
        order.setPayStatus(1);
        return order;
    }
}