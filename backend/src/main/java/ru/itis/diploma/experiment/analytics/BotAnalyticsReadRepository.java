package ru.itis.diploma.experiment.analytics;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Typed SQL boundary for denormalized analytics reads. */
@Repository
@RequiredArgsConstructor
public class BotAnalyticsReadRepository {
    private final JdbcTemplate jdbc;

    /**
     * Возвращает страницу серий экспериментов вместе со счётчиками попыток по статусам.
     *
     * @param status статус серии или пустая строка для выборки без фильтра
     * @param mode режим серии или пустая строка для выборки без фильтра
     * @param offset смещение первой строки страницы
     * @return список строк со сведениями о сериях и агрегатами их попыток
     */
    public List<Map<String, Object>> series(String status, String mode, int offset) {
        return jdbc.queryForList("""
            WITH page AS (
                SELECT * FROM experiment_series WHERE (?='' OR status=?) AND (?='' OR mode=?)
                ORDER BY id DESC LIMIT 50 OFFSET ?
            )
            SELECT es.id, es.status, es.mode, es.created_at, es.generator_version, es.policy_version,
                   (es.config_json::jsonb->>'target')::int AS target,
                   count(r.id) AS started,
                   count(r.id) FILTER (WHERE r.status='COMPLETED') AS completed,
                   count(r.id) FILTER (WHERE r.status='INCOMPLETE') AS incomplete,
                   count(r.id) FILTER (WHERE r.status='ERROR') AS errors,
                   coalesce(sum(r.cycles) FILTER (WHERE r.status='COMPLETED'),0) AS cycles
            FROM page es LEFT JOIN experiment_run r ON r.series_id=es.id
            GROUP BY es.id, es.status, es.mode, es.created_at, es.generator_version, es.policy_version, es.config_json
            ORDER BY es.id DESC
            """, status, status, mode, mode, offset);
    }

    /**
     * Подсчитывает серии, удовлетворяющие заданным фильтрам.
     *
     * @param status статус серии или пустая строка для выборки без фильтра
     * @param mode режим серии или пустая строка для выборки без фильтра
     * @return количество найденных серий
     */
    public long seriesCount(String status, String mode) {
        return jdbc.queryForObject("""
            SELECT count(*) FROM experiment_series WHERE (?='' OR status=?) AND (?='' OR mode=?)
            """, Long.class, status, status, mode, mode);
    }

    /**
     * Группирует результаты завершённых игр серии по рынку и политике бота.
     *
     * @param seriesId идентификатор серии
     * @return статистика числа игроков, игр, положительных и медианных результатов
     */
    public List<Map<String, Object>> marketPolicies(long seriesId) {
        return jdbc.queryForList("""
            SELECT r.market, m.selected_strategy AS policy, count(*) AS players,
                   count(DISTINCT r.id) AS games,
                   percentile_disc(0.5) WITHIN GROUP (ORDER BY gr.result) AS median_result,
                   count(*) FILTER (WHERE gr.result>0) AS positive
            FROM experiment_run r JOIN manufacturer m ON m.game_id=r.game_id
            JOIN game_result gr ON gr.manufacturer_id=m.id
            WHERE r.series_id=? AND r.status='COMPLETED'
            GROUP BY r.market, m.selected_strategy ORDER BY r.market, m.selected_strategy
            """, seriesId);
    }

    /**
     * Возвращает страницу попыток серии с необязательной фильтрацией.
     *
     * @param seriesId идентификатор серии
     * @param status статус попытки или пустая строка для выборки без фильтра
     * @param market рынок или пустая строка для выборки без фильтра
     * @param offset смещение первой строки страницы
     * @return список попыток в порядке их номера
     */
    public List<Map<String, Object>> runs(long seriesId, String status, String market, int offset) {
        return jdbc.queryForList("""
            SELECT id, number, seed::text AS seed, status, market, bots, horizon, completed_days,
                   cycles, attempts, stock_skips, credit_skips, best_result
            FROM experiment_run WHERE series_id=? AND (?='' OR status=?) AND (?='' OR market=?)
            ORDER BY number LIMIT 50 OFFSET ?
            """, seriesId, status, status, market, market, offset);
    }

