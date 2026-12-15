-- ============================================================================
-- 方案B（逻辑删除 / sysflag = 2）：
-- 检查并同步清理“培养方案已删除，但复制出来的课程/排课/毕业要求/培养目标仍为 sysflag = 0”的存量数据
-- 适用数据库：MySQL 5.7 / 8.0（Navicat / 命令行直接执行）
--
-- 设计原则与安全保障：
--   1. 全程仅做逻辑删除（UPDATE ... SET sysflag = 2），不做任何物理 DELETE，保留所有中间关联表，误删可恢复。
--   2. 仅处理复制出来的课程（source_id IS NOT NULL 且 sysflag = 0 且不关联任何有效培养方案），绝不影响课程库源课程。
--   3. 仅处理属于已删除/不存在培养方案的毕业要求（scheme_Id IS NOT NULL）与培养目标（training_scheme_id IS NOT NULL），绝不影响标准总库数据。
--   4. 不改动 t_csys_teaching_plan_* 表（知识目标设计可能跨方案共享，查询与导出已按 ts.sysflag = 0 过滤）。
--   5. 幂等可执行：重复执行不会产生副作用。
--
-- 执行建议：
--   第一步：先单独执行【一、存量孤立数据检查（只读）】确认数量与明细；
--   第二步：再执行【二、存量数据逻辑删除（sysflag = 2）】（可先将 COMMIT 改为 ROLLBACK 试跑）；
--   第三步：执行【三、清理后复核】确认各项有效（sysflag = 0）孤立计数均为 0。
-- ============================================================================


-- ============================================================================
-- 一、存量孤立数据检查（只读，不修改任何数据）
-- ============================================================================

-- 1.1 各表待逻辑删除（当前仍为 sysflag = 0）记录数汇总
SELECT '1. 孤立复制课程 (t_csys_course)' AS check_item, COUNT(*) AS cnt
FROM t_csys_course c
WHERE c.source_id IS NOT NULL
  AND c.sysflag = 0
  AND NOT EXISTS (
      SELECT 1
      FROM t_csys_training_scheme_ref_course r
      INNER JOIN t_csys_training_scheme ts ON ts.id = r.scheme_id AND ts.sysflag = 0
      WHERE r.course_id = c.id
  )
  AND NOT EXISTS (
      SELECT 1
      FROM t_csys_training_scheme_course_schedule s
      INNER JOIN t_csys_training_scheme ts ON ts.id = s.scheme_id AND ts.sysflag = 0
      WHERE s.course_id = c.id
        AND s.sysflag = 0
  )
UNION ALL
SELECT '2. 已删方案有效排课 (t_csys_training_scheme_course_schedule)', COUNT(*)
FROM t_csys_training_scheme_course_schedule s
LEFT JOIN t_csys_training_scheme ts ON ts.id = s.scheme_id
WHERE s.sysflag = 0
  AND (ts.id IS NULL OR ts.sysflag != 0)
UNION ALL
SELECT '3. 已删方案课程毕业要求快照 (t_csys_scheme_course_ref_graduation)', COUNT(*)
FROM t_csys_scheme_course_ref_graduation scrg
LEFT JOIN t_csys_training_scheme ts ON ts.id = scrg.scheme_id
WHERE scrg.sysflag = 0
  AND (ts.id IS NULL OR ts.sysflag != 0)
UNION ALL
SELECT '4. 孤立复制毕业要求 (t_csys_std_graduation)', COUNT(*)
FROM t_csys_std_graduation g
LEFT JOIN t_csys_training_scheme ts ON ts.id = g.scheme_Id
WHERE g.scheme_Id IS NOT NULL
  AND g.sysflag = 0
  AND (ts.id IS NULL OR ts.sysflag != 0)
UNION ALL
SELECT '5. 孤立培养目标 (t_csys_std_cultivation_target)', COUNT(*)
FROM t_csys_std_cultivation_target ct
LEFT JOIN t_csys_training_scheme ts ON ts.id = ct.training_scheme_id
WHERE ct.training_scheme_id IS NOT NULL
  AND ct.sysflag = 0
  AND (ts.id IS NULL OR ts.sysflag != 0);

-- 1.2 孤立复制课程明细预览（前 200 条）
SELECT
    c.id               AS copied_course_id,
    c.source_id        AS source_course_id,
    c.name             AS course_name,
    c.code             AS course_code,
    c.type             AS course_type,
    c.sysflag          AS course_sysflag,
    GROUP_CONCAT(DISTINCT COALESCE(r.scheme_id, s.scheme_id)) AS linked_scheme_ids,
    GROUP_CONCAT(DISTINCT ts.name)                            AS linked_scheme_names,
    GROUP_CONCAT(DISTINCT ts.sysflag)                         AS linked_scheme_sysflags
