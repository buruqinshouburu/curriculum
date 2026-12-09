-- 教学计划优化 DDL（#41 多选支撑课程目标、#43 课程目标共用毕业要求与权重分组）
-- 可重复执行：先检查 information_schema 再执行 ALTER TABLE，不改写历史数据。

SET @schema_name = DATABASE();

-- 1. t_csys_teaching_plan_objective 新增共用分组标识 group_key（#43）
SET @ddl = IF(
    EXISTS (
        SELECT 1 FROM information_schema.columns
        WHERE table_schema = @schema_name
          AND table_name = 't_csys_teaching_plan_objective'
          AND column_name = 'group_key'
    ),
    'SELECT 1',
    'ALTER TABLE t_csys_teaching_plan_objective ADD COLUMN group_key VARCHAR(64) NULL COMMENT ''共用毕业要求与权重分组标识'' AFTER weight'
);
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- 2. t_csys_teaching_plan_objective 增加分组查询索引
SET @ddl = IF(
    EXISTS (
        SELECT 1 FROM information_schema.statistics
        WHERE table_schema = @schema_name
          AND table_name = 't_csys_teaching_plan_objective'
          AND index_name = 'idx_tp_obj_group_key'
    ),
    'SELECT 1',
    'ALTER TABLE t_csys_teaching_plan_objective ADD INDEX idx_tp_obj_group_key (plan_id, scheme_id, group_key)'
);
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- 3. t_csys_teaching_plan_target_design 新增多选支撑课程目标ID数组 objective_ids（#41）
SET @ddl = IF(
    EXISTS (
        SELECT 1 FROM information_schema.columns
        WHERE table_schema = @schema_name
          AND table_name = 't_csys_teaching_plan_target_design'
          AND column_name = 'objective_ids'
    ),
    'SELECT 1',
    'ALTER TABLE t_csys_teaching_plan_target_design ADD COLUMN objective_ids VARCHAR(1000) NULL COMMENT ''多选支撑课程目标ID数组(JSON，如[1,2])'' AFTER objective_id'
);
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- 4. t_csys_teaching_plan_target_design 放宽 teaching_link 列宽至 500 以支持教学环节多选（#41，与教法/学法一致）
ALTER TABLE `t_csys_teaching_plan_target_design`
    MODIFY COLUMN `teaching_link` VARCHAR(500) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NULL DEFAULT NULL COMMENT '教学环节（多选，顿号拼接）';