    /**
     * Подсчитывает попытки серии, соответствующие статусу и рынку.
     *
     * @param seriesId идентификатор серии
     * @param status статус попытки или пустая строка для выборки без фильтра
     * @param market рынок или пустая строка для выборки без фильтра
     * @return количество найденных попыток
     */
    public long runCount(long seriesId, String status, String market) {
        return jdbc.queryForObject("""
            SELECT count(*) FROM experiment_run WHERE series_id=? AND (?='' OR status=?) AND (?='' OR market=?)
            """, Long.class, seriesId, status, status, market, market);
    }

    /**
     * Загружает участников игры, их текущие показатели и доступные итоговые результаты.
     *
     * @param gameId идентификатор игры
     * @return строки участников, упорядоченные по идентификатору производителя
     */
    public List<Map<String, Object>> players(long gameId) {
        return jdbc.queryForList("""
            WITH participants AS (SELECT * FROM manufacturer WHERE game_id=?),
            daily AS (
                SELECT s.manufacturer_id, sum(s.products_sold) AS sold, sum(s.products_produced) AS produced,
                       count(*) AS days, min(s.balance) AS min_balance
                FROM statistics_info s JOIN participants m ON m.id=s.manufacturer_id GROUP BY s.manufacturer_id
            ), cycles AS (
                SELECT p.manufacturer_id, count(*) AS n
                FROM production_parameters p JOIN participants m ON m.id=p.manufacturer_id GROUP BY p.manufacturer_id
            ), decisions AS (
                SELECT d.manufacturer_id, count(*) FILTER (WHERE d.outcome='ACCEPTED') AS accepted,
                       count(*) FILTER (WHERE d.outcome='STOCK_SKIP') AS stock_skips,
                       count(*) FILTER (WHERE d.outcome='CREDIT_SKIP') AS credit_skips
                FROM bot_decision_log d JOIN participants m ON m.id=d.manufacturer_id GROUP BY d.manufacturer_id
            )
            SELECT m.id, a.full_name AS name, m.selected_strategy AS policy, m.investment_credit_amount,
                   m.production_capacity_per_day, m.current_product_count, m.balance, gr.result AS result_after_debt,
                   coalesce(c.n,0) AS cycles, coalesce(s.sold,0) AS sold, coalesce(s.produced,0) AS produced,
                   coalesce(s.days,0) AS observed_days, s.min_balance,
                   round(100.0 * coalesce(s.sold,0) / nullif(sum(coalesce(s.sold,0)) over (),0),2) AS market_share,
                   coalesce(d.accepted,0) AS accepted, coalesce(d.stock_skips,0) AS stock_skips,
                   coalesce(d.credit_skips,0) AS credit_skips,
                   CASE WHEN gr.result IS NOT NULL THEN rank() over (ORDER BY gr.result DESC NULLS LAST) END AS position
            FROM participants m JOIN account a ON a.id=m.account_id
            LEFT JOIN game_result gr ON gr.manufacturer_id=m.id
            LEFT JOIN daily s ON s.manufacturer_id=m.id
            LEFT JOIN cycles c ON c.manufacturer_id=m.id
            LEFT JOIN decisions d ON d.manufacturer_id=m.id
            ORDER BY gr.result DESC NULLS LAST, m.id
            """, gameId);
    }

    /**
     * Загружает все сохранённые поля игры для аналитической страницы.
     *
     * @param gameId идентификатор игры
     * @return строка таблицы игры в виде отображения имён столбцов в значения
     */
    public Map<String, Object> game(long gameId) {
        return jdbc.queryForMap("SELECT * FROM game WHERE id=?", gameId);
    }

    /**
     * Возвращает дневной ряд продаж выбранного производителя.
     *
     * @param manufacturerId идентификатор производителя
     * @return продажи по торговым дням в хронологическом порядке
     */
    public List<Map<String, Object>> salesDays(long manufacturerId) {
        return jdbc.queryForList("""
            SELECT trade_date, products_sold FROM statistics_info
            WHERE manufacturer_id=? ORDER BY trade_date, id
            """, manufacturerId);
    }

