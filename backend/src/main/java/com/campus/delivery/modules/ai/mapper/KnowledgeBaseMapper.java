package com.campus.delivery.modules.ai.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.campus.delivery.modules.ai.entity.KnowledgeBase;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/**
 * 知识库数据访问。主责：成员3。
 */
@Mapper
public interface KnowledgeBaseMapper extends BaseMapper<KnowledgeBase> {

    /**
     * 全文召回（MySQL ngram）：匹配问题/关键词/答案，按相关度 + 命中次数排序。
     */
    @Select("SELECT * FROM knowledge_base WHERE status = 1 "
            + "AND MATCH(question, keywords, answer) AGAINST(#{keyword}) "
            + "ORDER BY MATCH(question, keywords, answer) AGAINST(#{keyword}) DESC, hit_count DESC "
            + "LIMIT #{limit}")
    List<KnowledgeBase> searchFulltext(@Param("keyword") String keyword, @Param("limit") int limit);

    /**
     * 关键词召回：按问题与关键词做模糊匹配，按命中次数排序。
     *
     * <p>当前为关键词召回，后续可替换为向量检索；接口保持不变。
     */
    @Select("SELECT * FROM knowledge_base WHERE status = 1 "
            + "AND (question LIKE CONCAT('%', #{keyword}, '%') "
            + "  OR keywords LIKE CONCAT('%', #{keyword}, '%') "
            + "  OR answer LIKE CONCAT('%', #{keyword}, '%')) "
            + "ORDER BY hit_count DESC LIMIT #{limit}")
    List<KnowledgeBase> searchByKeyword(@Param("keyword") String keyword, @Param("limit") int limit);

    /**
     * 多关键词召回：任一关键词命中问题或关键词字段即算命中。
     *
     * <p>为什么不能只用一个整句 LIKE：{@code shortKeyword} 取的是「去掉标点后的前 10 个字」，
     * 例如「我的外卖怎么还没到」会被当成一整串去匹配，几乎必然 0 条命中，
     * 于是客服降级路径实际上总是「直接转人工」。
     *
     * <p>这里由调用方先把问题切成若干检索词（整句 + 2-gram + 英文词），
     * 再用 OR 召回，命中率明显更高；排序仍按 hit_count。
     *
     * <p>注意：不再对 {@code answer} 做 LIKE —— 答案正文很长，
     * 命中它往往召回一堆不相关问答，噪声大于收益。
     */
    @Select("<script>"
            + "SELECT * FROM knowledge_base WHERE status = 1 AND ("
            + "<foreach collection='keywords' item='kw' separator=' OR '>"
            + "(question LIKE CONCAT('%', #{kw}, '%') OR keywords LIKE CONCAT('%', #{kw}, '%'))"
            + "</foreach>"
            + ") ORDER BY hit_count DESC LIMIT #{limit}"
            + "</script>")
    List<KnowledgeBase> searchByKeywords(@Param("keywords") List<String> keywords, @Param("limit") int limit);
}
