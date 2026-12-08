"""Read-only export of completed bot cycles from the experimental PostgreSQL."""
import argparse
import json
import os
from pathlib import Path
import psycopg
from psycopg.rows import dict_row
from . import SCHEMA_VERSION

# All input fields are available at decision time, including executed plan
# parameters (computed by Java before the cycle). Future fields are labels only.
SQL = """
SELECT l.id AS decision_id, r.game_id, r.seed, r.series_id, r.market,
       s.generator_version, s.policy_version, s.engine_version, s.source_commit, l.manufacturer_id, l.decision_day,
       l.policy, l.snapshot_json::jsonb AS snapshot,
       jsonb_build_object(
         'productCount', p.product_count, 'price', p.price,
         'quality', p.quality_index, 'assortment', p.assortment,
         'advertisingIntensity', c.advertising_intensity,
         'advertisingDays', c.advertising_days,
         'businessCreditAmount', coalesce(p.business_credit_amount,0),
         'horizonDays', c.expected_days, 'capacity', p.production_capacity_per_day
       ) AS action,
       jsonb_build_array(
         c.products_sold,
         (after_day.balance - coalesce(after_day.current_investment_credit_debt_amount,0)
                            - coalesce(after_day.current_business_credit_debt_amount,0))
           - CASE WHEN l.snapshot_json::jsonb->>'opened'='false'
                  THEN coalesce((l.snapshot_json::jsonb->>'balance')::numeric, 0)
                  ELSE before_day.balance - coalesce(before_day.current_investment_credit_debt_amount,0)
                                          - coalesce(before_day.current_business_credit_debt_amount,0)
             END,
         c.ending_stock,
         CASE WHEN daily.min_balance <= 0 THEN 1 ELSE 0 END
       ) AS target
FROM bot_decision_log l
JOIN experiment_run r ON r.id=l.run_id
JOIN experiment_series s ON s.id=r.series_id
JOIN production_parameters p ON p.id=l.accepted_cycle_id AND p.manufacturer_id=l.manufacturer_id
JOIN cycle_observation c ON c.production_parameters_id=p.id AND c.manufacturer_id=l.manufacturer_id
LEFT JOIN statistics_info before_day ON before_day.manufacturer_id=l.manufacturer_id
    AND before_day.trade_date=l.decision_day
JOIN statistics_info after_day ON after_day.manufacturer_id=l.manufacturer_id
    AND after_day.trade_date=c.end_date
JOIN LATERAL (
    SELECT min(d.balance) AS min_balance, count(d.balance) AS observed_balances
    FROM statistics_info d
    WHERE d.manufacturer_id=l.manufacturer_id
      AND d.trade_date > c.start_date AND d.trade_date <= c.end_date
) daily ON true
WHERE s.engine_version='economy-v2' AND r.status='COMPLETED' AND s.mode='COLLECT' AND l.outcome='ACCEPTED'
  AND c.complete AND c.expected_days > 0 AND c.expected_days=c.observed_days
  AND daily.observed_balances=c.expected_days
  AND p.start_date=l.decision_day AND c.start_date=l.decision_day
  AND c.end_date<=r.completed_days
  AND (l.snapshot_json::jsonb->>'opened'='false' AND l.decision_day=0
       OR l.snapshot_json::jsonb->>'opened'='true' AND before_day.balance IS NOT NULL)
  AND after_day.balance IS NOT NULL AND p.production_capacity_per_day > 0
  AND c.ending_stock IS NOT NULL AND p.price IS NOT NULL
  AND p.product_count IS NOT NULL AND p.quality_index IS NOT NULL AND p.assortment IS NOT NULL
  AND (%(series)s::bigint[] IS NULL OR r.series_id=ANY(%(series)s::bigint[]))
ORDER BY l.id
"""

def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output", default="data/bots.jsonl")
    parser.add_argument("--series", type=int, nargs="+", help="Optional series IDs")
    args = parser.parse_args()
    dsn = os.environ.get("EGAME_DSN")
    if not dsn:
        parser.error("Set EGAME_DSN (experimental database, preferably read-only user)")
    dest = Path(args.output)
    dest.parent.mkdir(parents=True, exist_ok=True)
    tmp = dest.with_suffix(dest.suffix + ".tmp")
    count = 0
    groups = set()
    try:
        with psycopg.connect(dsn, row_factory=dict_row) as conn:
            conn.execute("SET TRANSACTION ISOLATION LEVEL REPEATABLE READ READ ONLY")
            with conn.cursor(name="econo_export") as cursor, tmp.open("w", encoding="utf-8") as out:
                cursor.execute(SQL, {"series": args.series})
                for row in cursor:
                    row["schema_version"] = SCHEMA_VERSION
                    out.write(json.dumps(row, ensure_ascii=False, allow_nan=False) + "\n")
                    count += 1
                    groups.add(row["seed"])
        if not count:
            raise RuntimeError("No eligible cycles. Check completed COLLECT games, accepted decisions and daily stats.")
        tmp.replace(dest)
    finally:
        tmp.unlink(missing_ok=True)
    print(f"Exported {count} cycles, {len(groups)} distinct seeds -> {dest}")

if __name__ == "__main__":
    main()