    /**
     * Возвращает дневные производственные и финансовые показатели производителя.
     *
     * @param manufacturerId идентификатор производителя
     * @return хронология статистики по дням
     */
    public List<Map<String, Object>> days(long manufacturerId) {
        return jdbc.queryForList("""
            SELECT trade_date, products_produced, products_sold, products_in_stock, price,
                   balance, paid_taxes_amount, repaid_investment_credit_amount, repaid_business_credit_amount,
                   current_investment_credit_debt_amount, current_business_credit_debt_amount
            FROM statistics_info WHERE manufacturer_id=? ORDER BY trade_date, id
            """, manufacturerId);
    }

    /**
     * Загружает рекламные кампании производителя.
     *
     * @param manufacturerId идентификатор производителя
     * @return кампании в порядке даты начала
     */
    public List<Map<String, Object>> advertisements(long manufacturerId) {
        return jdbc.queryForList("""
            SELECT start_date,end_date,intensity_index,cost FROM advertisement
            WHERE manufacturer_id=? ORDER BY start_date
            """, manufacturerId);
    }

    /**
     * Загружает график платежей по инвестиционному кредиту производителя.
     *
     * @param manufacturerId идентификатор производителя
     * @return платежи в хронологическом порядке
     */
    public List<Map<String, Object>> investmentPayments(long manufacturerId) {
        return jdbc.queryForList("""
            SELECT date, principal_payment, interest_amount, next_date
            FROM investment_credit_payment WHERE manufacturer_id=? ORDER BY date,id
            """, manufacturerId);
    }

    /**
     * Загружает платежи по бизнес-кредитам производственных циклов.
     *
     * @param manufacturerId идентификатор производителя
     * @return платежи с датами соответствующих циклов
     */
    public List<Map<String, Object>> businessPayments(long manufacturerId) {
        return jdbc.queryForList("""
            SELECT b.date, b.amount, b.next_date, b.next_amount, p.start_date AS cycle_day
            FROM business_credit_payment b JOIN production_parameters p ON p.id=b.production_parameters_id
            WHERE p.manufacturer_id=? ORDER BY b.date,b.id
            """, manufacturerId);
    }

    /**
     * Загружает уплаченные производителем налоги с продаж.
     *
     * @param manufacturerId идентификатор производителя
     * @return налоговые платежи в хронологическом порядке
     */
    public List<Map<String, Object>> taxes(long manufacturerId) {
        return jdbc.queryForList("SELECT date, amount FROM sales_tax_payment WHERE manufacturer_id=? ORDER BY date,id",
            manufacturerId);
    }

    /**
     * Возвращает журнал торгов производителя с ограничением в тысячу строк.
     *
     * @param manufacturerId идентификатор производителя
     * @return результаты торгов в хронологическом порядке
     */
    public List<Map<String, Object>> trades(long manufacturerId) {
        return jdbc.queryForList("""
            SELECT trade_date, product_number, price, quality_index, is_worn_out
            FROM trading_session_results WHERE manufacturer_id=? ORDER BY trade_date,id LIMIT 1000
            """, manufacturerId);
    }

    /**
     * Загружает решения конкретного бота в рамках попытки эксперимента.
     *
     * @param runId идентификатор попытки
     * @param manufacturerId идентификатор производителя-бота
     * @return журнал решений в хронологическом порядке
     */
    public List<Map<String, Object>> decisions(long runId, long manufacturerId) {
        return jdbc.queryForList("""
            SELECT id, decision_day, policy, outcome, proposed_action_json
            FROM bot_decision_log WHERE run_id=? AND manufacturer_id=? ORDER BY decision_day,id
            """, runId, manufacturerId);
    }

    /** Load the large snapshot only when a decision is expanded. */
    public List<Map<String, Object>> decisionDetails(long runId, long decisionId) {
        return jdbc.queryForList("""
            SELECT snapshot_json, proposed_action_json FROM bot_decision_log WHERE run_id=? AND id=?
            """, runId, decisionId);
    }

