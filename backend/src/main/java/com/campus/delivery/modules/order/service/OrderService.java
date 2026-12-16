package com.campus.delivery.modules.order.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.campus.delivery.common.api.PageResult;
import com.campus.delivery.common.api.ResultCode;
import com.campus.delivery.common.constant.RedisKeys;
import com.campus.delivery.common.enums.CommonEnums;
import com.campus.delivery.common.enums.OrderStatus;
import com.campus.delivery.common.exception.BusinessException;
import com.campus.delivery.modules.cart.entity.CartItem;
import com.campus.delivery.modules.cart.service.CartService;
import com.campus.delivery.modules.dish.entity.Dish;
import com.campus.delivery.modules.delivery.entity.Rider;
import com.campus.delivery.modules.delivery.mapper.RiderMapper;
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
import com.campus.delivery.modules.shop.entity.Shop;
import com.campus.delivery.modules.shop.service.ShopService;
import com.campus.delivery.websocket.OrderNotifyHandler;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

/**
 * 订单服务。主责：成员4。
 *
 * <p>核心流程（需求文档 4.1 下单流程时序）：
 * <pre>
 *   提交订单 → 扣库存 → 生成订单与明细 → 模拟支付 → 记录初始状态 → 清空购物车 → 推送商户
 * </pre>
 *
 * <p>事务边界：扣库存、写订单、写明细、写状态日志在同一事务内，任一失败整体回滚
 * （需求文档 5.6.2 难点二）。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class OrderService {

    private static final int CODE_CART_EMPTY = 30020;
    private static final int CODE_SHOP_CLOSED = 30021;
    private static final int CODE_ORDER_NOT_FOUND = 30022;
    private static final int CODE_NO_PERMISSION = 30023;
    private static final int CODE_CANNOT_CANCEL = 30024;

    private static final DateTimeFormatter ORDER_NO_FORMATTER = DateTimeFormatter.ofPattern("yyyyMMddHHmmss");

    private final OrderMapper orderMapper;
    private final OrderItemMapper orderItemMapper;
    private final OrderStatusLogMapper orderStatusLogMapper;
    private final OrderStateMachine orderStateMachine;
    private final CartService cartService;
    private final DishService dishService;
    private final ShopService shopService;
    private final RiderMapper riderMapper;
    private final OrderNotifyHandler orderNotifyHandler;
    private final RedisTemplate<String, Object> redisTemplate;
    /** ZSet 类结构（抢单池）用纯字符串序列化，member 就是订单ID */
    private final StringRedisTemplate stringRedisTemplate;
    /** 超时未接单延时队列（Redis ZSet），下单入队、接单/取消出队 */
    private final OrderTimeoutQueue orderTimeoutQueue;
    /** 模拟支付：扣余额 / 退款 / 写 payment_record */
    private final com.campus.delivery.modules.payment.service.PaymentService paymentService;
    /** 消息队列生产者：下单成功后异步投递订单消息 */
    private final OrderMessageProducer orderMessageProducer;
    /** Kafka 生产者：同一条订单消息再投一份到 topic，与 RabbitMQ 并行 */
    private final KafkaOrderProducer kafkaOrderProducer;
    private final com.campus.delivery.modules.behavior.service.BehaviorService behaviorService;

    // ==================================================================
    // 学生端
    // ==================================================================

    /**
     * 提交订单（兼容入口：不带幂等键）。
     *
     * <p>老前端或脚本调用这个重载时不启用幂等保护；
     * 前端正常提交请走带 {@code requestId} 的重载。
     */
    @Transactional(rollbackFor = Exception.class)
    public OrderVO createOrder(String userId, CreateOrderRequest request) {
        return createOrder(userId, request, null);
    }

    /**
     * 提交订单（购物车结算 + 模拟支付），带下单幂等保护。
     *
     * <p>三层防护，从快到慢：
     * <ol>
     *   <li><b>Redis 幂等键</b>：{@code SET idempotent:order:{userId}:{requestId} NX EX 300}。
     *       抢到 → 处理；没抢到 → 若值已是订单ID，直接把原订单返回（重复请求得到同一结果）；
     *       值仍是 PROCESSING 说明上一请求还在跑，提示"请勿重复提交"。</li>
     *   <li><b>数据库唯一索引</b>：{@code uk_user_request (user_id, request_id)}。
     *       Redis 不可用或并发穿透时，第二次插入会抛 {@link DuplicateKeyException}，
     *       转成友好提示而不是 500。</li>
     *   <li><b>状态机语义幂等</b>：取消/取餐等后续操作本身有状态前置校验，重复调用不会重复执行。</li>
     * </ol>
     *
     * <p>失败时释放 Redis 键，避免用户因为一次失败（如库存不足）被锁 5 分钟。
     *
     * @param requestId 客户端请求号（前端进入结算页时生成，随 X-Request-Id 传入）；为空则不启用幂等
     */
    @Transactional(rollbackFor = Exception.class)
    public OrderVO createOrder(String userId, CreateOrderRequest request, String requestId) {
        boolean idempotent = requestId != null && !requestId.isBlank();
        String idemKey = idempotent ? RedisKeys.IDEMPOTENT_ORDER + userId + ":" + requestId : null;

        if (idempotent) {
            Boolean acquired;
            try {
                acquired = stringRedisTemplate.opsForValue()
                        .setIfAbsent(idemKey, "PROCESSING", Duration.ofMinutes(5));
            } catch (Exception e) {
                // 幂等组件异常不能阻断下单：退化为只靠数据库唯一索引兜底
                log.warn("幂等键写入失败，本次跳过 Redis 幂等: key={}, err={}", idemKey, e.getMessage());
                acquired = Boolean.TRUE;
                idemKey = null;
            }
            if (!Boolean.TRUE.equals(acquired)) {
                String cached = stringRedisTemplate.opsForValue().get(idemKey);
                if (cached != null && !"PROCESSING".equals(cached)) {
                    Order existed = orderMapper.selectById(cached);
                    if (existed != null) {
                        log.info("幂等命中，返回已创建订单: userId={}, requestId={}, orderId={}",
                                userId, requestId, cached);
                        return buildOrderVO(existed, listItems(existed.getId()));
                    }
                }
                throw new BusinessException(ResultCode.CONFLICT.getCode(), "请求正在处理中，请勿重复提交");
            }
        }

        try {
            OrderVO vo = doCreateOrder(userId, request, requestId);
            if (idemKey != null) {
                stringRedisTemplate.opsForValue()
                        .set(idemKey, vo.getOrder().getId(), Duration.ofMinutes(5));
            }

            // 订单创建成功、事务提交后，投递消息到 MQ（RabbitMQ 与 Kafka 双链路并行）
            Order order = vo.getOrder();
            OrderMessage message = new OrderMessage();
            message.setOrderId(order.getId());
            message.setOrderNo(order.getOrderNo());
            message.setUserId(order.getUserId());
            message.setTotalAmount(order.getTotalAmount());
            message.setCreateTime(LocalDateTime.now());

            // 链路一：RabbitMQ。MQ 不可用不应阻断下单——订单已经落库，
            // 消息丢失属于「可接受降级」，记 WARN 由对账/补偿兜底，而不是让用户看到 500
            try {
                orderMessageProducer.sendOrderCreate(message);
            } catch (Exception e) {
                log.warn("【MQ生产者】RabbitMQ 投递失败，订单已落库，跳过: orderId={}, err={}",
                        order.getId(), e.getMessage());
            }

            // 链路二：Kafka。同样是尽力而为，失败只记日志
            try {
                kafkaOrderProducer.sendOrderCreate(message);
            } catch (Exception e) {
                log.warn("【Kafka生产者】投递失败，订单已落库，跳过: orderId={}, err={}",
                        order.getId(), e.getMessage());
            }

            return vo;
        } catch (DuplicateKeyException e) {
            log.warn("重复提交被数据库唯一索引拦截: userId={}, requestId={}", userId, requestId);
            throw new BusinessException(ResultCode.CONFLICT.getCode(), "该订单已提交，请勿重复提交");
        } catch (RuntimeException e) {
            // 业务失败（库存不足等）释放幂等键，允许用户修正后重试
            if (idemKey != null) {
                try {
                    stringRedisTemplate.delete(idemKey);
                } catch (Exception ignore) {
                    // 释放失败最多等 5 分钟自动过期
                }
            }
            throw e;
        }
    }

    /** 真正的下单逻辑（由带幂等保护的 createOrder 调用） */
    private OrderVO doCreateOrder(String userId, CreateOrderRequest request, String requestId) {
        List<CartItem> selected = cartService.listSelected(userId);
        if (selected.isEmpty()) {
            throw new BusinessException(CODE_CART_EMPTY, "购物车中没有已勾选的商品");
        }

        // 购物车允许多家店：按 shopId 只结算当前店铺，其它店铺的菜保留
        List<CartItem> cartItems;
        if (StringUtils.hasText(request.getShopId())) {
            cartItems = selected.stream()
                    .filter(item -> request.getShopId().equals(item.getShopId()))
                    .toList();
            if (cartItems.isEmpty()) {
                throw new BusinessException(CODE_CART_EMPTY, "该店铺没有已勾选的商品");
            }
        } else {
            String firstShop = selected.get(0).getShopId();
            if (selected.stream().anyMatch(item -> !item.getShopId().equals(firstShop))) {
                throw new BusinessException(30011, "购物车含多家店铺，请指定要结算的店铺");
            }
            cartItems = selected;
        }

        String shopId = cartItems.get(0).getShopId();

        Shop shop = shopService.getDetail(shopId);
        if (shop.getBusinessStatus() == null || shop.getBusinessStatus() != 1) {
            throw new BusinessException(CODE_SHOP_CLOSED, "店铺休息中，暂不接单");
        }

        // 1) 扣减库存并生成明细快照（库存不足会抛异常，整体回滚）
        List<OrderItem> orderItems = new ArrayList<>(cartItems.size());
        BigDecimal goodsAmount = BigDecimal.ZERO;
        for (CartItem cartItem : cartItems) {
            Dish dish = dishService.getDetail(cartItem.getDishId());
            dishService.deductStock(cartItem.getDishId(), cartItem.getQuantity());

            BigDecimal amount = dish.getPrice().multiply(BigDecimal.valueOf(cartItem.getQuantity()));
            OrderItem orderItem = new OrderItem();
            orderItem.setDishId(dish.getId());
            orderItem.setDishName(dish.getDishName());
            orderItem.setDishImage(dish.getImage());
            orderItem.setPrice(dish.getPrice());
            orderItem.setQuantity(cartItem.getQuantity());
            orderItem.setAmount(amount);
            orderItems.add(orderItem);
            goodsAmount = goodsAmount.add(amount);
        }

        // 2) 生成订单
        boolean selfPickup = Integer.valueOf(2).equals(request.getDeliveryType());
        BigDecimal deliveryFee = selfPickup ? BigDecimal.ZERO : defaultFee(shop.getDeliveryFee());

        Order order = new Order();
        order.setOrderNo(generateOrderNo());
        order.setUserId(userId);
        order.setShopId(shopId);
        order.setGoodsAmount(goodsAmount);
        order.setDeliveryFee(deliveryFee);
        order.setTotalAmount(goodsAmount.add(deliveryFee));
        order.setPayType(request.getPayType() == null ? 1 : request.getPayType());
        order.setPayStatus(CommonEnums.PayStatus.PAID.getCode());
        order.setPayTime(LocalDateTime.now());
        order.setOrderStatus(OrderStatus.PENDING_ACCEPT.getCode());
        order.setDeliveryType(request.getDeliveryType() == null ? 1 : request.getDeliveryType());
        order.setReceiver(request.getReceiver());
        order.setReceiverPhone(request.getReceiverPhone());
        order.setAddress(request.getAddress());
        order.setRemark(request.getRemark());
        // 幂等键落库：与 Redis 键、唯一索引共同构成三层防护
        order.setRequestId(requestId);
        order.setVersion(0);
        orderMapper.insert(order);

        // 3) 订单明细
        for (OrderItem orderItem : orderItems) {
            orderItem.setOrderId(order.getId());
            orderItemMapper.insert(orderItem);
        }

        // 3.1) 行为采集：下单也记一条 ORDER（供实时热度与推荐使用，失败不影响下单）
        for (OrderItem orderItem : orderItems) {
            try {
                behaviorService.record(userId, "STUDENT", orderItem.getDishId(), shopId, "ORDER");
            } catch (Exception e) {
                log.warn("【行为采集】下单行为记录失败，不影响下单: dishId={}, err={}",
                        orderItem.getDishId(), e.getMessage());
            }
        }

        // 3.5) 收款：余额支付扣 student.balance（不足则抛异常回滚整单），并写 payment_record
        paymentService.charge(order, userId);

        // 4) 初始状态流转记录
        OrderStatusLog statusLog = new OrderStatusLog();
        statusLog.setOrderId(order.getId());
        statusLog.setFromStatus(null);
        statusLog.setToStatus(OrderStatus.PENDING_ACCEPT.getCode());
        statusLog.setOperatorId(userId);
        statusLog.setOperatorRole("STUDENT");
        statusLog.setReason("学生提交订单");
        orderStatusLogMapper.insert(statusLog);

        // 5) 只清空已结算店铺的购物车项，其它店铺的菜保留
        cartService.removeItems(userId, cartItems.stream().map(CartItem::getId).toList());

        // 6) 实时通知商户有新订单
        notifyMerchantNewOrder(shopId, order);

        // 7) 放入超时未接单延时队列：到期后若仍是「待接单」，由 OrderTimeoutSweeper 自动取消
        orderTimeoutQueue.enqueue(order.getId());

        log.info("订单创建成功: orderNo={}, userId={}, amount={}", order.getOrderNo(), userId, order.getTotalAmount());
        orderNotifyHandler.systemMessage(order.getId(), systemChatTip(OrderStatus.PENDING_ACCEPT));
        return buildOrderVO(order, orderItems);
    }

    /** 我的订单列表 */
    public PageResult<OrderVO> pageMyOrders(String userId, Integer status, long pageNum, long pageSize) {
        Page<Order> page = orderMapper.selectPage(Page.of(pageNum, pageSize),
                new LambdaQueryWrapper<Order>()
                        .eq(Order::getUserId, userId)
                        .eq(status != null, Order::getOrderStatus, status)
                        .orderByDesc(Order::getCreateTime));
        List<OrderVO> list = new ArrayList<>(page.getRecords().size());
        for (Order order : page.getRecords()) {
            list.add(buildOrderVO(order, listItems(order.getId())));
        }
        return PageResult.of(page.getTotal(), page.getCurrent(), page.getSize(), list);
    }

    /** 订单详情（含越权校验） */
    public OrderVO getDetail(String orderId, String userId, String role) {
        Order order = requireOrder(orderId);
        if ("STUDENT".equals(role) && !userId.equals(order.getUserId())) {
            throw new BusinessException(CODE_NO_PERMISSION, "无权查看他人订单");
        }
        if ("RIDER".equals(role) && !userId.equals(order.getRiderId())) {
            throw new BusinessException(CODE_NO_PERMISSION, "无权查看未分配的订单");
        }
        return buildOrderVO(order, listItems(orderId));
    }

    /** 学生取消订单（仅待接单状态可取消，取消后回补库存） */
    @Transactional(rollbackFor = Exception.class)
    public void cancelByStudent(String userId, String orderId, String reason) {
        Order order = requireOrder(orderId);
        if (!userId.equals(order.getUserId())) {
            throw new BusinessException(CODE_NO_PERMISSION, "无权操作他人订单");
        }
        if (!OrderStatus.of(order.getOrderStatus()).equals(OrderStatus.PENDING_ACCEPT)) {
            throw new BusinessException(CODE_CANNOT_CANCEL, "订单已被商家接单，无法直接取消，请联系商家或提交客服工单");
        }
        orderStateMachine.transit(order, OrderStatus.CANCELED, userId, "STUDENT", reason);
        // 已取消，不再需要超时扫描
        orderTimeoutQueue.remove(orderId);
        restoreStock(orderId);
        // 退款：条件更新 pay_status 1→2 抢到退款权才回补余额，天然防重复退款
        paymentService.refund(order, reason);
        orderNotifyHandler.sendToUser(userId, "ORDER_STATUS", statusPayload(order));
    }

    /**
     * 系统自动取消超时未接单的订单（供 {@code OrderTimeoutSweeper} 调用）。
     *
     * <p>只在订单仍处于「待接单」时执行，避免把商户已接单的订单误取消
     * —— 延时队列里的成员可能在到期前就已经被接单出队，这里再校验一次状态。
     *
     * @return true 表示本次确实取消了订单
     */
    @Transactional(rollbackFor = Exception.class)
    public boolean systemCancelIfPending(String orderId, String reason) {
        Order order = orderMapper.selectById(orderId);
        if (order == null) {
            return false;
        }
        OrderStatus before = OrderStatus.of(order.getOrderStatus());
        if (before != OrderStatus.PENDING_ACCEPT) {
            return false;
        }
        order = orderStateMachine.transit(order, OrderStatus.CANCELED, "SYSTEM", "SYSTEM", reason);
        restoreStock(orderId);
        paymentService.refund(order, reason);
        // 无论这条订单是从延时队列还是从「兜底对账」捞出来的，取消后都要清出队列 + 清重试计数
        orderTimeoutQueue.remove(orderId);
        notifyOrderStatus(order, before);
        log.warn("系统自动取消超时订单: orderId={}, reason={}", orderId, reason);
        return true;
    }

    /**
     * 系统自动完结「配送中」超时订单（供 {@code DeliveryAutoFinishTask} 调用）。
     *
     * <p>补的是一个真实漏洞：{@code DELIVERING → FINISHED} 只能由骑手点「送达」触发，
     * 骑手漏点、手机没电、离职等情况会让订单永久停在「配送中」——
     * 学生无法确认收货，评价更是无从谈起（评价要求订单已完成）。
     * 这里按「最后一次状态变更超过 N 小时」兜底完结，仍走状态机 + 通知，
     * 与骑手正常送达的路径完全一致。
     *
     * @return true 表示本次确实完结了订单
     */
    @Transactional(rollbackFor = Exception.class)
    public boolean systemFinishIfDelivering(String orderId, String reason) {
        Order order = orderMapper.selectById(orderId);
        if (order == null) {
            return false;
        }
        OrderStatus before = OrderStatus.of(order.getOrderStatus());
        if (before != OrderStatus.DELIVERING) {
            return false;
        }
        order = orderStateMachine.transit(order, OrderStatus.FINISHED, "SYSTEM", "SYSTEM", reason);
        notifyOrderStatus(order, before);
        log.warn("订单配送超时自动完结: orderId={}, reason={}", orderId, reason);
        return true;
    }

    // ==================================================================
    // 商户端
    // ==================================================================

    /** 本店订单列表 */
    public PageResult<OrderVO> pageShopOrders(Integer status, long pageNum, long pageSize) {
        String shopId = shopService.currentShopId();
        Page<Order> page = orderMapper.selectPage(Page.of(pageNum, pageSize),
                new LambdaQueryWrapper<Order>()
                        .eq(Order::getShopId, shopId)
                        .eq(status != null, Order::getOrderStatus, status)
                        .orderByDesc(Order::getCreateTime));
        List<OrderVO> list = new ArrayList<>(page.getRecords().size());
        for (Order order : page.getRecords()) {
            list.add(buildOrderVO(order, listItems(order.getId())));
        }
        return PageResult.of(page.getTotal(), page.getCurrent(), page.getSize(), list);
    }

    /**
     * 商户状态流转。
     *
     * @param target 1 接单（备餐中）/ 2 已出餐（待取餐，进入抢单池）/ 5 拒单（已取消）
     */
    @Transactional(rollbackFor = Exception.class)
    public Order merchantTransit(String orderId, Integer target, String reason) {
        Order order = requireOrder(orderId);
        if (!shopService.currentShopId().equals(order.getShopId())) {
            throw new BusinessException(CODE_NO_PERMISSION, "无权操作其他店铺的订单");
        }
        OrderStatus targetStatus = OrderStatus.of(target);
        if (targetStatus != OrderStatus.PREPARING
                && targetStatus != OrderStatus.PENDING_PICKUP
                && targetStatus != OrderStatus.CANCELED) {
            throw new BusinessException(30025, "商户只能执行接单、出餐、拒单操作");
        }

        OrderStatus before = OrderStatus.of(order.getOrderStatus());
        order = orderStateMachine.transit(order, targetStatus, shopService.getMerchantUserId(order.getShopId()),
                "MERCHANT", reason);

        // 出餐：生成取餐码并进入骑手抢单池
        if (targetStatus == OrderStatus.PENDING_PICKUP) {
            order.setPickupCode(generatePickupCode());
            orderMapper.updateById(order);
            pushToGrabPool(order);
        }
        // 商户已接单/拒单：订单离开「待接单」，从超时队列移除，避免被自动取消
        orderTimeoutQueue.remove(orderId);
        // 拒单：回补库存并退款
        if (targetStatus == OrderStatus.CANCELED) {
            restoreStock(orderId);
            paymentService.refund(order, reason);
        }

        notifyOrderStatus(order, before);
        return order;
    }

    // ==================================================================
    // 骑手端（由 delivery 模块调用）
    // ==================================================================

    /** 骑手取餐 / 送达 */
    @Transactional(rollbackFor = Exception.class)
    public Order riderTransit(String orderId, String riderId, OrderStatus target) {
        Order order = requireOrder(orderId);
        if (riderId != null && !riderId.equals(order.getRiderId())) {
            throw new BusinessException(CODE_NO_PERMISSION, "该订单未分配给当前骑手");
        }
        if (target != OrderStatus.DELIVERING && target != OrderStatus.FINISHED) {
            throw new BusinessException(30026, "骑手只能执行取餐、送达操作");
        }
        OrderStatus before = OrderStatus.of(order.getOrderStatus());
        order = orderStateMachine.transit(order, target, riderId, "RIDER", null);

        if (target == OrderStatus.DELIVERING) {
            removeFromGrabPool(orderId);
        }
        notifyOrderStatus(order, before);
        return order;
    }

    // ==================================================================
    // 自取订单：最后一公里（学生或商户确认取餐）
    // ==================================================================

    /**
     * 自取订单确认取餐（2 待取餐 → 4 已完成）。
     *
     * <p>为什么需要这个接口：自取订单不进抢单池（{@link #pushToGrabPool} 对
     * deliveryType=2 直接返回），所以没有骑手来完成「取餐 → 送达」；
     * 而 {@link #merchantTransit} 又不允许商户把订单置为已完成。
     * 缺少这条路径时，自取订单会永久停在「待取餐」，学生也永远无法评价
     * （{@code ReviewService} 要求订单已完成）。
     *
     * <p>为什么学生和商户都能点：现实中商家忙起来可能来不及点确认，
     * 允许学生自助确认可避免订单卡死。谁先点谁生效，
     * 后点的一方会收到「订单当前为「已完成」」的提示，不会重复完成。
     *
     * <p>权限：学生只能确认自己的订单，商户只能确认本店订单（店铺从登录态解析，不接受前端传参）。
     *
     * @param orderId      订单ID
     * @param operatorId   操作人ID（学生ID，或商户的 sys_user.id）
     * @param operatorRole 操作人角色：STUDENT / MERCHANT
     */
    @Transactional(rollbackFor = Exception.class)
    public Order confirmSelfPickup(String orderId, String operatorId, String operatorRole) {
        Order order = requireOrder(orderId);
        if (!Integer.valueOf(2).equals(order.getDeliveryType())) {
            throw new BusinessException(30030, "该订单为骑手配送，请由骑手完成送达");
        }

        if ("STUDENT".equalsIgnoreCase(operatorRole)) {
            if (!operatorId.equals(order.getUserId())) {
                throw new BusinessException(CODE_NO_PERMISSION, "无权操作他人的订单");
            }
        } else if ("MERCHANT".equalsIgnoreCase(operatorRole)) {
            if (!shopService.currentShopId().equals(order.getShopId())) {
                throw new BusinessException(CODE_NO_PERMISSION, "无权操作其他店铺的订单");
            }
        } else {
            throw new BusinessException(CODE_NO_PERMISSION, "只有下单学生或店铺商户可以确认取餐");
        }

        OrderStatus before = OrderStatus.of(order.getOrderStatus());
        if (before != OrderStatus.PENDING_PICKUP) {
            throw new BusinessException(30031,
                    "订单当前为「" + before.getDesc() + "」，只有「待取餐」可以确认取餐");
        }

        order = orderStateMachine.transit(order, OrderStatus.FINISHED, operatorId, operatorRole,
                "自取订单确认取餐");
        notifyOrderStatus(order, before);
        log.info("自取订单完成: orderId={}, operator={}({})", orderId, operatorId, operatorRole);
        return order;
    }

    /** 查询订单实体（供 delivery 模块抢单校验使用） */
    public Order requireOrder(String orderId) {
        Order order = orderMapper.selectById(orderId);
        if (order == null) {
            throw new BusinessException(CODE_ORDER_NOT_FOUND, "订单不存在");
        }
        return order;
    }

    /**
     * 数据看板：近 N 天订单量与销售额趋势（供成员3的管理端调用）。
     *
     * @return 每项含 stat_date / order_count / sales_amount
     */
    public List<Map<String, Object>> dailyTrend(int days) {
        return orderMapper.statDailyTrend(days);
    }

    /**
     * 商户端经营概览：本店订单聚合指标。
     *
     * <p>店铺归属从登录态解析（{@code currentShopId}），不接受前端传参，
     * 保证商户只能看到自己店铺的数据。
     */
    public Map<String, Object> shopOverview() {
        return orderMapper.statShopOverview(shopService.currentShopId());
    }

    /**
     * 商户端「近 N 天经营趋势」。
     *
     * <p>数据库只在有订单的日期返回行，这里按自然日补齐 0：
     * 少一天的柱子比直接缺一根更容易被误读成「接口挂了」。
     *
     * @param days 天数，限制在 1~30，防止前端传个 3650 把库扫穿
     */
    public List<Map<String, Object>> shopTrend(int days) {
        int span = Math.max(1, Math.min(days, 30));
        Map<String, Map<String, Object>> byDate = new HashMap<>();
        for (Map<String, Object> row : orderMapper.statShopTrend(shopService.currentShopId(), span)) {
            byDate.put(String.valueOf(row.get("statDate")), row);
        }
        List<Map<String, Object>> trend = new ArrayList<>(span);
        LocalDate today = LocalDate.now();
        for (int i = span - 1; i >= 0; i--) {
            String date = today.minusDays(i).toString();
            Map<String, Object> hit = byDate.get(date);
            Map<String, Object> item = new HashMap<>(4);
            item.put("date", date);
            item.put("orders", hit == null ? 0 : hit.get("orderCount"));
            item.put("sales", hit == null ? 0 : hit.get("salesAmount"));
            trend.add(item);
        }
        return trend;
    }

    /** 平台级订单总量（数据看板核心指标） */
    public long countAll() {
        Long total = orderMapper.selectCount(null);
        return total == null ? 0L : total;
    }

    /** 骑手的历史配送订单 */
    public PageResult<Order> pageRiderOrders(String riderId, Integer status, long pageNum, long pageSize) {
        Page<Order> page = orderMapper.selectPage(Page.of(pageNum, pageSize),
                new LambdaQueryWrapper<Order>()
                        .eq(Order::getRiderId, riderId)
                        .eq(status != null, Order::getOrderStatus, status)
                        .orderByDesc(Order::getCreateTime));
        return PageResult.of(page.getTotal(), page.getCurrent(), page.getSize(), page.getRecords());
    }

    /**
     * 骑手订单大厅：待取餐且尚未被抢的订单。
     *
     * <p>数据来源以数据库为准，Redis 抢单池（{@code RedisKeys.GRAB_POOL}）只用于
     * 快速判断与广播；缓存失效时可直接回源数据库。
     */
    public PageResult<Order> pageGrabPoolOrders(long pageNum, long pageSize) {
        Page<Order> page = orderMapper.selectPage(Page.of(pageNum, pageSize),
                new LambdaQueryWrapper<Order>()
                        .eq(Order::getOrderStatus, OrderStatus.PENDING_PICKUP.getCode())
                        .isNull(Order::getRiderId)
                        .eq(Order::getDeliveryType, 1)
                        .orderByAsc(Order::getCreateTime));
        return PageResult.of(page.getTotal(), page.getCurrent(), page.getSize(), page.getRecords());
    }

    /**
     * 抢单成功后绑定骑手。
     *
     * <p>状态保持「待取餐」，等骑手到店「确认取餐」后才进入「配送中」，
     * 与订单状态机 {@link OrderStatus#allowedNext()} 的约束保持一致。
     */
    @Transactional(rollbackFor = Exception.class)
    public Order bindRider(String orderId, String riderId) {
        Order order = requireOrder(orderId);
        if (!OrderStatus.PENDING_PICKUP.equals(OrderStatus.of(order.getOrderStatus()))) {
            throw new BusinessException(40002, "手慢了，订单已被抢走或状态已变更");
        }
        if (order.getRiderId() != null) {
            throw new BusinessException(40002, "手慢了，订单已被其他骑手抢走");
        }
        order.setRiderId(riderId);
        int rows = orderMapper.updateById(order);   // 带乐观锁 version：WHERE id=? AND version=?
        if (rows == 0) {
            // 版本号已变 = 别的骑手抢先绑定了
            throw new BusinessException(40002, "手慢了，订单已被其他骑手抢走");
        }
        removeFromGrabPool(orderId);

        Order latest = requireOrder(orderId);
        orderNotifyHandler.sendToUser(latest.getUserId(), "ORDER_STATUS", statusPayload(latest));
        String merchantUserId = shopService.getMerchantUserId(latest.getShopId());
        if (merchantUserId != null) {
            orderNotifyHandler.sendToUser(merchantUserId, "ORDER_STATUS", statusPayload(latest));
        }
        return latest;
    }

    // ==================================================================
    // 内部方法
    // ==================================================================

    private List<OrderItem> listItems(String orderId) {
        return orderItemMapper.selectList(new LambdaQueryWrapper<OrderItem>()
                .eq(OrderItem::getOrderId, orderId));
    }

    private OrderVO buildOrderVO(Order order, List<OrderItem> items) {
        OrderVO vo = new OrderVO();
        vo.setOrder(order);
        vo.setItems(items);
        vo.setStatusDesc(OrderStatus.of(order.getOrderStatus()).getDesc());
        return vo;
    }

    private String generateOrderNo() {
        return "OD" + LocalDateTime.now().format(ORDER_NO_FORMATTER)
                + String.format("%04d", ThreadLocalRandom.current().nextInt(10000));
    }

    /** 取餐码：6 位数字，商户出餐时生成（需求文档 7.3.1） */
    private String generatePickupCode() {
        return String.format("%06d", ThreadLocalRandom.current().nextInt(1_000_000));
    }

    private BigDecimal defaultFee(BigDecimal fee) {
        return fee == null ? BigDecimal.ZERO : fee;
    }

    /** 回补订单内全部菜品库存 */
    private void restoreStock(String orderId) {
        for (OrderItem item : listItems(orderId)) {
            dishService.restoreStock(item.getDishId(), item.getQuantity());
        }
    }

    private void notifyMerchantNewOrder(String shopId, Order order) {
        String merchantUserId = shopService.getMerchantUserId(shopId);
        if (merchantUserId != null) {
            orderNotifyHandler.sendToUser(merchantUserId, "NEW_ORDER", statusPayload(order));
        }
    }

    private void notifyOrderStatus(Order order, OrderStatus before) {
        Map<String, Object> payload = statusPayload(order);
        payload.put("beforeStatus", before.getCode());
        orderNotifyHandler.sendToUser(order.getUserId(), "ORDER_STATUS", payload);
        String merchantUserId = shopService.getMerchantUserId(order.getShopId());
        if (merchantUserId != null) {
            orderNotifyHandler.sendToUser(merchantUserId, "ORDER_STATUS", payload);
        }
        if (order.getRiderId() != null) {
            // orders.rider_id 是骑手档案主键，推送通道要的是登录账号 sys_user.id
            Rider rider = riderMapper.selectById(order.getRiderId());
            if (rider != null && StringUtils.hasText(rider.getUserId())) {
                orderNotifyHandler.sendToUser(rider.getUserId(), "ORDER_STATUS", payload);
            }
        }
        // 状态变化自动在订单群聊里留一条系统消息（学生 / 商家 / 骑手 / 客服都看得到）
        orderNotifyHandler.systemMessage(order.getId(),
                systemChatTip(OrderStatus.of(order.getOrderStatus())));
    }

    private Map<String, Object> statusPayload(Order order) {
        Map<String, Object> payload = new HashMap<>(6);
        payload.put("orderId", order.getId());
        payload.put("orderNo", order.getOrderNo());
        payload.put("status", order.getOrderStatus());
        payload.put("statusDesc", OrderStatus.of(order.getOrderStatus()).getDesc());
        return payload;
    }

    /** 订单状态 -> 群聊里的系统提示文案（外卖平台惯例） */
    private String systemChatTip(OrderStatus status) {
        switch (status) {
            case PENDING_ACCEPT:
                return "订单已提交，正在等待商家接单";
            case PREPARING:
                return "商家已接单，正在为您备餐";
            case PENDING_PICKUP:
                return "餐品已备好，等待骑手取餐";
            case DELIVERING:
                return "骑手已取餐，正在配送途中";
            case FINISHED:
                return "订单已送达，感谢您的使用";
            case CANCELED:
                return "订单已取消";
            case APPEALING:
                return "用户发起申诉，客服将介入处理";
            default:
                return "订单状态更新为：" + status.getDesc();
        }
    }

    // ------------------------------------------------------------------
    // 场景 4（PPT 第 13 页）：骑手抢单池
    //   结构：ZSet —— delivery:grab:pool，member = 订单 ID，score = 出餐时间戳
    //   为什么不设 TTL：池子靠业务事件增删，有单就留着，不能自己过期
    //   一致性：以数据库为准 —— 大厅列表实际查的是 rider_id IS NULL 的订单，
    //           Redis 只负责「快速筛出哪些单可抢」，即使池子脏了也不影响正确性
    //   出餐时 ZADD，抢单成功 / 接单 / 取消时 ZREM
    // ------------------------------------------------------------------
    /** 订单进入骑手抢单池（Redis 有序集合，避免高频读压库） */
    private void pushToGrabPool(Order order) {
        if (!Integer.valueOf(1).equals(order.getDeliveryType())) {
            return; // 自取订单不进入抢单池
        }
        // 用 StringRedisTemplate：member 就是订单ID，纯字符串才便于 redis-cli 排查
        stringRedisTemplate.opsForZSet().add(RedisKeys.GRAB_POOL, order.getId(),
                System.currentTimeMillis());
        orderNotifyHandler.broadcastToRole("RIDER", "GRAB_ORDER", statusPayload(order));
    }

    private void removeFromGrabPool(String orderId) {
        stringRedisTemplate.opsForZSet().remove(RedisKeys.GRAB_POOL, orderId);
    }
}
