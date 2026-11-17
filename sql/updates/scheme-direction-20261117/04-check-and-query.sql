-- 只读核验与使用示例。先选择目标业务库；大库建议先加培养方案ID筛选。
SET NAMES utf8mb4 COLLATE utf8mb4_unicode_ci;
SELECT DATABASE() AS current_database, VERSION() AS mysql_version;

-- 下列两组唯一键检查应返回空结果。
SELECT `培养方案ID`,`专业方向ID`,`课程ID`,COUNT(*) AS duplicate_count
FROM v_csys_training_scheme_import
GROUP BY `培养方案ID`,`专业方向ID`,`课程ID` HAVING COUNT(*)>1;
SELECT `培养方案ID`,`专业方向ID`,`行类型`,`体系`,`模块类别`,`父模块ID`,`模块ID`,COUNT(*) AS duplicate_count
FROM v_csys_scheme_hours_credits
GROUP BY `培养方案ID`,`专业方向ID`,`行类型`,`体系`,`模块类别`,`父模块ID`,`模块ID` HAVING COUNT(*)>1;

-- 每方向课程清单：方向字段不能省略；同一公共课程会出现在多个适用方向。
SELECT `培养方案ID`,`培养方案名称`,`专业方向ID`,`专业方向编号`,`专业方向`,
       `模块类别`,`父模块ID`,`模块ID`,`模块名称`,`课程ID`,`课程编号`,`课程名称`,
       `课程属性`,`实际学时`,`学分`,`周数`,`方向归属依据`,`时间学分状态`
FROM v_csys_training_scheme_import
ORDER BY `培养方案ID`,`专业方向ID`,`模块类别`,`父模块ID`,`模块ID`,`课程编号`,`课程ID`;

-- 每方向模块统计：只取“明细”；不要再把“小计”和“合计”累加进来。
SELECT * FROM v_csys_scheme_hours_credits WHERE `行类型`='明细'
ORDER BY `培养方案ID`,`专业方向ID`,`体系`,`模块类别`,`父模块ID`,`模块ID`;
-- 每方向总量：零课程方向也有一行合计。
SELECT * FROM v_csys_scheme_hours_credits WHERE `行类型`='合计'
ORDER BY `培养方案ID`,`专业方向ID`;

-- 课程清单与模块视图方向合计对账：应返回空结果（已知值，统一舍入两位）。
WITH actual AS (
 SELECT `培养方案ID` AS sid,`专业方向ID` AS did,COUNT(*) AS n,
        ROUND(SUM(COALESCE(`实际学时`,0)),2) AS hours,
        ROUND(SUM(COALESCE(`学分`,0)),2) AS credits,
        ROUND(SUM(COALESCE(`周数`,0)),2) AS weeks
 FROM v_csys_training_scheme_import GROUP BY `培养方案ID`,`专业方向ID`
)
SELECT h.*,a.n AS detail_count,a.hours AS detail_hours,a.credits AS detail_credits,a.weeks AS detail_weeks
FROM v_csys_scheme_hours_credits h LEFT JOIN actual a
 ON a.sid=h.`培养方案ID` AND a.did <=> h.`专业方向ID`
WHERE h.`行类型`='合计' AND
 (h.`课程数量`<>COALESCE(a.n,0) OR h.`小计学时`<>COALESCE(a.hours,0)
  OR h.`小计学分`<>COALESCE(a.credits,0) OR h.`小计周数`<>COALESCE(a.weeks,0));

-- 以下为数据质量待核清单，不会自动修改数据。
SELECT * FROM v_csys_scheme_hours_credits
WHERE `行类型`='明细' AND `统计状态`<>'完整';
-- 关系指向专业类、删除节点或不存在节点时，仍如实保留原ID，需业务人员核对。
SELECT DISTINCT r.scheme_id,r.major_id,m.name,m.parent_id,m.sysflag
FROM t_csys_scheme_ref_major r LEFT JOIN t_csys_std_major m ON m.id=r.major_id
WHERE r.major_id IS NOT NULL AND (m.id IS NULL OR m.sysflag<>0 OR m.parent_id=-1);
-- 明确列出已指定但不属于该方案方向集合的课程，避免静默漏课。
SELECT DISTINCT r.scheme_id,c.id AS course_id,c.name,c.sub_major_id,c.invocation_sub_major_ids
FROM t_csys_training_scheme_ref_course r
JOIN t_csys_training_scheme s ON s.id=r.scheme_id AND s.sysflag=0
JOIN t_csys_course c ON c.id=r.course_id AND c.sysflag=0
WHERE (NULLIF(TRIM(c.invocation_sub_major_ids),'') IS NOT NULL OR c.sub_major_id IS NOT NULL)
  AND NOT EXISTS (SELECT 1 FROM v_csys_training_scheme_import v
                  WHERE v.`培养方案ID`=r.scheme_id AND v.`课程ID`=c.id);