FROM t_csys_course c
LEFT JOIN t_csys_training_scheme_ref_course r ON r.course_id = c.id
LEFT JOIN t_csys_training_scheme_course_schedule s ON s.course_id = c.id
LEFT JOIN t_csys_training_scheme ts ON ts.id = COALESCE(r.scheme_id, s.scheme_id)
WHERE c.source_id IS NOT NULL
  AND c.sysflag = 0
  AND NOT EXISTS (
      SELECT 1 FROM t_csys_training_scheme_ref_course r2
      INNER JOIN t_csys_training_scheme ts2 ON ts2.id = r2.scheme_id AND ts2.sysflag = 0
      WHERE r2.course_id = c.id
  )
  AND NOT EXISTS (
      SELECT 1 FROM t_csys_training_scheme_course_schedule s2
      INNER JOIN t_csys_training_scheme ts2 ON ts2.id = s2.scheme_id AND ts2.sysflag = 0
      WHERE s2.course_id = c.id AND s2.sysflag = 0
  )
GROUP BY c.id, c.source_id, c.name, c.code, c.type, c.sysflag
ORDER BY c.id DESC
LIMIT 200;

-- 1.3 孤立复制毕业要求明细预览（前 200 条）
SELECT
    g.id        AS copied_graduation_id,
    g.source_id AS source_graduation_id,
    g.name      AS graduation_name,
    g.scheme_Id AS scheme_id,
    g.sysflag   AS graduation_sysflag,
    ts.name     AS scheme_name,
    ts.sysflag  AS scheme_sysflag
FROM t_csys_std_graduation g
LEFT JOIN t_csys_training_scheme ts ON ts.id = g.scheme_Id
WHERE g.scheme_Id IS NOT NULL
  AND g.sysflag = 0
  AND (ts.id IS NULL OR ts.sysflag != 0)
ORDER BY g.scheme_Id DESC, g.id DESC
LIMIT 200;


-- ============================================================================
-- 二、存量数据逻辑删除（全部 SET sysflag = 2，不物理删除，不删中间关联表）
-- 提示：可先将末尾 COMMIT 改为 ROLLBACK 试跑一次核对影响行数，再正式 COMMIT。
-- ============================================================================

START TRANSACTION;

-- 2.1 快照待逻辑删除的孤立复制课程主键（严格限定 source_id IS NOT NULL 且 sysflag = 0）
DROP TEMPORARY TABLE IF EXISTS tmp_orphan_course_ids;
CREATE TEMPORARY TABLE tmp_orphan_course_ids (
    course_id BIGINT NOT NULL PRIMARY KEY
);
INSERT INTO tmp_orphan_course_ids (course_id)
SELECT c.id
FROM t_csys_course c
WHERE c.source_id IS NOT NULL
  AND c.sysflag = 0
  AND NOT EXISTS (
      SELECT 1 FROM t_csys_training_scheme_ref_course r
      INNER JOIN t_csys_training_scheme ts ON ts.id = r.scheme_id AND ts.sysflag = 0
      WHERE r.course_id = c.id
  )
  AND NOT EXISTS (
      SELECT 1 FROM t_csys_training_scheme_course_schedule s
      INNER JOIN t_csys_training_scheme ts ON ts.id = s.scheme_id AND ts.sysflag = 0
      WHERE s.course_id = c.id AND s.sysflag = 0
  );

-- 2.2 逻辑删除孤立复制课程及已删方案对应的排课记录
UPDATE t_csys_training_scheme_course_schedule s
INNER JOIN tmp_orphan_course_ids t ON t.course_id = s.course_id
SET s.sysflag = 2
WHERE s.sysflag = 0;

UPDATE t_csys_training_scheme_course_schedule s
LEFT JOIN t_csys_training_scheme ts ON ts.id = s.scheme_id
SET s.sysflag = 2
WHERE s.sysflag = 0
  AND (ts.id IS NULL OR ts.sysflag != 0);

-- 2.3 逻辑删除已删方案/孤立复制课程的课程毕业要求快照
UPDATE t_csys_scheme_course_ref_graduation scrg
INNER JOIN tmp_orphan_course_ids t ON t.course_id = scrg.quote_course_id
SET scrg.sysflag = 2
WHERE scrg.sysflag = 0;

UPDATE t_csys_scheme_course_ref_graduation scrg
LEFT JOIN t_csys_training_scheme ts ON ts.id = scrg.scheme_id
SET scrg.sysflag = 2
WHERE scrg.sysflag = 0
  AND (ts.id IS NULL OR ts.sysflag != 0);

-- 2.4 逻辑删除孤立复制课程本身（严格限定 source_id IS NOT NULL）
UPDATE t_csys_course c
INNER JOIN tmp_orphan_course_ids t ON t.course_id = c.id
SET c.sysflag = 2
WHERE c.source_id IS NOT NULL
  AND c.sysflag = 0;

