package com.campus.delivery.modules.delivery.service;

import com.baomidou.mybatisplus.extension.service.IService;
import com.campus.delivery.modules.delivery.entity.DeliveryRecord;

public interface DeliveryRecordService extends IService<DeliveryRecord> {
    /**
     * 骑手抢单
     * @param orderId 订单id
     * @param riderId 骑手id
     * @return true成功，false失败（订单已被抢走）
     */
    boolean grabOrder(String orderId, String riderId);
}
