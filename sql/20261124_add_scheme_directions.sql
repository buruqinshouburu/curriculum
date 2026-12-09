-- Run against the curriculum database before deploying the direction-aware backend.
-- Only nullable columns are added; existing rows and legacy profession IDs are not rewritten.
SET @schema_name = DATABASE();
SET @ddl = IF(
    EXISTS (SELECT 1 FROM information_schema.columns
            WHERE table_schema = @schema_name AND table_name = 't_csys_training_scheme'
              AND column_name = 'direction_ids'),
    'SELECT 1',
    'ALTER TABLE t_csys_training_scheme ADD COLUMN direction_ids VARCHAR(4000) NULL COMMENT ''Selected professional direction IDs'''
);
PREPARE direction_migration FROM @ddl;
EXECUTE direction_migration;
DEALLOCATE PREPARE direction_migration;

SET @ddl = IF(
    EXISTS (SELECT 1 FROM information_schema.columns
            WHERE table_schema = @schema_name AND table_name = 't_csys_course'
              AND column_name = 'direction_id'),
    'SELECT 1',
    'ALTER TABLE t_csys_course ADD COLUMN direction_id BIGINT NULL COMMENT ''Invocation professional direction ID'''
);
PREPARE direction_migration FROM @ddl;
EXECUTE direction_migration;
DEALLOCATE PREPARE direction_migration;
