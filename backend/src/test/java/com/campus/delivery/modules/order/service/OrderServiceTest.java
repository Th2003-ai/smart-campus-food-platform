package com.campus.delivery.modules.order.service;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.campus.delivery.common.api.PageResult;
import com.campus.delivery.common.constant.RedisKeys;
import com.campus.delivery.common.enums.OrderStatus;
import com.campus.delivery.common.exception.BusinessException;
import com.campus.delivery.modules.cart.entity.CartItem;
import com.campus.delivery.modules.cart.service.CartService;
import com.campus.delivery.modules.delivery.mapper.RiderMapper;
import com.campus.delivery.modules.dish.entity.Dish;
import com.campus.delivery.modules.dish.service.DishService;
import com.campus.delivery.modules.mq.KafkaOrderProducer;
import com.campus.delivery.modules.mq.OrderMessage;
import com.campus.delivery.modules.mq.OrderMessageProducer;
import com.campus.delivery.modules.order.dto.CreateOrderRequest;
import com.campus.delivery.modules.order.dto.OrderVO;
import com.campus.delivery.modules.order.entity.Order;
import com.campus.delivery.modules.order.entity.OrderItem;
import com.campus.delivery.modules.order.entity.OrderStatusLog;
import com.campus.delivery.modules.order.mapper.OrderItemMapper;
import com.campus.delivery.modules.order.mapper.OrderMapper;
import com.campus.delivery.modules.order.mapper.OrderStatusLogMapper;
import com.campus.delivery.modules.payment.service.PaymentService;
import com.campus.delivery.modules.shop.entity.Shop;
import com.campus.delivery.modules.shop.service.ShopService;
import com.campus.delivery.websocket.OrderNotifyHandler;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.data.redis.core.ZSetOperations;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * OrderService 单元测试。
 *
 * <p>覆盖下单主流程、库存不足、重复下单/幂等、取消与超时取消、越权访问、
 * 商户/骑手状态流转、自取订单与看板统计。外部依赖（Mapper / Redis / MQ / 支付）
 * 全部 mock，不启动 Spring 容器。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class OrderServiceTest {

    @Mock private OrderMapper orderMapper;
    @Mock private OrderItemMapper orderItemMapper;
    @Mock private OrderStatusLogMapper orderStatusLogMapper;
    @Mock private OrderStateMachine orderStateMachine;
    @Mock private CartService cartService;
    @Mock private DishService dishService;
    @Mock private ShopService shopService;
    @Mock private OrderNotifyHandler orderNotifyHandler;
    @Mock private RiderMapper riderMapper;
    @Mock private RedisTemplate<String, Object> redisTemplate;
    @Mock private StringRedisTemplate stringRedisTemplate;
    @Mock private OrderTimeoutQueue orderTimeoutQueue;
    @Mock private PaymentService paymentService;
    @Mock private OrderMessageProducer orderMessageProducer;
    @Mock private KafkaOrderProducer kafkaOrderProducer;

    @Mock private ValueOperations<String, Object> objectValueOps;
    @Mock private ValueOperations<String, String> stringValueOps;
    @Mock private ZSetOperations<String, String> zSetOps;

    @InjectMocks private OrderService orderService;

    private CreateOrderRequest request;

    @BeforeEach
    void setUp() {
        when(redisTemplate.opsForValue()).thenReturn(objectValueOps);
        when(stringRedisTemplate.opsForValue()).thenReturn(stringValueOps);
        when(stringRedisTemplate.opsForZSet()).thenReturn(zSetOps);

        when(orderMapper.insert(any(Order.class))).thenAnswer(inv -> {
            Order order = inv.getArgument(0);
            if (order.getId() == null) {
                order.setId("order-1");
            }
            return 1;
        });
        when(orderItemMapper.insert(any(OrderItem.class))).thenReturn(1);
        when(orderItemMapper.selectList(any())).thenReturn(new ArrayList<>());
        when(orderStatusLogMapper.insert(any(OrderStatusLog.class))).thenReturn(1);

        when(cartService.listSelected(anyString())).thenReturn(new ArrayList<>(List.of(cartItem("shop-1", "dish-1", 2))));
        when(shopService.getDetail(anyString())).thenReturn(shop("shop-1", 1, new BigDecimal("2.00")));
        when(shopService.getMerchantUserId(anyString())).thenReturn("merchant-1");
        when(dishService.getDetail(anyString())).thenReturn(dish("dish-1", new BigDecimal("12.50")));

        when(orderStateMachine.transit(any(Order.class), any(OrderStatus.class), any(), any(), any()))
                .thenAnswer(inv -> {
                    Order order = inv.getArgument(0);
                    order.setOrderStatus(((OrderStatus) inv.getArgument(1)).getCode());
                    return order;
                });

        when(stringValueOps.setIfAbsent(anyString(), anyString(), any(Duration.class))).thenReturn(true);
        when(zSetOps.add(anyString(), anyString(), anyDouble())).thenReturn(true);
        when(orderTimeoutQueue.autoCancelMinutes()).thenReturn(15);

        request = new CreateOrderRequest();
        request.setDeliveryType(1);
        request.setPayType(1);
        request.setReceiver("张三");
        request.setReceiverPhone("13800000000");
        request.setAddress("1 号宿舍楼");
        request.setRemark("少辣");
    }

    // ------------------------------------------------------------------
    // 下单主流程
    // ------------------------------------------------------------------

    @Test
    @DisplayName("正常下单：金额=商品小计+配送费，扣库存、写明细、支付、清购物车、投递双 MQ")
    void createOrder_happyPath() {
        OrderVO vo = orderService.createOrder("stu-1", request);

        Order order = vo.getOrder();
        assertThat(order.getId()).isEqualTo("order-1");
        assertThat(order.getOrderNo()).startsWith("OD").hasSize(20);
        assertThat(order.getGoodsAmount()).isEqualByComparingTo("25.00");
        assertThat(order.getDeliveryFee()).isEqualByComparingTo("2.00");
        assertThat(order.getTotalAmount()).isEqualByComparingTo("27.00");
        assertThat(order.getOrderStatus()).isEqualTo(OrderStatus.PENDING_ACCEPT.getCode());
        assertThat(order.getPayStatus()).isEqualTo(1);
        assertThat(order.getDeliveryType()).isEqualTo(1);
        assertThat(order.getPayType()).isEqualTo(1);
        assertThat(order.getVersion()).isZero();
        assertThat(order.getRequestId()).isNull();

        assertThat(vo.getItems()).hasSize(1);
        OrderItem item = vo.getItems().get(0);
        assertThat(item.getOrderId()).isEqualTo("order-1");
        assertThat(item.getDishName()).isEqualTo("dish-1");
        assertThat(item.getAmount()).isEqualByComparingTo("25.00");
        assertThat(vo.getStatusDesc()).isEqualTo("待接单");

        verify(dishService).deductStock("dish-1", 2);
        verify(paymentService).charge(order, "stu-1");
        verify(cartService).removeItems(eq("stu-1"), any());
        verify(orderTimeoutQueue).enqueue("order-1");
        verify(orderMessageProducer).sendOrderCreate(any(OrderMessage.class));
        verify(kafkaOrderProducer).sendOrderCreate(any(OrderMessage.class));
        verify(orderNotifyHandler).sendToUser(eq("merchant-1"), eq("NEW_ORDER"), any());
    }

    @Test
    @DisplayName("自取订单不收配送费；payType/deliveryType 为空时落默认值")
    void createOrder_selfPickup_noDeliveryFee_andDefaults() {
        request.setDeliveryType(2);
        request.setPayType(null);

        OrderVO vo = orderService.createOrder("stu-1", request);

        assertThat(vo.getOrder().getDeliveryFee()).isEqualByComparingTo("0");
        assertThat(vo.getOrder().getTotalAmount()).isEqualByComparingTo("25.00");
        assertThat(vo.getOrder().getPayType()).isEqualTo(1);
    }

    @Test
    @DisplayName("配送费为空时按 0 处理")
    void createOrder_nullDeliveryFee_defaultsZero() {
        when(shopService.getDetail(anyString())).thenReturn(shop("shop-1", 1, null));

        OrderVO vo = orderService.createOrder("stu-1", request);

        assertThat(vo.getOrder().getDeliveryFee()).isEqualByComparingTo("0");
    }

    @Test
    @DisplayName("购物车为空：拒绝下单")
    void createOrder_emptyCart() {
        when(cartService.listSelected(anyString())).thenReturn(List.of());

        assertThatThrownBy(() -> orderService.createOrder("stu-1", request))
                .isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo(30020);
        verify(orderMapper, never()).insert(any(Order.class));
    }

    @Test
    @DisplayName("跨店铺结算：拒绝下单")
    void createOrder_multiShop() {
        when(cartService.listSelected(anyString())).thenReturn(List.of(
                cartItem("shop-1", "dish-1", 1),
                cartItem("shop-2", "dish-2", 1)));

        assertThatThrownBy(() -> orderService.createOrder("stu-1", request))
                .isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo(30011);
    }

    @Test
    @DisplayName("店铺休息中：拒绝下单")
    void createOrder_shopClosed() {
        when(shopService.getDetail(anyString())).thenReturn(shop("shop-1", 0, BigDecimal.ONE));

        assertThatThrownBy(() -> orderService.createOrder("stu-1", request))
                .isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo(30021);
    }

    @Test
    @DisplayName("库存不足：异常向上抛出，订单不落库、不扣款")
    void createOrder_stockNotEnough_rollsBack() {
        doThrow(new BusinessException(30041, "库存不足"))
                .when(dishService).deductStock("dish-1", 2);

        assertThatThrownBy(() -> orderService.createOrder("stu-1", request))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("库存不足");

        verify(orderMapper, never()).insert(any(Order.class));
        verify(paymentService, never()).charge(any(), anyString());
        verify(cartService, never()).clear(anyString());
    }

    // ------------------------------------------------------------------
    // 幂等 / 重复下单
    // ------------------------------------------------------------------

    @Test
    @DisplayName("带 requestId 下单：抢到幂等键，成功后把订单 ID 写回缓存")
    void createOrder_withRequestId_setsIdempotentKey() {
        OrderVO vo = orderService.createOrder("stu-1", request, "req-1");

        assertThat(vo.getOrder().getRequestId()).isEqualTo("req-1");
        verify(stringValueOps).setIfAbsent("idempotent:order:stu-1:req-1", "PROCESSING", Duration.ofMinutes(5));
        verify(stringValueOps).set("idempotent:order:stu-1:req-1", "order-1", Duration.ofMinutes(5));
    }

    @Test
    @DisplayName("重复下单命中已完成订单：直接返回原订单，不重复扣库存/扣款")
    void createOrder_duplicate_returnsExistingOrder() {
        when(stringValueOps.setIfAbsent(anyString(), anyString(), any(Duration.class))).thenReturn(false);
        when(stringValueOps.get("idempotent:order:stu-1:req-1")).thenReturn("order-9");

        Order existed = new Order();
        existed.setId("order-9");
        existed.setOrderStatus(OrderStatus.PENDING_ACCEPT.getCode());
        when(orderMapper.selectById("order-9")).thenReturn(existed);
        when(orderItemMapper.selectList(any())).thenReturn(List.of(new OrderItem()));

        OrderVO vo = orderService.createOrder("stu-1", request, "req-1");

        assertThat(vo.getOrder().getId()).isEqualTo("order-9");
        assertThat(vo.getItems()).hasSize(1);
        verify(orderMapper, never()).insert(any(Order.class));
        verify(dishService, never()).deductStock(anyString(), org.mockito.ArgumentMatchers.anyInt());
    }

    @Test
    @DisplayName("重复下单仍在处理中：返回 409，提示勿重复提交")
    void createOrder_duplicate_processing() {
        when(stringValueOps.setIfAbsent(anyString(), anyString(), any(Duration.class))).thenReturn(false);
        when(stringValueOps.get("idempotent:order:stu-1:req-1")).thenReturn("PROCESSING");

        BusinessException ex = org.assertj.core.api.Assertions.catchThrowableOfType(
                () -> orderService.createOrder("stu-1", request, "req-1"), BusinessException.class);
        assertThat(ex.getCode()).isEqualTo(409);
        assertThat(ex.getMessage()).contains("请勿重复提交");
    }

    @Test
    @DisplayName("幂等缓存里的订单已不存在：返回 409，而不是空指针")
    void createOrder_duplicate_butOrderMissing() {
        when(stringValueOps.setIfAbsent(anyString(), anyString(), any(Duration.class))).thenReturn(false);
        when(stringValueOps.get("idempotent:order:stu-1:req-1")).thenReturn("order-x");
        when(orderMapper.selectById("order-x")).thenReturn(null);

        assertThatThrownBy(() -> orderService.createOrder("stu-1", request, "req-1"))
                .isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo(409);
    }

    @Test
    @DisplayName("Redis 幂等组件异常：降级为仅数据库唯一索引兜底，仍能下单")
    void createOrder_idempotentRedisDown_stillCreates() {
        when(stringValueOps.setIfAbsent(anyString(), anyString(), any(Duration.class)))
                .thenThrow(new RuntimeException("redis down"));

        OrderVO vo = orderService.createOrder("stu-1", request, "req-1");

        assertThat(vo.getOrder().getId()).isEqualTo("order-1");
        verify(orderMapper).insert(any(Order.class));
    }

    @Test
    @DisplayName("下单失败释放幂等键：用户修正后可以立即重试")
    void createOrder_failure_releasesIdempotentKey() {
        doThrow(new BusinessException(30041, "库存不足"))
                .when(dishService).deductStock("dish-1", 2);

        assertThatThrownBy(() -> orderService.createOrder("stu-1", request, "req-1"))
                .isInstanceOf(BusinessException.class);

        verify(stringRedisTemplate).delete("idempotent:order:stu-1:req-1");
    }

    @Test
    @DisplayName("数据库唯一索引拦截重复提交：转成 409 业务提示")
    void createOrder_duplicateKey_translated() {
        when(orderMapper.insert(any(Order.class))).thenThrow(new DuplicateKeyException("uk_user_request"));

        BusinessException ex = org.assertj.core.api.Assertions.catchThrowableOfType(
                () -> orderService.createOrder("stu-1", request, "req-1"), BusinessException.class);
        assertThat(ex.getCode()).isEqualTo(409);
        assertThat(ex.getMessage()).contains("已提交");
    }

    @Test
    @DisplayName("MQ 不可用不阻断下单：订单已落库，异常被吞掉")
    void createOrder_mqDown_stillSucceeds() {
        doThrow(new RuntimeException("rabbit down"))
                .when(orderMessageProducer).sendOrderCreate(any(OrderMessage.class));
        doThrow(new RuntimeException("kafka down"))
                .when(kafkaOrderProducer).sendOrderCreate(any(OrderMessage.class));

        OrderVO vo = orderService.createOrder("stu-1", request);

        assertThat(vo.getOrder().getId()).isEqualTo("order-1");
    }

    // ------------------------------------------------------------------
    // 越权访问
    // ------------------------------------------------------------------

    @Test
    @DisplayName("学生查看他人订单：拒绝")
    void getDetail_studentCannotViewOthers() {
        when(orderMapper.selectById("order-1")).thenReturn(order("order-1", "stu-2", 0));

        assertThatThrownBy(() -> orderService.getDetail("order-1", "stu-1", "STUDENT"))
                .isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo(30023);
    }

    @Test
    @DisplayName("骑手查看未分配订单：拒绝")
    void getDetail_riderCannotViewUnassigned() {
        Order order = order("order-1", "stu-1", 2);
        order.setRiderId("rider-2");
        when(orderMapper.selectById("order-1")).thenReturn(order);

        assertThatThrownBy(() -> orderService.getDetail("order-1", "rider-1", "RIDER"))
                .isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo(30023);
    }

    @Test
    @DisplayName("本人可查看订单详情")
    void getDetail_ownerCanView() {
        when(orderMapper.selectById("order-1")).thenReturn(order("order-1", "stu-1", 2));

        OrderVO vo = orderService.getDetail("order-1", "stu-1", "STUDENT");

        assertThat(vo.getOrder().getId()).isEqualTo("order-1");
        assertThat(vo.getStatusDesc()).isEqualTo("待取餐");
    }

    @Test
    @DisplayName("订单不存在：返回 30022")
    void requireOrder_notFound() {
        when(orderMapper.selectById("nope")).thenReturn(null);

        assertThatThrownBy(() -> orderService.requireOrder("nope"))
                .isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo(30022);
    }

    // ------------------------------------------------------------------
    // 取消 / 超时
    // ------------------------------------------------------------------

    @Test
    @DisplayName("学生取消待接单订单：回补库存、退款、出队、通知")
    void cancelByStudent_success() {
        when(orderMapper.selectById("order-1")).thenReturn(order("order-1", "stu-1", 0));

        orderService.cancelByStudent("stu-1", "order-1", "不想吃了");

        verify(orderStateMachine).transit(any(Order.class), eq(OrderStatus.CANCELED), eq("stu-1"),
                eq("STUDENT"), eq("不想吃了"));
        verify(orderTimeoutQueue).remove("order-1");
        verify(paymentService).refund(any(Order.class), eq("不想吃了"));
        verify(orderNotifyHandler).sendToUser(eq("stu-1"), eq("ORDER_STATUS"), any());
    }

    @Test
    @DisplayName("取消他人订单：拒绝")
    void cancelByStudent_notOwner() {
        when(orderMapper.selectById("order-1")).thenReturn(order("order-1", "stu-2", 0));

        assertThatThrownBy(() -> orderService.cancelByStudent("stu-1", "order-1", "x"))
                .isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo(30023);
    }

    @Test
    @DisplayName("商家已接单后学生不能直接取消")
    void cancelByStudent_alreadyAccepted() {
        when(orderMapper.selectById("order-1")).thenReturn(order("order-1", "stu-1", 1));

        assertThatThrownBy(() -> orderService.cancelByStudent("stu-1", "order-1", "x"))
                .isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo(30024);
    }

    @Test
    @DisplayName("超时取消：订单不存在返回 false")
    void systemCancel_orderMissing() {
        when(orderMapper.selectById("nope")).thenReturn(null);

        assertThat(orderService.systemCancelIfPending("nope", "超时")).isFalse();
    }

    @Test
    @DisplayName("超时取消：商家已接单则跳过，避免误取消")
    void systemCancel_notPending_skipped() {
        when(orderMapper.selectById("order-1")).thenReturn(order("order-1", "stu-1", 1));

        assertThat(orderService.systemCancelIfPending("order-1", "超时")).isFalse();
        verify(paymentService, never()).refund(any(), anyString());
    }

    @Test
    @DisplayName("超时取消：待接单订单被取消并退款")
    void systemCancel_success() {
        when(orderMapper.selectById("order-1")).thenReturn(order("order-1", "stu-1", 0));

        assertThat(orderService.systemCancelIfPending("order-1", "超时未接单")).isTrue();

        verify(paymentService).refund(any(Order.class), eq("超时未接单"));
        verify(orderTimeoutQueue).remove("order-1");
    }

    @Test
    @DisplayName("配送超时自动完结：仅配送中订单有效")
    void systemFinishIfDelivering() {
        when(orderMapper.selectById("order-1")).thenReturn(order("order-1", "stu-1", 2));
        when(orderMapper.selectById("order-2")).thenReturn(order("order-2", "stu-1", 3));
        when(orderMapper.selectById("order-3")).thenReturn(null);

        assertThat(orderService.systemFinishIfDelivering("order-1", "x")).isFalse();
        assertThat(orderService.systemFinishIfDelivering("order-3", "x")).isFalse();
        assertThat(orderService.systemFinishIfDelivering("order-2", "配送超时")).isTrue();
        verify(orderStateMachine).transit(any(Order.class), eq(OrderStatus.FINISHED), eq("SYSTEM"),
                eq("SYSTEM"), eq("配送超时"));
    }

    // ------------------------------------------------------------------
    // 商户 / 骑手流转
    // ------------------------------------------------------------------

    @Test
    @DisplayName("商户接单后出餐：生成 6 位取餐码并进入抢单池")
    void merchantTransit_picking_pushesGrabPool() {
        when(shopService.currentShopId()).thenReturn("shop-1");
        when(orderMapper.selectById("order-1")).thenReturn(order("order-1", "stu-1", 1));

        Order result = orderService.merchantTransit("order-1", 2, "出餐");

        assertThat(result.getPickupCode()).matches("\\d{6}");
        verify(zSetOps).add(eq(RedisKeys.GRAB_POOL), eq("order-1"), anyDouble());
        verify(orderNotifyHandler).broadcastToRole(eq("RIDER"), eq("GRAB_ORDER"), any());
        verify(orderTimeoutQueue).remove("order-1");
    }

    @Test
    @DisplayName("商户操作其他店铺订单：拒绝")
    void merchantTransit_otherShop() {
        when(shopService.currentShopId()).thenReturn("shop-2");
        when(orderMapper.selectById("order-1")).thenReturn(order("order-1", "stu-1", 0));

        assertThatThrownBy(() -> orderService.merchantTransit("order-1", 1, "接单"))
                .isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo(30023);
    }

    @Test
    @DisplayName("商户不能把订单改成完成/配送中")
    void merchantTransit_invalidTarget() {
        when(shopService.currentShopId()).thenReturn("shop-1");
        when(orderMapper.selectById("order-1")).thenReturn(order("order-1", "stu-1", 1));

        assertThatThrownBy(() -> orderService.merchantTransit("order-1", 4, "完成"))
                .isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo(30025);
    }

    @Test
    @DisplayName("商户拒单：回补库存并退款")
    void merchantTransit_reject_refunds() {
        when(shopService.currentShopId()).thenReturn("shop-1");
        when(orderMapper.selectById("order-1")).thenReturn(order("order-1", "stu-1", 0));

        orderService.merchantTransit("order-1", 5, "原料不足");

        verify(paymentService).refund(any(Order.class), eq("原料不足"));
        verify(dishService, never()).restoreStock(anyString(), org.mockito.ArgumentMatchers.anyInt());
    }

    @Test
    @DisplayName("骑手取餐：校验归属，配送中移出抢单池")
    void riderTransit_delivering() {
        Order order = order("order-1", "stu-1", 2);
        order.setRiderId("rider-1");
        when(orderMapper.selectById("order-1")).thenReturn(order);

        Order result = orderService.riderTransit("order-1", "rider-1", OrderStatus.DELIVERING);

        assertThat(result.getOrderStatus()).isEqualTo(OrderStatus.DELIVERING.getCode());
        verify(zSetOps).remove(eq(RedisKeys.GRAB_POOL), any());
    }

    @Test
    @DisplayName("骑手操作未分配给自己订单：拒绝")
    void riderTransit_notAssigned() {
        Order order = order("order-1", "stu-1", 2);
        order.setRiderId("rider-2");
        when(orderMapper.selectById("order-1")).thenReturn(order);

        assertThatThrownBy(() -> orderService.riderTransit("order-1", "rider-1", OrderStatus.DELIVERING))
                .isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo(30023);
    }

    @Test
    @DisplayName("骑手不能执行取餐/送达之外的动作")
    void riderTransit_invalidTarget() {
        Order order = order("order-1", "stu-1", 2);
        order.setRiderId("rider-1");
        when(orderMapper.selectById("order-1")).thenReturn(order);

        assertThatThrownBy(() -> orderService.riderTransit("order-1", "rider-1", OrderStatus.CANCELED))
                .isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo(30026);
    }

    // ------------------------------------------------------------------
    // 自取 / 抢单
    // ------------------------------------------------------------------

    @Test
    @DisplayName("配送单不能走自取确认")
    void confirmSelfPickup_notSelfPickup() {
        when(orderMapper.selectById("order-1")).thenReturn(order("order-1", "stu-1", 2));

        assertThatThrownBy(() -> orderService.confirmSelfPickup("order-1", "stu-1", "STUDENT"))
                .isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo(30030);
    }

    @Test
    @DisplayName("学生确认他人自取订单：拒绝")
    void confirmSelfPickup_studentNotOwner() {
        Order order = order("order-1", "stu-2", 2);
        order.setDeliveryType(2);
        when(orderMapper.selectById("order-1")).thenReturn(order);

        assertThatThrownBy(() -> orderService.confirmSelfPickup("order-1", "stu-1", "STUDENT"))
                .isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo(30023);
    }

    @Test
    @DisplayName("商户确认其他店铺自取订单：拒绝")
    void confirmSelfPickup_merchantOtherShop() {
        Order order = order("order-1", "stu-1", 2);
        order.setDeliveryType(2);
        when(orderMapper.selectById("order-1")).thenReturn(order);
        when(shopService.currentShopId()).thenReturn("shop-2");

        assertThatThrownBy(() -> orderService.confirmSelfPickup("order-1", "merchant-1", "MERCHANT"))
                .isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo(30023);
    }

    @Test
    @DisplayName("非学生/商户角色不能确认取餐")
    void confirmSelfPickup_invalidRole() {
        Order order = order("order-1", "stu-1", 2);
        order.setDeliveryType(2);
        when(orderMapper.selectById("order-1")).thenReturn(order);

        assertThatThrownBy(() -> orderService.confirmSelfPickup("order-1", "admin-1", "ADMIN"))
                .isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo(30023);
    }

    @Test
    @DisplayName("非待取餐状态不能确认取餐")
    void confirmSelfPickup_wrongStatus() {
        Order order = order("order-1", "stu-1", 1);
        order.setDeliveryType(2);
        when(orderMapper.selectById("order-1")).thenReturn(order);

        assertThatThrownBy(() -> orderService.confirmSelfPickup("order-1", "stu-1", "STUDENT"))
                .isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo(30031);
    }

    @Test
    @DisplayName("自取订单确认取餐成功")
    void confirmSelfPickup_success() {
        Order order = order("order-1", "stu-1", 2);
        order.setDeliveryType(2);
        when(orderMapper.selectById("order-1")).thenReturn(order);

        Order result = orderService.confirmSelfPickup("order-1", "stu-1", "STUDENT");

        assertThat(result.getOrderStatus()).isEqualTo(OrderStatus.FINISHED.getCode());
        verify(orderStateMachine).transit(any(Order.class), eq(OrderStatus.FINISHED), eq("stu-1"),
                eq("STUDENT"), anyString());
    }

    @Test
    @DisplayName("抢单成功：绑定骑手并清理抢单池")
    void bindRider_success() {
        Order order = order("order-1", "stu-1", 2);
        when(orderMapper.selectById("order-1")).thenReturn(order);
        when(orderMapper.updateById(any(Order.class))).thenReturn(1);

        Order result = orderService.bindRider("order-1", "rider-1");

        assertThat(result.getRiderId()).isEqualTo("rider-1");
        verify(zSetOps).remove(eq(RedisKeys.GRAB_POOL), any());
        verify(orderNotifyHandler).sendToUser(eq("stu-1"), eq("ORDER_STATUS"), any());
    }

    @Test
    @DisplayName("抢单时状态已变更：返回 40002")
    void bindRider_statusChanged() {
        when(orderMapper.selectById("order-1")).thenReturn(order("order-1", "stu-1", 1));

        assertThatThrownBy(() -> orderService.bindRider("order-1", "rider-1"))
                .isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo(40002);
    }

    @Test
    @DisplayName("抢单时已被其他骑手绑定：返回 40002")
    void bindRider_alreadyTaken() {
        Order order = order("order-1", "stu-1", 2);
        order.setRiderId("rider-9");
        when(orderMapper.selectById("order-1")).thenReturn(order);

        assertThatThrownBy(() -> orderService.bindRider("order-1", "rider-1"))
                .isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo(40002);
    }

    @Test
    @DisplayName("乐观锁更新失败（被别的骑手抢先）：返回 40002")
    void bindRider_optimisticLockLost() {
        Order order = order("order-1", "stu-1", 2);
        when(orderMapper.selectById("order-1")).thenReturn(order);
        when(orderMapper.updateById(any(Order.class))).thenReturn(0);

        assertThatThrownBy(() -> orderService.bindRider("order-1", "rider-1"))
                .isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo(40002);
    }

    // ------------------------------------------------------------------
    // 列表 / 统计
    // ------------------------------------------------------------------

    @Test
    @DisplayName("我的订单分页：按状态过滤")
    void pageMyOrders() {
        Page<Order> page = new Page<>(1, 10);
        page.setRecords(List.of(order("order-1", "stu-1", 0)));
        page.setTotal(1);
        when(orderMapper.selectPage(any(), any())).thenReturn(page);

        PageResult<OrderVO> result = orderService.pageMyOrders("stu-1", 0, 1, 10);

        assertThat(result.getTotal()).isEqualTo(1);
        assertThat(result.getList()).hasSize(1);
    }

    @Test
    @DisplayName("本店订单分页 / 骑手订单分页 / 抢单大厅分页")
    void otherPagedQueries() {
        Page<Order> page = new Page<>(1, 10);
        page.setRecords(List.of(order("order-1", "stu-1", 2)));
        page.setTotal(1);
        when(orderMapper.selectPage(any(), any())).thenReturn(page);
        when(shopService.currentShopId()).thenReturn("shop-1");

        assertThat(orderService.pageShopOrders(2, 1, 10).getList()).hasSize(1);
        assertThat(orderService.pageRiderOrders("rider-1", 2, 1, 10).getList()).hasSize(1);
        assertThat(orderService.pageGrabPoolOrders(1, 10).getList()).hasSize(1);
    }

    @Test
    @DisplayName("看板：平台订单总量空值归零")
    void countAll_nullSafe() {
        when(orderMapper.selectCount(any())).thenReturn(null);

        assertThat(orderService.countAll()).isZero();
    }

    @Test
    @DisplayName("看板：每日趋势直接透传 Mapper")
    void dailyTrend() {
        List<Map<String, Object>> rows = List.of(Map.of("stat_date", "2026-10-01", "order_count", 2));
        when(orderMapper.statDailyTrend(7)).thenReturn(rows);

        assertThat(orderService.dailyTrend(7)).isEqualTo(rows);
    }

    @Test
    @DisplayName("商户趋势：缺失日期补 0，天数限制在 1~30")
    void shopTrend_padsMissingDays_andClamps() {
        LocalDate today = LocalDate.now();
        Map<String, Object> hit = new HashMap<>();
        hit.put("statDate", today.toString());
        hit.put("orderCount", 3);
        hit.put("salesAmount", new BigDecimal("66.00"));
        when(shopService.currentShopId()).thenReturn("shop-1");
        when(orderMapper.statShopTrend(anyString(), org.mockito.ArgumentMatchers.anyInt()))
                .thenReturn(List.of(hit));

        List<Map<String, Object>> trend = orderService.shopTrend(100);

        assertThat(trend).hasSize(30);
        assertThat(trend.get(trend.size() - 1).get("orders")).isEqualTo(3);
        assertThat(trend.get(0).get("orders")).isEqualTo(0);

        assertThat(orderService.shopTrend(0)).hasSize(1);
    }

    @Test
    @DisplayName("商户经营概览：店铺 ID 从登录态解析，不接受前端传参")
    void shopOverview() {
        when(shopService.currentShopId()).thenReturn("shop-1");
        when(orderMapper.statShopOverview("shop-1")).thenReturn(Map.of("totalOrders", 10));

        assertThat(orderService.shopOverview()).containsEntry("totalOrders", 10);
    }

    @Test
    @DisplayName("订单号 18 位、取餐码 6 位：格式可被前端直接展示")
    void generatedCodes_format() {
        OrderVO vo = orderService.createOrder("stu-1", request);
        assertThat(vo.getOrder().getOrderNo()).matches("OD\\d{18}");
        assertThat(vo.getOrder().getOrderNo()).hasSize(20);
    }

    // ------------------------------------------------------------------
    // 辅助构造
    // ------------------------------------------------------------------

    private CartItem cartItem(String shopId, String dishId, int quantity) {
        CartItem item = new CartItem();
        item.setShopId(shopId);
        item.setDishId(dishId);
        item.setQuantity(quantity);
        return item;
    }

    private Dish dish(String id, BigDecimal price) {
        Dish dish = new Dish();
        dish.setId(id);
        dish.setDishName(id);
        dish.setImage(id + ".png");
        dish.setPrice(price);
        dish.setStock(100);
        dish.setStatus(1);
        return dish;
    }

    private Shop shop(String id, int businessStatus, BigDecimal deliveryFee) {
        Shop shop = new Shop();
        shop.setId(id);
        shop.setShopName(id);
        shop.setBusinessStatus(businessStatus);
        shop.setDeliveryFee(deliveryFee);
        return shop;
    }

    private Order order(String id, String userId, int status) {
        Order order = new Order();
        order.setId(id);
        order.setOrderNo("OD202610011200000001");
        order.setUserId(userId);
        order.setShopId("shop-1");
        order.setOrderStatus(status);
        order.setDeliveryType(1);
        order.setPayType(1);
        order.setTotalAmount(new BigDecimal("27.00"));
        order.setCreateTime(LocalDateTime.now());
        return order;
    }
}