-- 教学计划优化与课程学年安排查询性能增量 DDL：课程目标共用毕业要求分组、多选支撑课程目标、教学环节多选列宽扩展、学年安排与培养方案课程关联索引。
-- 发布前在目标业务库执行；采用 information_schema + PREPARE 幂等写法，可重复执行，不改写历史数据。
SET @schema_name = DATABASE();

SET @ddl = IF(
    EXISTS (SELECT 1 FROM information_schema.COLUMNS
            WHERE TABLE_SCHEMA = @schema_name AND TABLE_NAME = 't_csys_teaching_plan_objective'
              AND COLUMN_NAME = 'group_key'),
    'SELECT 1',
    'ALTER TABLE t_csys_teaching_plan_objective ADD COLUMN group_key VARCHAR(64) NULL DEFAULT NULL COMMENT ''共用毕业要求与权重分组标识'''
);
PREPARE tp_enhancements_stmt FROM @ddl;
EXECUTE tp_enhancements_stmt;
DEALLOCATE PREPARE tp_enhancements_stmt;

SET @ddl = IF(
    EXISTS (SELECT 1 FROM information_schema.STATISTICS
            WHERE TABLE_SCHEMA = @schema_name AND TABLE_NAME = 't_csys_teaching_plan_objective'
              AND INDEX_NAME = 'idx_tp_obj_group_key'),
    'SELECT 1',
    'ALTER TABLE t_csys_teaching_plan_objective ADD INDEX idx_tp_obj_group_key (plan_id, scheme_id, group_key)'
);
PREPARE tp_enhancements_stmt FROM @ddl;
EXECUTE tp_enhancements_stmt;
DEALLOCATE PREPARE tp_enhancements_stmt;

SET @ddl = IF(
    EXISTS (SELECT 1 FROM information_schema.COLUMNS
            WHERE TABLE_SCHEMA = @schema_name AND TABLE_NAME = 't_csys_teaching_plan_target_design'
              AND COLUMN_NAME = 'objective_ids'),
    'SELECT 1',
    'ALTER TABLE t_csys_teaching_plan_target_design ADD COLUMN objective_ids VARCHAR(1000) NULL DEFAULT NULL COMMENT ''多选支撑课程目标ID数组(JSON)'''
);
PREPARE tp_enhancements_stmt FROM @ddl;
EXECUTE tp_enhancements_stmt;
DEALLOCATE PREPARE tp_enhancements_stmt;

ALTER TABLE t_csys_teaching_plan_target_design
    MODIFY COLUMN teaching_link VARCHAR(500) NULL DEFAULT NULL COMMENT '教学环节(多选，顿号拼接)';

SET @ddl = IF(
    EXISTS (SELECT 1 FROM information_schema.STATISTICS
            WHERE TABLE_SCHEMA = @schema_name AND TABLE_NAME = 't_csys_course_ref_schedule'
              AND INDEX_NAME = 'idx_crs_course_semester'),
    'SELECT 1',
    'ALTER TABLE t_csys_course_ref_schedule ADD INDEX idx_crs_course_semester (course_id, semester_Schedule)'
);
PREPARE tp_enhancements_stmt FROM @ddl;
EXECUTE tp_enhancements_stmt;
DEALLOCATE PREPARE tp_enhancements_stmt;

SET @ddl = IF(
    EXISTS (SELECT 1 FROM information_schema.STATISTICS
            WHERE TABLE_SCHEMA = @schema_name AND TABLE_NAME = 't_csys_training_scheme_ref_course'
              AND INDEX_NAME = 'idx_trc_course_scheme'),
    'SELECT 1',
    'ALTER TABLE t_csys_training_scheme_ref_course ADD INDEX idx_trc_course_scheme (course_id, scheme_id)'
);
PREPARE tp_enhancements_stmt FROM @ddl;
EXECUTE tp_enhancements_stmt;
DEALLOCATE PREPARE tp_enhancements_stmt;
