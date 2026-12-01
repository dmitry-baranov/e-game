-- Drop derived ML data, not games, production cycles or trading history.
DROP VIEW IF EXISTS training_run_models;
DROP VIEW IF EXISTS training_run_corpus;
DROP VIEW IF EXISTS training_run_slices;
DROP VIEW IF EXISTS training_run_feature_ranges;
DROP VIEW IF EXISTS experiment_evaluation_pairs;
DROP VIEW IF EXISTS experiment_fallback_reasons;
DROP TABLE strategy_training_episode;
DROP TABLE training_run_report;
ALTER TABLE manufacturer DROP COLUMN allow_strategy_training;
ALTER TABLE experiment_series DROP COLUMN model_version;
ALTER TABLE experiment_run DROP COLUMN model_decisions, DROP COLUMN model_fallbacks;
ALTER TABLE bot_decision_log
    DROP COLUMN model_version, DROP COLUMN used_model, DROP COLUMN fallback,
    DROP COLUMN fallback_reason, DROP COLUMN recommendation_source, DROP COLUMN candidates_json;

-- Preserve saved plans while removing historical model estimates and explanations.
UPDATE recommendation_history h
SET snapshot_json = (
    (h.snapshot_json::jsonb - ARRAY['modelOpinions', 'aiExplanation', 'modelFallbackReason'])
    || jsonb_build_object('recommendations', (
        SELECT coalesce(jsonb_agg(
            (card - ARRAY['source', 'modelName', 'modelVersion', 'modelLowSales', 'modelTypicalSales', 'modelHighSales'])
            || CASE WHEN card->>'source' = 'MODEL'
                THEN jsonb_build_object('lowCash', null, 'normalCash', null, 'highCash', null,
                    'assumption', split_part(card->>'assumption', ' Прогноз модели относится', 1))
                ELSE '{}'::jsonb END ORDER BY ordinal), '[]'::jsonb)
        FROM jsonb_array_elements(h.snapshot_json::jsonb->'recommendations') WITH ORDINALITY AS c(card, ordinal)
    ))
)::text
WHERE jsonb_typeof(h.snapshot_json::jsonb->'recommendations') = 'array';
