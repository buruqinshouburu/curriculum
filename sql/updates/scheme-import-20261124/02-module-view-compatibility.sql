-- 兼容迁移。若现场模块统计视图采用本项目 11 月 17 日版、通过 SELECT c.* 读取 import，先执行本文件，再执行 03。
-- 仅将模块视图对 import 的引用改为实际使用的字段，保留统计规则和输出。
SET NAMES utf8mb4 COLLATE utf8mb4_unicode_ci;

CREATE OR REPLACE ALGORITHM = UNDEFINED
SQL SECURITY INVOKER VIEW v_csys_scheme_hours_credits AS
WITH
direction_ids AS (
    SELECT DISTINCT scheme_id, major_id FROM t_csys_scheme_ref_major WHERE major_id IS NOT NULL
    UNION
    SELECT s.id, s.sub_major_id FROM t_csys_training_scheme s
    WHERE NOT EXISTS (SELECT 1 FROM t_csys_scheme_ref_major r
                      WHERE r.scheme_id = s.id AND r.major_id IS NOT NULL)
),
directions AS (
    SELECT s.id AS scheme_id, d.major_id AS direction_id, s.name, s.version,
           s.college_id, s.education_level,
           COALESCE(NULLIF(m.code, ''), CAST(d.major_id AS CHAR)) AS direction_code,
           COALESCE(NULLIF(m.name, ''), CAST(d.major_id AS CHAR), '未设置专业方向') AS direction_name
    FROM t_csys_training_scheme s
    LEFT JOIN direction_ids d ON d.scheme_id = s.id
    LEFT JOIN t_csys_std_major m ON m.id = d.major_id AND m.sysflag = 0
    WHERE s.sysflag = 0
),
education AS (
    SELECT CONVERT(dict_value USING utf8mb4) COLLATE utf8mb4_unicode_ci AS value,
           MIN(NULLIF(dict_label, '')) AS label
    FROM sys_dict_data WHERE dict_type = 'sys_education_level'
    GROUP BY CONVERT(dict_value USING utf8mb4) COLLATE utf8mb4_unicode_ci
),
courses AS (
    SELECT c.`培养方案ID`, c.`专业方向ID`, c.`模块类别`, c.`父模块ID`, c.`模块ID`,
           c.`课程性质`, c.`模块名称`, c.`修读属性编码`, c.`实际学时`, c.`学分`, c.`周数`,
           CASE WHEN c.`模块类别` = '课程模块' THEN '课程体系' ELSE '实践训练体系' END COLLATE utf8mb4_unicode_ci AS system_name
    FROM v_csys_training_scheme_import c
),
-- 每个实际模块一行；同名但不同ID的模块不合并；实践课目与项目用各自字典分组。
module_values AS (
    SELECT `培养方案ID` AS scheme_id, `专业方向ID` AS direction_id, system_name,
           `模块类别` AS module_kind, `父模块ID` AS parent_id, `模块ID` AS module_id,
           MAX(`课程性质`) AS group_name, MAX(`模块名称`) AS module_name,
           SUM(CASE WHEN `修读属性编码` = '1' THEN COALESCE(`实际学时`, 0) ELSE 0 END) AS rh,
           SUM(CASE WHEN `修读属性编码` = '1' THEN COALESCE(`学分`, 0) ELSE 0 END) AS rc,
           SUM(CASE WHEN `修读属性编码` = '1' THEN 0 ELSE COALESCE(`实际学时`, 0) END) AS oh,
           SUM(CASE WHEN `修读属性编码` = '1' THEN 0 ELSE COALESCE(`学分`, 0) END) AS oc,
           SUM(CASE WHEN `修读属性编码` = '1' THEN COALESCE(`周数`, 0) ELSE 0 END) AS rw,
           SUM(CASE WHEN `修读属性编码` = '1' THEN 0 ELSE COALESCE(`周数`, 0) END) AS ow,
           COUNT(*) AS course_count,
           SUM(CASE WHEN `修读属性编码` = '1' THEN 1 ELSE 0 END) AS required_count,
           SUM(CASE WHEN `修读属性编码` = '1' THEN 0 ELSE 1 END) AS optional_count,
           SUM(CASE WHEN `实际学时` IS NULL THEN 1 ELSE 0 END) AS missing_hours,
           SUM(CASE WHEN `学分` IS NULL THEN 1 ELSE 0 END) AS missing_credits,
           SUM(CASE WHEN `周数` IS NULL THEN 1 ELSE 0 END) AS missing_weeks,
           SUM(CASE WHEN `修读属性编码` IN ('1','2','3') THEN 0 ELSE 1 END) AS unknown_attr
    FROM courses
    GROUP BY `培养方案ID`, `专业方向ID`, system_name, `模块类别`, `父模块ID`, `模块ID`
),
rows_to_show AS (
    SELECT scheme_id, direction_id, 100 AS seq, '明细' COLLATE utf8mb4_unicode_ci AS row_kind,
           system_name, group_name, module_kind, parent_id, module_id, module_name,
           rh, rc, oh, oc, rw, ow, course_count, required_count, optional_count,
           missing_hours, missing_credits, missing_weeks, unknown_attr
    FROM module_values
    UNION ALL
    SELECT scheme_id, direction_id, 800, '小计', system_name, system_name,
           '', '', '', '小计', SUM(rh), SUM(rc), SUM(oh), SUM(oc), SUM(rw), SUM(ow),
           SUM(course_count), SUM(required_count), SUM(optional_count),
           SUM(missing_hours), SUM(missing_credits), SUM(missing_weeks), SUM(unknown_attr)
    FROM module_values GROUP BY scheme_id, direction_id, system_name
    UNION ALL
    -- 无课程的方向仍提供一行零合计，方便识别空方向。
    SELECT d.scheme_id, d.direction_id, 1000, '合计', '合计', '合计',
           '', '', '', '合计',
           COALESCE(SUM(v.rh),0), COALESCE(SUM(v.rc),0), COALESCE(SUM(v.oh),0), COALESCE(SUM(v.oc),0),
           COALESCE(SUM(v.rw),0), COALESCE(SUM(v.ow),0), COALESCE(SUM(v.course_count),0),
           COALESCE(SUM(v.required_count),0), COALESCE(SUM(v.optional_count),0),
           COALESCE(SUM(v.missing_hours),0), COALESCE(SUM(v.missing_credits),0),
           COALESCE(SUM(v.missing_weeks),0), COALESCE(SUM(v.unknown_attr),0)
    FROM directions d LEFT JOIN module_values v
      ON v.scheme_id = d.scheme_id AND v.direction_id <=> d.direction_id
    GROUP BY d.scheme_id, d.direction_id
),
totals AS (
    SELECT * FROM rows_to_show WHERE row_kind = '合计'
)
SELECT s.scheme_id AS `培养方案ID`, s.name AS `培养方案名称`, s.version AS `年度版本`,
       COALESCE(NULLIF(dept.dept_name, ''), CAST(s.college_id AS CHAR)) AS `学院`,
       s.direction_id AS `专业方向ID`, s.direction_name AS `专业方向`,
       COALESCE(e.label, s.education_level) AS `选用对象`,
       CASE WHEN s.education_level = '3' THEN '军士模块统计' ELSE '通用模块统计' END COLLATE utf8mb4_unicode_ci AS `模板类型`,
       r.seq AS `行排序`, r.row_kind AS `行类型`, r.system_name AS `体系`,
       r.group_name AS `课程分类`, r.module_id AS `模块ID`, r.module_name AS `模块或科目`,
       ROUND(r.rh,2) AS `必修学时`, ROUND(r.rc,2) AS `必修学分`,
       ROUND(r.oh,2) AS `选修学时`, ROUND(r.oc,2) AS `选修学分`,
       ROUND(r.rh+r.oh,2) AS `小计学时`, ROUND(r.rc+r.oc,2) AS `小计学分`,
       CASE WHEN t.missing_hours = 0 THEN ROUND((r.rh+r.oh)/NULLIF(t.rh+t.oh,0),6) END AS `学时比例`,
       '学时' AS `学时单位`, ROUND(r.rw,2) AS `必修周数`, ROUND(r.ow,2) AS `选修周数`,
       ROUND(r.rw+r.ow,2) AS `小计周数`, '周' AS `周数单位`, s.direction_code AS `专业方向编号`,
       r.module_kind AS `模块类别`, r.parent_id AS `父模块ID`,
       r.course_count AS `课程数量`, r.required_count AS `必修课程数`, r.optional_count AS `选修课程数`,
       r.missing_hours AS `学时缺失课程数`, r.missing_credits AS `学分缺失课程数`,
       r.missing_weeks AS `周数缺失课程数`, r.unknown_attr AS `属性待核课程数`,
       CASE WHEN r.missing_hours+r.missing_credits+r.missing_weeks+r.unknown_attr > 0
            THEN '待核对（合计仅含已知值）' ELSE '完整' END COLLATE utf8mb4_unicode_ci AS `统计状态`
FROM rows_to_show r JOIN directions s
  ON s.scheme_id = r.scheme_id AND s.direction_id <=> r.direction_id
JOIN totals t ON t.scheme_id = r.scheme_id AND t.direction_id <=> r.direction_id
LEFT JOIN sys_dept dept ON dept.dept_id = s.college_id
LEFT JOIN education e ON e.value = CONVERT(s.education_level USING utf8mb4) COLLATE utf8mb4_unicode_ci;
