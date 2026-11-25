-- 只读核验。先选定业务库。先看课程行数和课程样例，再看三组异常明细。
SET NAMES utf8mb4 COLLATE utf8mb4_unicode_ci;

SELECT DATABASE() AS `当前数据库`, COUNT(*) AS `课程行数`
FROM v_csys_training_scheme_import;

SELECT * FROM v_csys_training_scheme_import LIMIT 20;

-- 以下三组结果仅列异常，有课程数据且无异常时返回空结果。
-- 每个方案、方向的总学分应等于该方向全部课程的已知学分之和。
SELECT `培养方案ID`, `专业方向ID`, ROUND(COALESCE(SUM(`学分`), 0), 2) AS `课程学分合计`,
       MIN(`专业总学分要求`) AS `最小总学分`, MAX(`专业总学分要求`) AS `最大总学分`
FROM v_csys_training_scheme_import
GROUP BY `培养方案ID`, `专业方向ID`
HAVING COUNT(`专业总学分要求`) <> COUNT(*)
    OR MIN(`专业总学分要求`) <> ROUND(COALESCE(SUM(`学分`), 0), 2)
    OR MAX(`专业总学分要求`) <> ROUND(COALESCE(SUM(`学分`), 0), 2);

SELECT `培养方案ID`, `专业方向ID`, `课程ID`, `考核方式`
FROM v_csys_training_scheme_import
WHERE `考核方式` IS NULL
   OR NOT REGEXP_LIKE(CONVERT(`考核方式` USING utf8mb4) COLLATE utf8mb4_unicode_ci,
                      _utf8mb4'[^[:space:]]' COLLATE utf8mb4_unicode_ci);

-- 实践课目和实践项目的实践学时列应为原始时间数值。独立单位列供第三方使用。
SELECT v.`培养方案ID`, v.`专业方向ID`, v.`课程ID`, v.`实践学时`, v.`单位`, c.time_Week
FROM v_csys_training_scheme_import v
JOIN t_csys_course c ON c.id = v.`课程ID`
WHERE c.type IN (2, 4) AND NOT (v.`实践学时` <=> ROUND(c.time_Week, 2));
