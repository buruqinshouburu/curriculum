-- 只读核验。先选定业务库。先看课程行数和课程样例，再看四组异常明细。
SET NAMES utf8mb4 COLLATE utf8mb4_unicode_ci;

SELECT DATABASE() AS `当前数据库`, COUNT(*) AS `课程行数`
FROM v_csys_training_scheme_import;

SELECT * FROM v_csys_training_scheme_import LIMIT 20;

-- 以下四组结果仅列异常，有课程数据且无异常时返回空结果。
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

-- 核对分学期拆分、考核和其他。有学时数据的学期，考核和其他为 0，缺少学时数据时两列为空。
WITH enrolled AS (
    SELECT scheme_id, course_id, term,
           CASE WHEN COUNT(*) = COUNT(CASE WHEN teach_hours IS NOT NULL OR practice_hours IS NOT NULL THEN 1 END)
                THEN ROUND(SUM(COALESCE(teach_hours, 0)), 2) END AS teach_hours,
           CASE WHEN COUNT(*) = COUNT(CASE WHEN teach_hours IS NOT NULL OR practice_hours IS NOT NULL THEN 1 END)
                THEN ROUND(SUM(COALESCE(practice_hours, 0)), 2) END AS practice_hours
    FROM t_csys_training_scheme_course_schedule
    WHERE sysflag = 0 AND checked = 1 AND term BETWEEN 1 AND 8
    GROUP BY scheme_id, course_id, term
)
SELECT v.`培养方案ID`, v.`专业方向ID`, v.`课程ID`, x.slot AS `列学期`, x.term AS `开课学期`,
       x.teach_hours AS `学期讲授学时`, x.practice_hours AS `学期实践学时`,
       x.assessment_hours AS `学期考核学时`, x.other_hours AS `学期其他学时`
FROM v_csys_training_scheme_import v
JOIN t_csys_course c ON c.id = v.`课程ID`
CROSS JOIN JSON_TABLE(
    JSON_ARRAY(
        JSON_ARRAY(v.`开课学期1`, v.`学期学时1讲授`, v.`学期学时1实践`, v.`学期学时1考核`, v.`学期学时1其他`),
        JSON_ARRAY(v.`开课学期2`, v.`学期学时2讲授`, v.`学期学时2实践`, v.`学期学时2考核`, v.`学期学时2其他`),
        JSON_ARRAY(v.`开课学期3`, v.`学期学时3讲授`, v.`学期学时3实践`, v.`学期学时3考核`, v.`学期学时3其他`),
        JSON_ARRAY(v.`开课学期4`, v.`学期学时4讲授`, v.`学期学时4实践`, v.`学期学时4考核`, v.`学期学时4其他`),
        JSON_ARRAY(v.`开课学期5`, v.`学期学时5讲授`, v.`学期学时5实践`, v.`学期学时5考核`, v.`学期学时5其他`),
        JSON_ARRAY(v.`开课学期6`, v.`学期学时6讲授`, v.`学期学时6实践`, v.`学期学时6考核`, v.`学期学时6其他`),
        JSON_ARRAY(v.`开课学期7`, v.`学期学时7讲授`, v.`学期学时7实践`, v.`学期学时7考核`, v.`学期学时7其他`),
        JSON_ARRAY(v.`开课学期8`, v.`学期学时8讲授`, v.`学期学时8实践`, v.`学期学时8考核`, v.`学期学时8其他`)
    ), '$[*]' COLUMNS (
        slot FOR ORDINALITY,
        term INT PATH '$[0]',
        teach_hours DECIMAL(20,2) PATH '$[1]',
        practice_hours DECIMAL(20,2) PATH '$[2]',
        assessment_hours DECIMAL(20,2) PATH '$[3]',
        other_hours DECIMAL(20,2) PATH '$[4]'
    )
) x
LEFT JOIN enrolled e ON e.scheme_id = v.`培养方案ID` AND e.course_id = v.`课程ID` AND e.term = x.slot
WHERE NOT (x.assessment_hours <=> x.other_hours)
   OR NOT (x.assessment_hours <=> CASE
       WHEN x.practice_hours IS NOT NULL OR (NOT COALESCE(c.type IN (2, 4), FALSE) AND x.teach_hours IS NOT NULL)
       THEN 0 END)
   OR NOT (x.term <=> e.term)
   OR (x.term IS NULL AND (x.teach_hours IS NOT NULL OR x.practice_hours IS NOT NULL))
   OR (x.term IS NOT NULL AND c.type IN (2, 4) AND NOT (x.teach_hours <=> 0))
   OR (x.term IS NOT NULL AND NOT COALESCE(c.type IN (2, 4), FALSE)
       AND (NOT (x.teach_hours <=> e.teach_hours) OR NOT (x.practice_hours <=> e.practice_hours)));
