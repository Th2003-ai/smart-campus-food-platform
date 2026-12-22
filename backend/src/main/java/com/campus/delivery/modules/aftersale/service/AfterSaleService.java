package com.campus.delivery.modules.aftersale.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.campus.delivery.common.api.PageResult;
import com.campus.delivery.common.enums.CommonEnums;
import com.campus.delivery.common.enums.OrderStatus;
import com.campus.delivery.common.exception.BusinessException;
import com.campus.delivery.modules.aftersale.dto.AfterSaleApplyRequest;
import com.campus.delivery.modules.aftersale.entity.AfterSale;
import com.campus.delivery.modules.aftersale.mapper.AfterSaleMapper;
import com.campus.delivery.modules.order.entity.Order;
import com.campus.delivery.modules.order.mapper.OrderMapper;
import com.campus.delivery.modules.order.service.OrderStateMachine;
import com.campus.delivery.modules.payment.service.PaymentService;
import com.campus.delivery.modules.shop.entity.Shop;
import com.campus.delivery.modules.shop.mapper.ShopMapper;
import com.campus.delivery.modules.shop.service.ShopService;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;

/**
 * 售后闭环：学生申请 → 商家同意/拒绝 → 平台仲裁 → 退款。
 * 订单状态复用 FINISHED → APPEALING → FINISHED/CANCELED。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AfterSaleService {

    private static final DateTimeFormatter NO_FORMAT = DateTimeFormatter.ofPattern("yyyyMMddHHmmss");
    private static final Set<Integer> ACTIVE_STATUS = Set.of(
            CommonEnums.AfterSaleStatus.PENDING_MERCHANT.getCode(),
            CommonEnums.AfterSaleStatus.PENDING_PLATFORM.getCode(),
            CommonEnums.AfterSaleStatus.REFUNDED.getCode());

    private final AfterSaleMapper afterSaleMapper;
    private final OrderMapper orderMapper;
    private final ShopMapper shopMapper;
    private final ShopService shopService;
    private final OrderStateMachine orderStateMachine;
    private final PaymentService paymentService;
    private final ObjectMapper objectMapper;

    @Transactional(rollbackFor = Exception.class)
    public AfterSale apply(String userId, AfterSaleApplyRequest request) {
        Order order = orderMapper.selectById(request.getOrderId());
        if (order == null) {
            throw new BusinessException("订单不存在");
        }
        if (!userId.equals(order.getUserId())) {
            throw new BusinessException("只能对自己的订单申请售后");
        }
        if (!Integer.valueOf(CommonEnums.PayStatus.PAID.getCode()).equals(order.getPayStatus())) {
            throw new BusinessException("订单未支付或已退款，不能申请售后");
        }
        if (!Integer.valueOf(OrderStatus.FINISHED.getCode()).equals(order.getOrderStatus())) {
            throw new BusinessException("仅已完成订单支持售后；未接单订单请直接取消");
        }
        Long active = afterSaleMapper.selectCount(new LambdaQueryWrapper<AfterSale>()
                .eq(AfterSale::getOrderId, order.getId())
                .in(AfterSale::getStatus, ACTIVE_STATUS));
        if (active != null && active > 0) {
            throw new BusinessException("该订单已有进行中或已退款的售后申请");
        }
        Shop shop = shopMapper.selectById(order.getShopId());
        if (shop == null || !StringUtils.hasText(shop.getMerchantId())) {
            throw new BusinessException("订单所属店铺信息异常");
        }

        AfterSale afterSale = new AfterSale();
        afterSale.setAfterSaleNo("AS" + LocalDateTime.now().format(NO_FORMAT)
                + ThreadLocalRandom.current().nextInt(1000, 10000));
        afterSale.setOrderId(order.getId());
        afterSale.setOrderNo(order.getOrderNo());
        afterSale.setUserId(userId);
        afterSale.setMerchantId(shop.getMerchantId());
        afterSale.setType(StringUtils.hasText(request.getType()) ? request.getType() : "REFUND");
        afterSale.setReason(request.getReason().trim());
        afterSale.setDescription(StringUtils.hasText(request.getDescription()) ? request.getDescription().trim() : null);
        afterSale.setEvidence(writeEvidence(request.getEvidence()));
        afterSale.setApplyAmount(order.getTotalAmount());
        afterSale.setStatus(CommonEnums.AfterSaleStatus.PENDING_MERCHANT.getCode());
        afterSale.setCreateTime(LocalDateTime.now());
        afterSale.setUpdateTime(LocalDateTime.now());
        afterSaleMapper.insert(afterSale);

        orderStateMachine.transit(order, OrderStatus.APPEALING, userId, "STUDENT", "申请售后：" + afterSale.getReason());
        log.info("学生提交售后: afterSaleNo={}, orderId={}, userId={}", afterSale.getAfterSaleNo(), order.getId(), userId);
        return afterSale;
    }

    public List<AfterSale> listMine(String userId) {
        return afterSaleMapper.selectList(new LambdaQueryWrapper<AfterSale>()
                .eq(AfterSale::getUserId, userId)
                .orderByDesc(AfterSale::getCreateTime));
    }

    public PageResult<AfterSale> merchantPage(Integer status, long pageNum, long pageSize) {
        String merchantId = shopService.currentMerchantId();
        Page<AfterSale> page = afterSaleMapper.selectPage(Page.of(pageNum, pageSize),
                new LambdaQueryWrapper<AfterSale>()
                        .eq(AfterSale::getMerchantId, merchantId)
                        .eq(status != null, AfterSale::getStatus, status)
                        .orderByAsc(AfterSale::getStatus)
                        .orderByDesc(AfterSale::getCreateTime));
        return PageResult.of(page.getTotal(), page.getCurrent(), page.getSize(), page.getRecords());
    }

    public PageResult<AfterSale> adminPage(Integer status, long pageNum, long pageSize) {
        Page<AfterSale> page = afterSaleMapper.selectPage(Page.of(pageNum, pageSize),
                new LambdaQueryWrapper<AfterSale>()
                        .eq(status != null, AfterSale::getStatus, status)
                        .orderByAsc(AfterSale::getStatus)
                        .orderByDesc(AfterSale::getCreateTime));
        return PageResult.of(page.getTotal(), page.getCurrent(), page.getSize(), page.getRecords());
    }

    @Transactional(rollbackFor = Exception.class)
    public AfterSale cancelByStudent(String id, String userId) {
        AfterSale afterSale = requireOrdered(id, userId);
        requireStatus(afterSale, CommonEnums.AfterSaleStatus.PENDING_MERCHANT,
                CommonEnums.AfterSaleStatus.PENDING_PLATFORM);
        Order order = requireOrder(afterSale);
        orderStateMachine.transit(order, OrderStatus.FINISHED, userId, "STUDENT", "学生撤销售后申请");
        afterSale.setStatus(CommonEnums.AfterSaleStatus.CANCELED.getCode());
        afterSale.setFinishTime(LocalDateTime.now());
        afterSale.setUpdateTime(LocalDateTime.now());
        afterSaleMapper.updateById(afterSale);
        return afterSale;
    }

    @Transactional(rollbackFor = Exception.class)
    public AfterSale approveByMerchant(String id, String operatorId, String reply) {
        AfterSale afterSale = requireForMerchant(id);
        requireStatus(afterSale, CommonEnums.AfterSaleStatus.PENDING_MERCHANT);
        afterSale.setMerchantReply(reply);
        return refund(afterSale, operatorId, "MERCHANT", reply);
    }

    @Transactional(rollbackFor = Exception.class)
    public AfterSale rejectByMerchant(String id, String operatorId, String reply) {
        AfterSale afterSale = requireForMerchant(id);
        requireStatus(afterSale, CommonEnums.AfterSaleStatus.PENDING_MERCHANT);
        afterSale.setMerchantReply(reply);
        afterSale.setStatus(CommonEnums.AfterSaleStatus.PENDING_PLATFORM.getCode());
        afterSale.setHandlerId(operatorId);
        afterSale.setUpdateTime(LocalDateTime.now());
        afterSaleMapper.updateById(afterSale);
        return afterSale;
    }

    @Transactional(rollbackFor = Exception.class)
    public AfterSale arbitrate(String id, String operatorId, boolean approved, String reply) {
        AfterSale afterSale = afterSaleMapper.selectById(id);
        if (afterSale == null) {
            throw new BusinessException("售后申请不存在");
        }
        requireStatus(afterSale, CommonEnums.AfterSaleStatus.PENDING_PLATFORM);
        afterSale.setPlatformReply(reply);
        if (approved) {
            return refund(afterSale, operatorId, "ADMIN", reply);
        }
        Order order = requireOrder(afterSale);
        orderStateMachine.transit(order, OrderStatus.FINISHED, operatorId, "ADMIN", "平台驳回售后：" + (reply == null ? "" : reply));
        afterSale.setStatus(CommonEnums.AfterSaleStatus.REJECTED.getCode());
        afterSale.setHandlerId(operatorId);
        afterSale.setFinishTime(LocalDateTime.now());
        afterSale.setUpdateTime(LocalDateTime.now());
        afterSaleMapper.updateById(afterSale);
        return afterSale;
    }

    private AfterSale refund(AfterSale afterSale, String operatorId, String role, String reply) {
        Order order = requireOrder(afterSale);
        orderStateMachine.transit(order, OrderStatus.CANCELED, operatorId, role, "售后通过：" + (reply == null ? "" : reply));
        boolean refunded = paymentService.refund(order, "售后退款：" + afterSale.getReason());
        if (!refunded) {
            throw new BusinessException("订单当前不可退款（可能已退款或未支付）");
        }
        afterSale.setStatus(CommonEnums.AfterSaleStatus.REFUNDED.getCode());
        afterSale.setApprovedAmount(order.getTotalAmount());
        afterSale.setHandlerId(operatorId);
        afterSale.setFinishTime(LocalDateTime.now());
        afterSale.setUpdateTime(LocalDateTime.now());
        afterSaleMapper.updateById(afterSale);
        log.info("售后退款完成: afterSaleNo={}, orderId={}, amount={}, operator={}({})",
                afterSale.getAfterSaleNo(), order.getId(), order.getTotalAmount(), operatorId, role);
        return afterSale;
    }

    private AfterSale requireOrdered(String id, String userId) {
        AfterSale afterSale = afterSaleMapper.selectById(id);
        if (afterSale == null) {
            throw new BusinessException("售后申请不存在");
        }
        if (!userId.equals(afterSale.getUserId())) {
            throw new BusinessException("无权操作该售后申请");
        }
        return afterSale;
    }

    private AfterSale requireForMerchant(String id) {
        AfterSale afterSale = afterSaleMapper.selectById(id);
        if (afterSale == null) {
            throw new BusinessException("售后申请不存在");
        }
        if (!shopService.currentMerchantId().equals(afterSale.getMerchantId())) {
            throw new BusinessException("无权处理该售后申请");
        }
        return afterSale;
    }

    private Order requireOrder(AfterSale afterSale) {
        Order order = orderMapper.selectById(afterSale.getOrderId());
        if (order == null) {
            throw new BusinessException("售后关联订单不存在");
        }
        if (!Integer.valueOf(OrderStatus.APPEALING.getCode()).equals(order.getOrderStatus())) {
            throw new BusinessException("订单当前不在申诉中，无法继续处理售后");
        }
        return order;
    }

    private void requireStatus(AfterSale afterSale, CommonEnums.AfterSaleStatus... allowed) {
        Set<Integer> codes = new LinkedHashSet<>();
        for (CommonEnums.AfterSaleStatus status : allowed) {
            codes.add(status.getCode());
        }
        if (!codes.contains(afterSale.getStatus())) {
            throw new BusinessException("当前售后状态不允许该操作");
        }
    }

    private String writeEvidence(List<String> evidence) {
        if (evidence == null || evidence.isEmpty()) {
            return "[]";
        }
        try {
            return objectMapper.writeValueAsString(evidence);
        } catch (Exception e) {
            throw new BusinessException("售后凭证格式不正确");
        }
    }
}