-- 2.5 逻辑删除孤立复制毕业要求（严格限定 scheme_Id IS NOT NULL）
UPDATE t_csys_std_graduation g
LEFT JOIN t_csys_training_scheme ts ON ts.id = g.scheme_Id
SET g.sysflag = 2
WHERE g.scheme_Id IS NOT NULL
  AND g.sysflag = 0
  AND (ts.id IS NULL OR ts.sysflag != 0);

-- 2.6 逻辑删除孤立培养目标（严格限定 training_scheme_id IS NOT NULL）
UPDATE t_csys_std_cultivation_target ct
LEFT JOIN t_csys_training_scheme ts ON ts.id = ct.training_scheme_id
SET ct.sysflag = 2
WHERE ct.training_scheme_id IS NOT NULL
  AND ct.sysflag = 0
  AND (ts.id IS NULL OR ts.sysflag != 0);

DROP TEMPORARY TABLE IF EXISTS tmp_orphan_course_ids;

COMMIT;


-- ============================================================================
-- 三、清理后复核（预期各项计数均为 0）
-- ============================================================================
SELECT '孤立有效复制课程剩余' AS check_item, COUNT(*) AS cnt
FROM t_csys_course c
WHERE c.source_id IS NOT NULL
  AND c.sysflag = 0
  AND NOT EXISTS (
      SELECT 1 FROM t_csys_training_scheme_ref_course r
      INNER JOIN t_csys_training_scheme ts ON ts.id = r.scheme_id AND ts.sysflag = 0
      WHERE r.course_id = c.id
  )
  AND NOT EXISTS (
      SELECT 1 FROM t_csys_training_scheme_course_schedule s
      INNER JOIN t_csys_training_scheme ts ON ts.id = s.scheme_id AND ts.sysflag = 0
      WHERE s.course_id = c.id AND s.sysflag = 0
  )
UNION ALL
SELECT '已删方案有效排课剩余', COUNT(*)
FROM t_csys_training_scheme_course_schedule s
LEFT JOIN t_csys_training_scheme ts ON ts.id = s.scheme_id
WHERE s.sysflag = 0
  AND (ts.id IS NULL OR ts.sysflag != 0)
UNION ALL
SELECT '已删方案有效课程毕业要求快照剩余', COUNT(*)
FROM t_csys_scheme_course_ref_graduation scrg
LEFT JOIN t_csys_training_scheme ts ON ts.id = scrg.scheme_id
WHERE scrg.sysflag = 0
  AND (ts.id IS NULL OR ts.sysflag != 0)
UNION ALL
SELECT '孤立有效复制毕业要求剩余', COUNT(*)
FROM t_csys_std_graduation g
LEFT JOIN t_csys_training_scheme ts ON ts.id = g.scheme_Id
WHERE g.scheme_Id IS NOT NULL
  AND g.sysflag = 0
  AND (ts.id IS NULL OR ts.sysflag != 0)
UNION ALL
SELECT '孤立有效培养目标剩余', COUNT(*)
FROM t_csys_std_cultivation_target ct
LEFT JOIN t_csys_training_scheme ts ON ts.id = ct.training_scheme_id
WHERE ct.training_scheme_id IS NOT NULL
  AND ct.sysflag = 0
  AND (ts.id IS NULL OR ts.sysflag != 0);


-- ============================================================================
-- 附录（参考，勿直接执行）：误删培养方案后的手动恢复 SQL 模板
-- 将 <SCHEME_ID> 替换为待恢复的培养方案 id 即可完整恢复：
-- ============================================================================
/*
START TRANSACTION;
UPDATE t_csys_training_scheme SET sysflag = 0 WHERE id = <SCHEME_ID> AND sysflag = 2;
UPDATE t_csys_course c
INNER JOIN t_csys_training_scheme_ref_course r ON r.course_id = c.id
SET c.sysflag = 0
WHERE r.scheme_id = <SCHEME_ID> AND c.source_id IS NOT NULL AND c.sysflag = 2;
UPDATE t_csys_training_scheme_course_schedule SET sysflag = 0 WHERE scheme_id = <SCHEME_ID> AND sysflag = 2;
UPDATE t_csys_scheme_course_ref_graduation SET sysflag = 0 WHERE scheme_id = <SCHEME_ID> AND sysflag = 2;
UPDATE t_csys_std_graduation SET sysflag = 0 WHERE scheme_Id = <SCHEME_ID> AND sysflag = 2;
UPDATE t_csys_std_cultivation_target SET sysflag = 0 WHERE training_scheme_id = <SCHEME_ID> AND sysflag = 2;
COMMIT;
*/