    /** On-demand audit using the SQL eligibility conditions of ml/src/econoformer/export.py. */
    public List<Map<String, Object>> trainingCoverage(long seriesId) {
        return jdbc.queryForList("""
            WITH logs AS (
                SELECT l.id, l.manufacturer_id, l.policy, l.outcome, l.accepted_cycle_id, l.decision_day,
                       l.snapshot_json, r.game_id, r.seed, r.completed_days
                FROM bot_decision_log l JOIN experiment_run r ON r.id=l.run_id
                JOIN experiment_series s ON s.id=r.series_id
                WHERE r.series_id=? AND r.status='COMPLETED' AND s.mode='COLLECT' AND s.engine_version='economy-v2'
            ), eligible AS (
                SELECT l.id, c.products_sold, c.advertising_intensity, p.quality_index, p.price, p.assortment,
                       CASE WHEN daily.min_balance <= 0 THEN 1 ELSE 0 END AS risk
                FROM logs l
                JOIN production_parameters p ON p.id=l.accepted_cycle_id AND p.manufacturer_id=l.manufacturer_id
                JOIN cycle_observation c ON c.production_parameters_id=p.id AND c.manufacturer_id=l.manufacturer_id
                JOIN statistics_info before_day ON before_day.manufacturer_id=l.manufacturer_id
                    AND before_day.trade_date=l.decision_day
                JOIN statistics_info after_day ON after_day.manufacturer_id=l.manufacturer_id
                    AND after_day.trade_date=c.end_date
                JOIN LATERAL (
                    SELECT min(d.balance) AS min_balance, count(d.balance) AS observed_balances
                    FROM statistics_info d WHERE d.manufacturer_id=l.manufacturer_id
                      AND d.trade_date > c.start_date AND d.trade_date <= c.end_date
                ) daily ON true
                WHERE l.outcome='ACCEPTED' AND c.complete AND c.expected_days > 0
                  AND c.expected_days=c.observed_days AND daily.observed_balances=c.expected_days
                  AND p.start_date=l.decision_day AND c.start_date=l.decision_day AND c.end_date<=l.completed_days
                  AND l.snapshot_json::jsonb->>'opened'='true'
                  AND before_day.balance IS NOT NULL AND after_day.balance IS NOT NULL
                  AND c.ending_stock IS NOT NULL AND p.price IS NOT NULL
                  AND p.product_count IS NOT NULL AND p.quality_index IS NOT NULL AND p.assortment IS NOT NULL
            )
            SELECT l.policy, count(DISTINCT l.game_id) AS games, count(DISTINCT l.seed) AS seeds,
                   count(*) AS decisions, count(*) FILTER (WHERE l.outcome='ACCEPTED') AS accepted,
                   count(*) FILTER (WHERE l.outcome='STOCK_SKIP') AS stock_skips,
                   count(*) FILTER (WHERE l.outcome='CREDIT_SKIP') AS credit_skips,
                   count(e.id) AS eligible, count(e.id) FILTER (WHERE e.products_sold=0) AS zero_sales,
                   count(e.id) FILTER (WHERE e.advertising_intensity>0) AS advertised,
                   count(e.id) FILTER (WHERE e.risk=1) AS risk_positive,
                   min(e.price) AS min_price, max(e.price) AS max_price,
                   min(e.quality_index) AS min_quality, max(e.quality_index) AS max_quality,
                   min(e.assortment) AS min_assortment, max(e.assortment) AS max_assortment
            FROM logs l LEFT JOIN eligible e ON e.id=l.id GROUP BY l.policy ORDER BY l.policy
            """, seriesId);
    }

