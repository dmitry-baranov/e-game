ALTER TABLE experiment_series ADD COLUMN engine_version varchar(255) NOT NULL DEFAULT 'economy-v1';
ALTER TABLE experiment_series ADD COLUMN source_commit varchar(255);
UPDATE experiment_series SET status='PAUSED' WHERE status='RUNNING' AND engine_version='economy-v1';
