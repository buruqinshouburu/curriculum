-- 只读核验。先选定业务库，再执行本文件。下面三条查询预期均返回空结果。
SET NAMES utf8mb4 COLLATE utf8mb4_unicode_ci;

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
WHERE `考核方式` IS NULL OR NOT REGEXP_LIKE(`考核方式`, '[^[:space:]]');

-- 实践课目和实践项目的实践学时列应为原始时间数值。独立单位列供第三方使用。
SELECT v.`培养方案ID`, v.`专业方向ID`, v.`课程ID`, v.`实践学时`, v.`单位`, c.time_Week
FROM v_csys_training_scheme_import v
JOIN t_csys_course c ON c.id = v.`课程ID`
WHERE c.type IN (2, 4) AND NOT (v.`实践学时` <=> ROUND(c.time_Week, 2));
