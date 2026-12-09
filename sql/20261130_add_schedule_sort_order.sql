-- Run against the curriculum database before deploying the schedule in-term drag-sort backend.
-- Adds a nullable sort_order column; existing rows remain NULL and keep default sorting until dragged.
SET @schema_name = DATABASE();
SET @ddl = IF(
    EXISTS (SELECT 1 FROM information_schema.columns
            WHERE table_schema = @schema_name AND table_name = 't_csys_training_scheme_course_schedule'
              AND column_name = 'sort_order'),
    'SELECT 1',
    'ALTER TABLE t_csys_training_scheme_course_schedule ADD COLUMN sort_order INT NULL COMMENT ''In-term manual display order'''
);
PREPARE schedule_sort_migration FROM @ddl;
EXECUTE schedule_sort_migration;
DEALLOCATE PREPARE schedule_sort_migration;
