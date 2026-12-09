-- ============================================================================
-- 存量单专业培养方案名称 & 已生成培养方案文件名称批量规范化 SQL（2026-12-01）
-- 规则：当培养方案仅关联 1 个专业（t_csys_scheme_ref_major 中去重计数 = 1）时：
--   - 学科门类（t_csys_training_scheme_category.name）为“创新拓展班”：
--       培养方案名称 = {version}{专业名(去掉末尾“专业”)}培养方案
--   - 其他学科门类：
--       培养方案名称 = {version}{专业名}[专业]培养方案（专业名已以“专业”结尾时不重复拼接）
--   - 已生成文件名称 = {新培养方案名称}.docx（仅更新已有 file_id 的记录，若原文件名含其他后缀则保留原后缀）
-- ============================================================================

-- 1. 执行前预览（建议先单独执行此查询核对受影响数据）
SELECT
    ts.id AS scheme_id,
    ts.version,
    tsc.name AS category_name,
    m.name AS single_sub_major_name,
    ts.name AS old_scheme_name,
    CONCAT(
        IFNULL(TRIM(ts.version), ''),
        CASE
            WHEN TRIM(IFNULL(tsc.name, '')) = '创新拓展班' THEN
                CASE
                    WHEN TRIM(m.name) LIKE '%专业' THEN LEFT(TRIM(m.name), CHAR_LENGTH(TRIM(m.name)) - 2)
                    ELSE TRIM(m.name)
                END
            WHEN TRIM(m.name) LIKE '%专业' THEN TRIM(m.name)
            ELSE CONCAT(TRIM(m.name), '专业')
        END,
        '培养方案'
    ) AS new_scheme_name,
    ts.file_id,
    ts.file_name AS old_file_name,
    CASE
        WHEN ts.file_id IS NOT NULL AND TRIM(ts.file_id) <> '' THEN
            CONCAT(
                CONCAT(
                    IFNULL(TRIM(ts.version), ''),
                    CASE
                        WHEN TRIM(IFNULL(tsc.name, '')) = '创新拓展班' THEN
                            CASE
                                WHEN TRIM(m.name) LIKE '%专业' THEN LEFT(TRIM(m.name), CHAR_LENGTH(TRIM(m.name)) - 2)
                                ELSE TRIM(m.name)
                            END
                        WHEN TRIM(m.name) LIKE '%专业' THEN TRIM(m.name)
                        ELSE CONCAT(TRIM(m.name), '专业')
                    END,
                    '培养方案'
                ),
                CASE
                    WHEN ts.file_name IS NOT NULL AND LOCATE('.', ts.file_name) > 0
                        THEN CONCAT('.', SUBSTRING_INDEX(ts.file_name, '.', -1))
                    ELSE '.docx'
                END
            )
        ELSE ts.file_name
    END AS new_file_name
FROM t_csys_training_scheme ts
INNER JOIN (
    SELECT scheme_id, MIN(major_id) AS single_major_id
    FROM t_csys_scheme_ref_major
    GROUP BY scheme_id
    HAVING COUNT(DISTINCT major_id) = 1
) single_ref ON single_ref.scheme_id = ts.id
INNER JOIN t_csys_std_major m ON m.id = single_ref.single_major_id
LEFT JOIN t_csys_training_scheme_category tsc ON tsc.id = ts.category_id
WHERE ts.sysflag = 0
  AND m.name IS NOT NULL
  AND TRIM(m.name) <> '';

-- 2. 更新培养方案表（t_csys_training_scheme）的培养方案名称（name）和已生成文件名称（file_name）
UPDATE t_csys_training_scheme ts
INNER JOIN (
    SELECT scheme_id, MIN(major_id) AS single_major_id
    FROM t_csys_scheme_ref_major
    GROUP BY scheme_id
    HAVING COUNT(DISTINCT major_id) = 1
) single_ref ON single_ref.scheme_id = ts.id
INNER JOIN t_csys_std_major m ON m.id = single_ref.single_major_id
LEFT JOIN t_csys_training_scheme_category tsc ON tsc.id = ts.category_id
SET
    ts.name = CONCAT(
        IFNULL(TRIM(ts.version), ''),
        CASE
            WHEN TRIM(IFNULL(tsc.name, '')) = '创新拓展班' THEN
                CASE
                    WHEN TRIM(m.name) LIKE '%专业' THEN LEFT(TRIM(m.name), CHAR_LENGTH(TRIM(m.name)) - 2)
                    ELSE TRIM(m.name)
                END
            WHEN TRIM(m.name) LIKE '%专业' THEN TRIM(m.name)
            ELSE CONCAT(TRIM(m.name), '专业')
        END,
        '培养方案'
    ),
    ts.file_name = CASE
        WHEN ts.file_id IS NOT NULL AND TRIM(ts.file_id) <> '' THEN
            CONCAT(
                CONCAT(
                    IFNULL(TRIM(ts.version), ''),
                    CASE
                        WHEN TRIM(IFNULL(tsc.name, '')) = '创新拓展班' THEN
                            CASE
                                WHEN TRIM(m.name) LIKE '%专业' THEN LEFT(TRIM(m.name), CHAR_LENGTH(TRIM(m.name)) - 2)
                                ELSE TRIM(m.name)
                            END
                        WHEN TRIM(m.name) LIKE '%专业' THEN TRIM(m.name)
                        ELSE CONCAT(TRIM(m.name), '专业')
                    END,
                    '培养方案'
                ),
                CASE
                    WHEN ts.file_name IS NOT NULL AND LOCATE('.', ts.file_name) > 0
                        THEN CONCAT('.', SUBSTRING_INDEX(ts.file_name, '.', -1))
                    ELSE '.docx'
                END
            )
        ELSE ts.file_name
    END
WHERE ts.sysflag = 0
  AND m.name IS NOT NULL
  AND TRIM(m.name) <> '';

-- 3. 若文件服务表（如 t_file_info / file_info）与业务库在同一实例，请按实际库名/表名执行以下同步语句（如不同库请去掉注释并替换库名）：
-- UPDATE doinner_file.t_file_info fi
-- INNER JOIN t_csys_training_scheme ts ON CAST(fi.id AS CHAR) = ts.file_id
-- INNER JOIN (
--     SELECT scheme_id, MIN(major_id) AS single_major_id
--     FROM t_csys_scheme_ref_major
--     GROUP BY scheme_id
--     HAVING COUNT(DISTINCT major_id) = 1
-- ) single_ref ON single_ref.scheme_id = ts.id
-- SET fi.file_name = ts.file_name
-- WHERE ts.sysflag = 0
--   AND ts.file_id IS NOT NULL AND TRIM(ts.file_id) <> ''
--   AND ts.file_name IS NOT NULL AND TRIM(ts.file_name) <> '';
