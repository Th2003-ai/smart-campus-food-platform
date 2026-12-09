-- =====================================================================
-- 全文检索索引（MySQL 8 内置 ngram 中文分词）
-- 覆盖：菜品、店铺、客服知识库
-- 可重复执行前请确认索引不存在（MySQL 不支持 IF NOT EXISTS 建索引）
-- =====================================================================
USE campus_ai_delivery;

-- 菜品：名称 / 标签 / 描述 / 食材
ALTER TABLE dish
    ADD FULLTEXT INDEX ft_dish_search (dish_name, tags, description, ingredients) WITH PARSER ngram;

-- 店铺：名称 / 描述
ALTER TABLE shop
    ADD FULLTEXT INDEX ft_shop_search (shop_name, description) WITH PARSER ngram;

-- 客服知识库：问题 / 关键词 / 答案
ALTER TABLE knowledge_base
    ADD FULLTEXT INDEX ft_kb_search (question, keywords, answer) WITH PARSER ngram;
