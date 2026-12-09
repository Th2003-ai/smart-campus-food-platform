package com.campus.delivery.modules.log.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.campus.delivery.modules.log.entity.OperationLog;
import org.apache.ibatis.annotations.Mapper;

/** 操作日志数据访问 */
@Mapper
public interface OperationLogMapper extends BaseMapper<OperationLog> {
}
