-- 只读对照。选定业务数据库后，执行整个文件。
-- 三组结果分别是有效方案课程关联数、当前视图行数、候选 SQL 行数。
SET NAMES utf8mb4 COLLATE utf8mb4_unicode_ci;
SELECT DATABASE() AS `当前库`, VERSION() AS `MySQL版本`, COUNT(*) AS `有效方案课程关联数`
FROM (
    SELECT DISTINCT r.scheme_id, r.course_id
    FROM t_csys_training_scheme_ref_course r
    JOIN t_csys_training_scheme s ON s.id=r.scheme_id AND s.sysflag=0
    JOIN t_csys_course c ON c.id=r.course_id AND c.sysflag=0
) refs;

SELECT COUNT(*) AS `当前视图行数` FROM v_csys_training_scheme_import;

WITH
course_refs AS (
    SELECT DISTINCT scheme_id, course_id
    FROM t_csys_training_scheme_ref_course
),
direction_ids AS (
    SELECT DISTINCT scheme_id, major_id FROM t_csys_scheme_ref_major WHERE major_id IS NOT NULL
    UNION
    SELECT s.id, s.sub_major_id FROM t_csys_training_scheme s
    WHERE NOT EXISTS (SELECT 1 FROM t_csys_scheme_ref_major r WHERE r.scheme_id = s.id AND r.major_id IS NOT NULL)
),
scheme_directions AS (
    SELECT s.id AS scheme_id, d.major_id AS direction_id,
           COALESCE(NULLIF(m.code, ''), CAST(d.major_id AS CHAR)) AS direction_code,
           COALESCE(NULLIF(m.name, ''), CAST(d.major_id AS CHAR), '未设置专业方向') AS direction_name
    FROM t_csys_training_scheme s LEFT JOIN direction_ids d ON d.scheme_id = s.id
    LEFT JOIN t_csys_std_major m ON m.id = d.major_id AND m.sysflag = 0
    WHERE s.sysflag = 0
),
direction_courses AS (
    -- Same scope as hours_credits: keep historical copies, deduplicate relations only.
    SELECT d.scheme_id, d.direction_id, d.direction_code, d.direction_name, c.id AS course_id
    FROM course_refs r
    JOIN scheme_directions d ON d.scheme_id = r.scheme_id
    JOIN t_csys_training_scheme ts ON ts.id = d.scheme_id
    JOIN t_csys_course c ON c.id = r.course_id AND c.sysflag = 0
    WHERE d.direction_id IS NULL OR (
      CASE WHEN NULLIF(REPLACE(REPLACE(REPLACE(REPLACE(c.invocation_sub_major_ids, ' ', ''), CHAR(9), ''), CHAR(10), ''), CHAR(13), ''), '') IS NOT NULL
           THEN FIND_IN_SET(CAST(d.direction_id AS CHAR) COLLATE utf8mb4_unicode_ci, NULLIF(REPLACE(REPLACE(REPLACE(REPLACE(c.invocation_sub_major_ids, ' ', ''), CHAR(9), ''), CHAR(10), ''), CHAR(13), ''), '') COLLATE utf8mb4_unicode_ci) > 0
           WHEN c.sub_major_id IS NOT NULL THEN c.sub_major_id = d.direction_id
           ELSE (
             (NOT COALESCE((c.type IN (2,4) OR c.course_Module = '69a7f33c2dc370362ef3ee70'
               OR (c.course_Module = '6a50c7bdc55a5223d91a753a' AND c.course_Module_Children IN ('6a50c85bc55a5223d91a753d','6a50c864c55a5223d91a753e'))), FALSE)
               OR c.major_id IS NULL OR ts.major_id IS NULL OR c.major_id = ts.major_id)
             AND NOT EXISTS (
               SELECT 1 FROM t_csys_training_scheme_ref_course xr
               JOIN t_csys_course x ON x.id = xr.course_id AND x.sysflag = 0
               WHERE xr.scheme_id = r.scheme_id AND COALESCE(x.source_id, x.id) = COALESCE(c.source_id, c.id)
                 AND x.major_id <=> c.major_id AND x.course_Module <=> c.course_Module
                 AND x.course_Module_Children <=> c.course_Module_Children
                 AND x.location <=> c.location AND x.program_Level <=> c.program_Level
                 AND CASE WHEN NULLIF(REPLACE(REPLACE(REPLACE(REPLACE(x.invocation_sub_major_ids, ' ', ''), CHAR(9), ''), CHAR(10), ''), CHAR(13), ''), '') IS NOT NULL
                          THEN FIND_IN_SET(CAST(d.direction_id AS CHAR) COLLATE utf8mb4_unicode_ci, NULLIF(REPLACE(REPLACE(REPLACE(REPLACE(x.invocation_sub_major_ids, ' ', ''), CHAR(9), ''), CHAR(10), ''), CHAR(13), ''), '') COLLATE utf8mb4_unicode_ci) > 0
                          ELSE x.sub_major_id = d.direction_id END
             )
           ) END
    )
),
course_time AS (
    -- 在课程清单上直接计算方向总学分，缺少换算记录的课程仍保留。
    SELECT d.*, t.course_id AS time_credit_course_id, t.hours, t.weeks, t.credits, t.unit_name,
           ROUND(COALESCE(SUM(t.credits) OVER (PARTITION BY d.scheme_id, d.direction_id), 0), 2) AS total_credits
    FROM direction_courses d
    LEFT JOIN v_csys_course_time_credit t ON t.course_id = d.course_id
),
dict_values AS (
    -- One row per key prevents duplicate dictionary entries multiplying courses.
    SELECT CONVERT(dict_type USING utf8mb4) COLLATE utf8mb4_unicode_ci AS dict_type,
           CONVERT(dict_value USING utf8mb4) COLLATE utf8mb4_unicode_ci AS dict_value,
           MIN(NULLIF(dict_label, '')) AS dict_label
    FROM sys_dict_data
    WHERE dict_type IN ('cur_exam_format', 'cur_course_attribute', 'sys_subject_module', 'cur_program_level')
    GROUP BY CONVERT(dict_type USING utf8mb4) COLLATE utf8mb4_unicode_ci,
             CONVERT(dict_value USING utf8mb4) COLLATE utf8mb4_unicode_ci
),
module_names AS (
    -- 按 2026-11-24 提供的 15 项课程模块映射解析父模块和子模块。未知项保留原 ID。
    SELECT '69a7f32e2dc370362ef3ee6e' COLLATE utf8mb4_unicode_ci AS id, '公共基础课程' AS name
    UNION ALL SELECT '69a7f3342dc370362ef3ee6f', '学科基础课程'
    UNION ALL SELECT '69a7f33c2dc370362ef3ee70', '专业课程'
    UNION ALL SELECT '69a7f3992dc370362ef3ee73', '科学文化'
    UNION ALL SELECT '6a50c7bdc55a5223d91a753a', '军事职业教育'
    UNION ALL SELECT '69a7f3522dc370362ef3ee71', '政治理论'
    UNION ALL SELECT '6a50c7eec55a5223d91a753b', '政治理论(军士)'
    UNION ALL SELECT '69a7f35c2dc370362ef3ee72', '军事基础'
    UNION ALL SELECT '6a50c843c55a5223d91a753c', '军事基础(军士)'
    UNION ALL SELECT '6a50c85bc55a5223d91a753d', '任职基础'
    UNION ALL SELECT '6a50c864c55a5223d91a753e', '任职岗位'
    UNION ALL SELECT '69ba7268c91255311e67dd4f', '基础科学'
    UNION ALL SELECT '69ba727ac91255311e67dd50', '人文与社会科学'
    UNION ALL SELECT '69ba72a3c91255311e67dd51', '人工智能与信息技术'
    UNION ALL SELECT '69ba72b0c91255311e67dd52', '外语'
),
term_hours AS (
    -- 方案排课只关联方案和课程。各方向共享同一课程的排课数据。
    SELECT s.scheme_id, s.course_id, s.term,
           COUNT(*) OVER (PARTITION BY s.scheme_id, s.course_id) AS term_count,
           COUNT(*) = COUNT(CASE
               WHEN s.teach_hours IS NOT NULL OR s.practice_hours IS NOT NULL THEN 1 END) AS has_hours,
           SUM(COALESCE(s.teach_hours, 0) + COALESCE(s.practice_hours, 0)) AS hours,
           SUM(COALESCE(s.teach_hours, 0)) AS teach_hours,
           SUM(COALESCE(s.practice_hours, 0)) AS practice_hours
    FROM t_csys_training_scheme_course_schedule s
    WHERE s.sysflag = 0 AND s.checked = 1 AND s.term BETWEEN 1 AND 10
    GROUP BY s.scheme_id, s.course_id, s.term
),
term_numbers AS (
    SELECT 1 AS term UNION ALL SELECT 2 UNION ALL SELECT 3 UNION ALL SELECT 4
    UNION ALL SELECT 5 UNION ALL SELECT 6 UNION ALL SELECT 7 UNION ALL SELECT 8
    UNION ALL SELECT 9 UNION ALL SELECT 10
),
practice_reference_time AS (
    -- 学年和学期的映射与 TrainingServiceImpl.createCourseSchedule 一致。
    SELECT r.course_id, n.term,
           CASE WHEN COUNT(r.time_Week) = COUNT(*) THEN SUM(r.time_Week) END AS duration,
           SUM(CASE WHEN COALESCE(NULLIF(TRIM(CONVERT(r.unit USING utf8mb4)) COLLATE utf8mb4_unicode_ci, ''),
                                  NULLIF(TRIM(c.unit), ''), '1')
                         <> COALESCE(NULLIF(TRIM(c.unit), ''), '1') THEN 1 ELSE 0 END) AS different_units
    FROM t_csys_course_ref_schedule r
    JOIN t_csys_course c ON c.id = r.course_id AND c.sysflag = 0 AND c.type IN (2, 4)
    JOIN term_numbers n
      ON (r.semester_Schedule = CAST((n.term + 1) DIV 2 AS CHAR CHARACTER SET utf8mb4) COLLATE utf8mb4_unicode_ci
          OR (r.semester_Schedule = '6' AND n.term <= 8)
          OR (r.semester_Schedule = '7' AND n.term <= 2))
     AND r.spring_Autumn IS NOT NULL AND r.spring_Autumn <> ''
     AND (r.spring_Autumn = '5'
          OR MOD(n.term, 2) = CASE WHEN r.spring_Autumn IN ('2', '4') THEN 0 ELSE 1 END)
    GROUP BY r.course_id, n.term
),
term_values AS (
    SELECT h.scheme_id, h.course_id, h.term,
           COALESCE(c.type IN (2, 4), FALSE) AS is_practice_course,
           CASE WHEN c.type IN (2, 4) THEN 0
                WHEN h.has_hours THEN ROUND(h.teach_hours, 2) END AS teach_hours,
           ROUND(CASE WHEN c.type IN (2, 4) THEN
                       CASE WHEN COALESCE(NULLIF(TRIM(c.unit), ''), '1') NOT IN ('1', '2')
                                  OR COALESCE(r.different_units, 0) > 0 THEN NULL
                            WHEN r.duration IS NOT NULL THEN r.duration
                            WHEN NULLIF(TRIM(c.unit), '') = '2' AND h.has_hours AND h.hours <> 0 THEN h.hours
                            WHEN h.term_count = 1 THEN c.time_Week END
                      WHEN h.has_hours THEN h.practice_hours END, 2) AS practice_hours
    FROM term_hours h
    JOIN t_csys_course c ON c.id = h.course_id
    LEFT JOIN practice_reference_time r ON r.course_id = h.course_id AND r.term = h.term
),
term_display AS (
    SELECT scheme_id, course_id, term, teach_hours, practice_hours,
           -- 实践类的讲授零只是占位值，只有实践时间有值才填考核和其他。
           CASE WHEN practice_hours IS NOT NULL OR (NOT is_practice_course AND teach_hours IS NOT NULL)
                THEN 0 END AS placeholder_hours
    FROM term_values
),
schedule AS (
    SELECT scheme_id, course_id,
           MAX(CASE WHEN term = 1 THEN term END) AS term1,
           MAX(CASE WHEN term = 1 THEN teach_hours END) AS teach1,
           MAX(CASE WHEN term = 1 THEN practice_hours END) AS practice1,
           MAX(CASE WHEN term = 1 THEN placeholder_hours END) AS placeholder1,
           MAX(CASE WHEN term = 2 THEN term END) AS term2,
           MAX(CASE WHEN term = 2 THEN teach_hours END) AS teach2,
           MAX(CASE WHEN term = 2 THEN practice_hours END) AS practice2,
           MAX(CASE WHEN term = 2 THEN placeholder_hours END) AS placeholder2,
           MAX(CASE WHEN term = 3 THEN term END) AS term3,
           MAX(CASE WHEN term = 3 THEN teach_hours END) AS teach3,
           MAX(CASE WHEN term = 3 THEN practice_hours END) AS practice3,
           MAX(CASE WHEN term = 3 THEN placeholder_hours END) AS placeholder3,
           MAX(CASE WHEN term = 4 THEN term END) AS term4,
           MAX(CASE WHEN term = 4 THEN teach_hours END) AS teach4,
           MAX(CASE WHEN term = 4 THEN practice_hours END) AS practice4,
           MAX(CASE WHEN term = 4 THEN placeholder_hours END) AS placeholder4,
           MAX(CASE WHEN term = 5 THEN term END) AS term5,
           MAX(CASE WHEN term = 5 THEN teach_hours END) AS teach5,
           MAX(CASE WHEN term = 5 THEN practice_hours END) AS practice5,
           MAX(CASE WHEN term = 5 THEN placeholder_hours END) AS placeholder5,
           MAX(CASE WHEN term = 6 THEN term END) AS term6,
           MAX(CASE WHEN term = 6 THEN teach_hours END) AS teach6,
           MAX(CASE WHEN term = 6 THEN practice_hours END) AS practice6,
           MAX(CASE WHEN term = 6 THEN placeholder_hours END) AS placeholder6,
           MAX(CASE WHEN term = 7 THEN term END) AS term7,
           MAX(CASE WHEN term = 7 THEN teach_hours END) AS teach7,
           MAX(CASE WHEN term = 7 THEN practice_hours END) AS practice7,
           MAX(CASE WHEN term = 7 THEN placeholder_hours END) AS placeholder7,
           MAX(CASE WHEN term = 8 THEN term END) AS term8,
           MAX(CASE WHEN term = 8 THEN teach_hours END) AS teach8,
           MAX(CASE WHEN term = 8 THEN practice_hours END) AS practice8,
           MAX(CASE WHEN term = 8 THEN placeholder_hours END) AS placeholder8,
           MAX(term) AS last_term
    FROM term_display
    GROUP BY scheme_id, course_id
),
candidate AS (
SELECT
    COALESCE(NULLIF(sd.dept_name, ''), CAST(ts.college_id AS CHAR)) AS `学院`,
    r.direction_code AS `专业号`,
    r.direction_name AS `专业名称`,
    ts.version AS `年度版本`,
    ts.name AS `培养方案名称`,
    r.total_credits AS `专业总学分要求`,
    c.code AS `课程编号`,
    c.name AS `课程名称`,
    COALESCE(NULLIF(cd.dept_name, ''), CAST(c.college_id AS CHAR)) AS `开课单位`,
    r.credits AS `学分`,
    CASE WHEN c.type IN (1, 3) AND (c.teach_hours IS NOT NULL OR c.practice_hours IS NOT NULL)
         THEN ROUND(COALESCE(c.teach_hours, 0) + COALESCE(c.practice_hours, 0), 2)
         WHEN c.type IN (2, 4) THEN ROUND(c.time_Week, 2)
         ELSE NULL END AS `总学时`,
    r.unit_name AS `单位`,
    r.hours AS `实际学时`, r.weeks AS `周数`,
    CONVERT(CASE WHEN c.exa_Method IS NULL OR NOT REGEXP_LIKE(c.exa_Method, '[^[:space:]]') THEN '其他'
                 WHEN REGEXP_LIKE(exam.dict_label, '[^[:space:]]') THEN exam.dict_label
                 ELSE c.exa_Method END USING utf8mb4) COLLATE utf8mb4_unicode_ci AS `考核方式`,
    CASE WHEN c.type = 2 THEN '实践训练'
         WHEN c.type = 4 THEN '实践项目'
         ELSE COALESCE(parent_module.name, NULLIF(c.course_Module, '')) END AS `课程性质`,
    COALESCE(attr.dict_label, CAST(c.course_attr AS CHAR)) AS `课程属性`,
    CASE WHEN c.type = 2 THEN '实践环节'
         WHEN c.type = 4 THEN '项目'
         WHEN COALESCE(c.teach_hours, 0) > 0 AND COALESCE(c.practice_hours, 0) > 0 THEN '理论含实践'
         WHEN COALESCE(c.teach_hours, 0) > 0 THEN '理论课'
         WHEN COALESCE(c.practice_hours, 0) > 0 THEN '实践课'
         ELSE NULL END COLLATE utf8mb4_unicode_ci AS `课程类别`,
    CASE WHEN c.type = 2 THEN COALESCE(training_module.dict_label, NULLIF(c.location, ''))
         WHEN c.type = 4 THEN COALESCE(project_level.dict_label, NULLIF(c.program_Level, ''))
         WHEN NULLIF(NULLIF(c.course_Module_Children, ''), '-1') IS NOT NULL
              THEN COALESCE(child_module.name, c.course_Module_Children)
         ELSE COALESCE(parent_module.name, NULLIF(c.course_Module, '')) END AS `课程体系`,
    c.teach_hours AS `讲授学时`,
    -- 实践课目/项目沿用总学时列的原始时间数值，单位从独立的单位列读取。
    CASE WHEN c.type IN (2, 4) THEN ROUND(c.time_Week, 2)
         ELSE c.practice_hours END AS `实践学时`,
    c.examine_hours AS `考核`,
    c.other_hours AS `其他`,
    sch.term1 AS `开课学期1`, sch.teach1 AS `学期学时1讲授`, sch.practice1 AS `学期学时1实践`,
    sch.placeholder1 AS `学期学时1考核`, sch.placeholder1 AS `学期学时1其他`,
    sch.term2 AS `开课学期2`, sch.teach2 AS `学期学时2讲授`, sch.practice2 AS `学期学时2实践`,
    sch.placeholder2 AS `学期学时2考核`, sch.placeholder2 AS `学期学时2其他`,
    sch.term3 AS `开课学期3`, sch.teach3 AS `学期学时3讲授`, sch.practice3 AS `学期学时3实践`,
    sch.placeholder3 AS `学期学时3考核`, sch.placeholder3 AS `学期学时3其他`,
    sch.term4 AS `开课学期4`, sch.teach4 AS `学期学时4讲授`, sch.practice4 AS `学期学时4实践`,
    sch.placeholder4 AS `学期学时4考核`, sch.placeholder4 AS `学期学时4其他`,
    sch.term5 AS `开课学期5`, sch.teach5 AS `学期学时5讲授`, sch.practice5 AS `学期学时5实践`,
    sch.placeholder5 AS `学期学时5考核`, sch.placeholder5 AS `学期学时5其他`,
    sch.term6 AS `开课学期6`, sch.teach6 AS `学期学时6讲授`, sch.practice6 AS `学期学时6实践`,
    sch.placeholder6 AS `学期学时6考核`, sch.placeholder6 AS `学期学时6其他`,
    sch.term7 AS `开课学期7`, sch.teach7 AS `学期学时7讲授`, sch.practice7 AS `学期学时7实践`,
    sch.placeholder7 AS `学期学时7考核`, sch.placeholder7 AS `学期学时7其他`,
    sch.term8 AS `开课学期8`, sch.teach8 AS `学期学时8讲授`, sch.practice8 AS `学期学时8实践`,
    sch.placeholder8 AS `学期学时8考核`, sch.placeholder8 AS `学期学时8其他`,
    sch.last_term AS `成绩录入学期（最后一个学期）`,
    ts.id AS `培养方案ID`, r.direction_id AS `专业方向ID`,
    r.direction_name AS `专业方向`, c.id AS `课程ID`,
    r.direction_code AS `专业方向编号`,
    CASE WHEN c.type = 2 THEN '实践训练模块'
         WHEN c.type = 4 THEN '实践项目层级' ELSE '课程模块' END COLLATE utf8mb4_unicode_ci AS `模块类别`,
    CASE WHEN c.type IN (2, 4) THEN '' ELSE COALESCE(NULLIF(c.course_Module, '-1'), '') END AS `父模块ID`,
    CASE WHEN c.type = 2 THEN COALESCE(NULLIF(NULLIF(c.location, ''), '-1'), '')
         WHEN c.type = 4 THEN COALESCE(NULLIF(NULLIF(c.program_Level, ''), '-1'), '')
         ELSE COALESCE(NULLIF(NULLIF(c.course_Module_Children, ''), '-1'),
                       NULLIF(NULLIF(c.course_Module, ''), '-1'), '') END AS `模块ID`,
    CASE WHEN c.type = 2 THEN COALESCE(training_module.dict_label, NULLIF(NULLIF(c.location, ''), '-1'), '未设置模块')
         WHEN c.type = 4 THEN COALESCE(project_level.dict_label, NULLIF(NULLIF(c.program_Level, ''), '-1'), '未设置模块')
         WHEN NULLIF(NULLIF(c.course_Module_Children, ''), '-1') IS NOT NULL
              THEN COALESCE(child_module.name, c.course_Module_Children)
         ELSE COALESCE(parent_module.name, NULLIF(NULLIF(c.course_Module, ''), '-1'), '未设置模块') END AS `模块名称`,
    c.course_attr AS `修读属性编码`,
    ts.education_level AS `选用对象编码`,
    CASE WHEN NULLIF(REPLACE(REPLACE(REPLACE(REPLACE(c.invocation_sub_major_ids, ' ', ''), CHAR(9), ''), CHAR(10), ''), CHAR(13), ''), '') IS NOT NULL THEN '调用方向列表'
         WHEN c.sub_major_id IS NOT NULL THEN '课程指定方向' ELSE '方向内共用课程' END COLLATE utf8mb4_unicode_ci AS `方向归属依据`,
    COALESCE(c.source_id, c.id) AS `源课程ID`,
    CASE WHEN r.time_credit_course_id IS NULL THEN '缺少换算记录'
         WHEN r.hours IS NULL OR r.weeks IS NULL OR r.credits IS NULL THEN '换算值有缺失'
         ELSE '完整' END COLLATE utf8mb4_unicode_ci AS `时间学分状态`
FROM course_time r
JOIN t_csys_training_scheme ts ON ts.id = r.scheme_id AND ts.sysflag = 0
JOIN t_csys_course c ON c.id = r.course_id AND c.sysflag = 0
LEFT JOIN sys_dept sd ON sd.dept_id = ts.college_id
LEFT JOIN sys_dept cd ON cd.dept_id = c.college_id
LEFT JOIN schedule sch ON sch.scheme_id = ts.id AND sch.course_id = c.id
LEFT JOIN module_names parent_module
  ON parent_module.id = CONVERT(c.course_Module USING utf8mb4) COLLATE utf8mb4_unicode_ci
LEFT JOIN module_names child_module
  ON child_module.id = CONVERT(c.course_Module_Children USING utf8mb4) COLLATE utf8mb4_unicode_ci
LEFT JOIN dict_values exam ON exam.dict_type = 'cur_exam_format'
  AND exam.dict_value = CONVERT(c.exa_Method USING utf8mb4) COLLATE utf8mb4_unicode_ci
LEFT JOIN dict_values attr ON attr.dict_type = 'cur_course_attribute'
  AND attr.dict_value = CONVERT(c.course_attr USING utf8mb4) COLLATE utf8mb4_unicode_ci
LEFT JOIN dict_values training_module ON training_module.dict_type = 'sys_subject_module'
  AND training_module.dict_value = CONVERT(c.location USING utf8mb4) COLLATE utf8mb4_unicode_ci
LEFT JOIN dict_values project_level ON project_level.dict_type = 'cur_program_level'
  AND project_level.dict_value = CONVERT(c.program_Level USING utf8mb4) COLLATE utf8mb4_unicode_ci
)
SELECT COUNT(*) AS `候选视图行数` FROM candidate;

-- 依赖清单。更新前核查这些视图是否引用了即将替换的旧学期总学时列。
SELECT VIEW_SCHEMA AS `依赖视图库`, VIEW_NAME AS `依赖视图名`
FROM information_schema.VIEW_TABLE_USAGE
WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'v_csys_training_scheme_import'
ORDER BY VIEW_SCHEMA, VIEW_NAME;