    /**
     * Загружает параметры и фактические результаты производственных циклов.
     *
     * @param manufacturerId идентификатор производителя
     * @return циклы производителя в хронологическом порядке
     */
    public List<CycleRow> cycles(long manufacturerId) {
        return jdbc.query("""
            SELECT o.start_date, o.expected_days, p.product_count, p.production_capacity_per_day,
                   p.price, p.cost_price, p.assortment, p.quality_index, p.business_credit_amount,
                   o.observed_days, o.products_sold, o.products_produced, o.revenue, o.payments,
                   o.ending_stock, o.balance_change, o.complete
            FROM cycle_observation o JOIN production_parameters p ON p.id=o.production_parameters_id
            WHERE o.manufacturer_id=? ORDER BY o.start_date,p.id
            """, (rs, row) -> new CycleRow(rs.getInt("start_date"), rs.getInt("expected_days"),
            (Integer) rs.getObject("product_count"), (Integer) rs.getObject("production_capacity_per_day"),
            rs.getBigDecimal("price"), rs.getBigDecimal("cost_price"), (Integer) rs.getObject("assortment"),
            rs.getBigDecimal("quality_index"), rs.getBigDecimal("business_credit_amount"),
            rs.getInt("observed_days"), rs.getInt("products_sold"), rs.getInt("products_produced"),
            rs.getBigDecimal("revenue"), rs.getBigDecimal("payments"), (Integer) rs.getObject("ending_stock"),
            rs.getBigDecimal("balance_change"), rs.getBoolean("complete")), manufacturerId);
    }

    /**
     * Рассчитывает полноту наблюдений производственных циклов завершённых игр серии.
     *
     * @param seriesId идентификатор серии
     * @return счётчики полных, неполных и не давших продаж циклов
     */
    public Coverage coverage(long seriesId) {
        return jdbc.queryForObject("""
            SELECT count(p.id) AS total_cycles,
                   count(p.id) FILTER (WHERE o.complete) AS complete_cycles,
                   count(p.id) FILTER (WHERE o.id IS NULL OR NOT o.complete) AS incomplete_cycles,
                   count(p.id) FILTER (WHERE o.complete AND o.products_sold=0) AS zero_sales_cycles
            FROM production_parameters p
            JOIN manufacturer m ON m.id=p.manufacturer_id
            JOIN experiment_run r ON r.game_id=m.game_id
            LEFT JOIN cycle_observation o ON o.production_parameters_id=p.id
            WHERE r.series_id=? AND r.status='COMPLETED'
            """, (rs, row) -> new Coverage(rs.getLong("total_cycles"), rs.getLong("complete_cycles"),
             rs.getLong("incomplete_cycles"), rs.getLong("zero_sales_cycles")), seriesId);
    }

    public record Coverage(long totalCycles, long completeCycles, long incompleteCycles, long zeroSalesCycles) {
        /**
         * Преобразует счётчики покрытия в модель с именами полей шаблона.
         *
         * @return неизменяемое отображение показателей покрытия
         */
        public Map<String, Object> templateModel() {
            return Map.of("total_cycles", totalCycles, "complete_cycles", completeCycles,
                "incomplete_cycles", incompleteCycles,
                "zero_sales_cycles", zeroSalesCycles);
        }
    }

    public record CycleRow(int startDate, int timeToMarket, Integer productCount,
                           Integer productionCapacityPerDay, BigDecimal price, BigDecimal costPrice,
                           Integer assortment, BigDecimal qualityIndex, BigDecimal businessCreditAmount,
                           int observedDays, int observedSold, int observedProduced, BigDecimal observedRevenue,
                           BigDecimal observedPayments, Integer endingStock, BigDecimal balanceChange,
                           boolean complete) {
        /**
         * Преобразует цикл в модель строки аналитического шаблона.
         *
         * @return упорядоченное отображение параметров и наблюдений цикла
         */
        public Map<String, Object> templateModel() {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("start_date", startDate); row.put("time_to_market", timeToMarket);
            row.put("product_count", productCount); row.put("production_capacity_per_day", productionCapacityPerDay);
            row.put("price", price); row.put("cost_price", costPrice); row.put("assortment", assortment);
            row.put("quality_index", qualityIndex); row.put("business_credit_amount", businessCreditAmount);
            row.put("observed_days", observedDays); row.put("observed_sold", observedSold);
            row.put("observed_produced", observedProduced); row.put("observed_revenue", observedRevenue);
            row.put("observed_payments", observedPayments); row.put("ending_stock", endingStock);
            row.put("balance_change", balanceChange); row.put("complete", complete);
            return row;
        }
    }
}
