-- =====================================================================
-- 菜品图片补齐（2026-12-16）
-- 说明：upgrade-2026-12-15-dish-images.sql 只覆盖了数据集里有的 78 个菜品 ID，
--       本机库还有 11 道菜 image 为 NULL（菜品种类在数据集中没有对应实拍图），
--       现从已提交的 dish-images 里按「最接近的同类菜」借用，避免页面出现占位方块。
-- 注意：这些是近似图（例如紫薯借用油炸地瓜条），将来有对应实拍图时改 UPDATE 即可。
-- 可重复执行。
-- =====================================================================
USE campus_ai_delivery;

UPDATE dish SET image='/api/static/dishes/DI000000000000000000000000000101.jpg' WHERE id='DI000000000000000000000000000015'; -- 土豆排骨 ← 红烧排骨
UPDATE dish SET image='/api/static/dishes/DI000000000000000000000000000113.jpg' WHERE id='DI000000000000000000000000000016'; -- 热卤菜   ← 红烧蹄筋
UPDATE dish SET image='/api/static/dishes/DI000000000000000000000000000144.jpg' WHERE id='DI000000000000000000000000000017'; -- 丸子     ← 饺子/锅贴
UPDATE dish SET image='/api/static/dishes/DI000000000000000000000000000133.jpg' WHERE id='DI000000000000000000000000000022'; -- 炖土豆   ← 咖喱土豆饭
UPDATE dish SET image='/api/static/dishes/DI000000000000000000000000000106.jpg' WHERE id='DI000000000000000000000000000025'; -- 紫米饭   ← 炒饭
UPDATE dish SET image='/api/static/dishes/DI000000000000000000000000000126.jpg' WHERE id='DI000000000000000000000000000026'; -- 兰州拉面 ← 汤面
UPDATE dish SET image='/api/static/dishes/DI000000000000000000000000000124.jpg' WHERE id='DI000000000000000000000000000028'; -- 卤肉饭   ← 培根蛋炒饭
UPDATE dish SET image='/api/static/dishes/DI000000000000000000000000000021.jpg' WHERE id='DI000000000000000000000000000029'; -- 紫薯     ← 炸地瓜条
UPDATE dish SET image='/api/static/dishes/DI000000000000000000000000000104.jpg' WHERE id='DI000000000000000000000000000030'; -- 南瓜     ← 炒丝瓜
UPDATE dish SET image='/api/static/dishes/DI000000000000000000000000000112.jpg' WHERE id='DI000000000000000000000000000032'; -- 炸炸菜   ← 糖醋里脊
UPDATE dish SET image='/api/static/dishes/DI000000000000000000000000000123.jpg' WHERE CHAR_LENGTH(id)=30; -- 清炒时蔬盖饭 ← 炒青菜心（该行 id 少一位）

-- 校验：应当为 0
-- SELECT COUNT(*) FROM dish WHERE image IS NULL OR image NOT LIKE '/api/static/dishes/%';
