package ru.itis.diploma.experiment.analytics;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.Map;

/** Финансовые результаты и полнота циклов завершённых игр серии. */
@Service @RequiredArgsConstructor
public class ExperimentReports {
    private final JdbcTemplate jdbc;
    private final BotAnalyticsReadRepository analytics;

    public Map<String, Object> report(long seriesId) {
        var coverage = analytics.coverage(seriesId).templateModel();
        var policies = jdbc.queryForList("""
            SELECT m.selected_strategy AS policy, count(*) AS players,
                   round(avg(gr.result),2) AS mean_result_after_debt,
                   percentile_disc(0.25) WITHIN GROUP (ORDER BY gr.result) AS q1_result,
                   percentile_disc(0.5) WITHIN GROUP (ORDER BY gr.result) AS median_result,
                   percentile_disc(0.75) WITHIN GROUP (ORDER BY gr.result) AS q3_result,
                   count(*) FILTER (WHERE gr.result>0) AS positive_results,
                   round(avg(gr.result / nullif(g.current_day,0)),2) AS mean_result_per_day,
                   round(avg(m.current_product_count),2) AS mean_stock
            FROM experiment_run r JOIN game g ON g.id=r.game_id
            JOIN manufacturer m ON m.game_id=g.id
            JOIN game_result gr ON gr.manufacturer_id=m.id
            WHERE r.series_id=? AND r.status='COMPLETED'
            GROUP BY m.selected_strategy ORDER BY m.selected_strategy
            """, seriesId);
        return Map.of("coverage", coverage, "policies", policies);
    }
}
