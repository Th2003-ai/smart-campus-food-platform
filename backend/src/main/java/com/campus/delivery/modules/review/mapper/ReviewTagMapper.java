package com.campus.delivery.modules.review.mapper;

import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * 评价标签数据访问。主责：成员2，写入方：AI 评价分析。
 *
 * <p>标签只做追加写入与聚合统计，无需实体映射，直接用注解 SQL。
 */
@Mapper
public interface ReviewTagMapper {

    /** 追加一条 AI 提取的评价标签 */
    @Insert("INSERT INTO review_tag (id, review_id, shop_id, tag_name, tag_type, sentiment, create_time) "
            + "VALUES (#{id}, #{reviewId}, #{shopId}, #{tagName}, #{tagType}, #{sentiment}, NOW())")
    int insert(@Param("id") String id,
               @Param("reviewId") String reviewId,
               @Param("shopId") String shopId,
               @Param("tagName") String tagName,
               @Param("tagType") String tagType,
               @Param("sentiment") Integer sentiment);

    /**
     * 清掉某条评价已有标签。
     *
     * <p>为什么需要：同一条评价可能被分析多次（自动分析 + 商户手动「重新分析」+ 失败重试），
     * 如果只追加不清理，{@code review_tag} 会重复累积，标签云的词频直接被放大。
     * 每次回写前先删后插，保证「一条评价的标签集合」是幂等的。
     */
    @Delete("DELETE FROM review_tag WHERE review_id = #{reviewId}")
    int deleteByReviewId(@Param("reviewId") String reviewId);
}
