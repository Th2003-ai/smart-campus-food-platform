package com.campus.delivery.modules.order.service;

import com.campus.delivery.common.enums.OrderStatus;
import com.campus.delivery.common.exception.BusinessException;
import com.campus.delivery.modules.order.entity.Order;
import com.campus.delivery.modules.order.entity.OrderStatusLog;
import com.campus.delivery.modules.order.mapper.OrderMapper;
import com.campus.delivery.modules.order.mapper.OrderStatusLogMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 订单状态机单元测试：合法/非法流转、乐观锁冲突、流转日志。
 */
@ExtendWith(MockitoExtension.class)
class OrderStateMachineTest {

    @Mock private OrderMapper orderMapper;
    @Mock private OrderStatusLogMapper orderStatusLogMapper;

    @InjectMocks private OrderStateMachine stateMachine;

    @Test
    @DisplayName("合法流转：更新订单并追加状态日志")
    void transit_success_writesLog() {
        Order order = order(2);
        when(orderMapper.updateById(any(Order.class))).thenReturn(1);

        Order result = stateMachine.transit(order, OrderStatus.DELIVERING, "rider-1", "RIDER", null);

        assertThat(result.getOrderStatus()).isEqualTo(OrderStatus.DELIVERING.getCode());
        ArgumentCaptor<OrderStatusLog> captor = ArgumentCaptor.forClass(OrderStatusLog.class);
        verify(orderStatusLogMapper).insert(captor.capture());
        OrderStatusLog log = captor.getValue();
        assertThat(log.getFromStatus()).isEqualTo(2);
        assertThat(log.getToStatus()).isEqualTo(3);
        assertThat(log.getOperatorId()).isEqualTo("rider-1");
        assertThat(log.getOperatorRole()).isEqualTo("RIDER");
    }

    @Test
    @DisplayName("完成流转写入 finishTime，取消流转写入取消原因")
    void transit_finishedAndCanceled_setFields() {
        Order finished = order(3);
        when(orderMapper.updateById(any(Order.class))).thenReturn(1);

        stateMachine.transit(finished, OrderStatus.FINISHED, "rider-1", "RIDER", null);
        assertThat(finished.getFinishTime()).isNotNull();

        Order canceled = order(0);
        stateMachine.transit(canceled, OrderStatus.CANCELED, "stu-1", "STUDENT", "不想要了");
        assertThat(canceled.getCancelReason()).isEqualTo("不想要了");
    }

    @Test
    @DisplayName("非法流转（待接单→已完成）：拒绝且不落库")
    void transit_illegalTransition() {
        Order order = order(0);

        assertThatThrownBy(() -> stateMachine.transit(order, OrderStatus.FINISHED, "x", "SYSTEM", null))
                .isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo(30001);
        verify(orderMapper, never()).updateById(any(Order.class));
        verify(orderStatusLogMapper, never()).insert(any(OrderStatusLog.class));
    }

    @Test
    @DisplayName("乐观锁冲突（影响行数 0）：返回 30002")
    void transit_optimisticLockConflict() {
        Order order = order(1);
        when(orderMapper.updateById(any(Order.class))).thenReturn(0);

        assertThatThrownBy(() -> stateMachine.transit(order, OrderStatus.PENDING_PICKUP, "m1", "MERCHANT", null))
                .isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo(30002);
        verify(orderStatusLogMapper, never()).insert(any(OrderStatusLog.class));
    }

    @Test
    @DisplayName("订单状态为空/非法：拒绝")
    void transit_invalidStatus() {
        Order order = new Order();
        order.setId("o1");

        assertThatThrownBy(() -> stateMachine.transit(order, OrderStatus.CANCELED, "x", "SYSTEM", null))
                .isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo(30001);
    }

    private Order order(int status) {
        Order order = new Order();
        order.setId("order-1");
        order.setOrderStatus(status);
        return order;
    }
}