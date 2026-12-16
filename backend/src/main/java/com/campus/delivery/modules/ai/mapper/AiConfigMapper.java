package com.campus.delivery.modules.ai.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.campus.delivery.modules.ai.entity.AiConfig;
import org.apache.ibatis.annotations.Mapper;

/**
 * 大模型配置数据访问。
 */
@Mapper
public interface AiConfigMapper extends BaseMapper<AiConfig> {
}