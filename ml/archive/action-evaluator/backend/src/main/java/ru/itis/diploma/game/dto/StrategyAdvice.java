package ru.itis.diploma.game.dto;

import lombok.Data;
import com.fasterxml.jackson.annotation.JsonIgnore;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

@Data
/** Ответ игроку с карточками советов; бот после упрощения не использует эти карточки. */
public class StrategyAdvice {
    /** Игровой день, на который рассчитаны рекомендации. */
    private int gameDay;
    /** Время создания ответа. */
    private LocalDateTime generatedAt;
    @JsonIgnore
    public String getGeneratedAtText() { return generatedAt == null ? "" : generatedAt.toString(); }
    /** Курс предприятия, выбранный до получения новых советов. */
    private String selectedStrategy;
    /** Пояснение о несовпадении выбранного курса и текущего состояния. */
    private String courseMismatch;
    /** ID сохранённого ответа в истории рекомендаций; может отсутствовать. */
    private Long historyId;
    /** Варианты плана, предложенные игроку. */
    private List<Card> recommendations;
    private String recommendedKey;
    private Boolean opening;

    public record Quantiles(BigDecimal p10, BigDecimal p50, BigDecimal p90) {
        public boolean valid() {
            return p10 != null && p50 != null && p90 != null &&
                p10.compareTo(p50) <= 0 && p50.compareTo(p90) <= 0;
        }
    }

    public record Forecast(BigDecimal sales, BigDecimal capitalChange, BigDecimal stock, BigDecimal cashRisk,
                           Quantiles capitalQuantiles, Quantiles salesQuantiles, Quantiles stockQuantiles,
                           BigDecimal strategicValue, BigDecimal policyScore) {
        public Forecast(BigDecimal sales, BigDecimal capitalChange, BigDecimal stock, BigDecimal cashRisk) {
            this(sales, capitalChange, stock, cashRisk, null, null, null, null, null);
        }
        public boolean valid() {
            return sales != null && sales.signum() >= 0 && capitalChange != null &&
                stock != null && stock.signum() >= 0 && cashRisk != null && cashRisk.signum() >= 0 &&
                cashRisk.compareTo(BigDecimal.ONE) <= 0 &&
                (capitalQuantiles == null || capitalQuantiles.valid()) &&
                (salesQuantiles == null || salesQuantiles.valid() && salesQuantiles.p10().signum() >= 0) &&
                (stockQuantiles == null || stockQuantiles.valid() && stockQuantiles.p10().signum() >= 0) &&
                ((strategicValue == null) == (policyScore == null));
        }
    }

    /** Один вариант рекомендованного плана и связанные с ним оценки. */
    @Data
    public static class Card {
        /** Машинный ключ курса, используемый при выборе карточки. */
        private String key;
        /** Название карточки для игрока. */
        private String name;
        /** Причина рекомендации. */
        private String reason;
        /** Описание риска. */
        private String risk;
        /** Категория уровня риска. */
        private String riskLevel;
        /** Предположение, на котором основана оценка. */
        private String assumption;
        /** Предложенный размер партии. */
        private Integer productCount;
        /** Предложенная мощность в штуках за день. */
        private Integer capacity;
        /** Предложенная цена единицы товара. */
        private BigDecimal price;
        /** Предложенный индекс качества. */
        private BigDecimal quality;
        /** Предложенное число разновидностей товара. */
        private Integer assortment;
        /** Предложенная интенсивность рекламы. */
        private Integer advertisingIntensity;
        /** Предложенное число дней рекламы. */
        private Integer advertisingDays;
        /** Рассчитанная продолжительность производственного цикла. */
        private Integer cycleDays;
        /** Оценка всех затрат на производство и рекламу. */
        private BigDecimal costs;
        /** Оценка необходимого кредита. */
        private BigDecimal credit;
        /** Ожидаемый остаток денег после расходов. */
        private BigDecimal remaining;
        /** Денежный резерв, учитываемый при оценке риска. */
        private BigDecimal reserve;
        /** Число наблюдений, использованных для оценки. */
        private Integer observations;
        /** Пессимистичная оценка продаж, штук. */
        private Integer lowSales;
        /** Обычная оценка продаж, штук. */
        private Integer normalSales;
        /** Оптимистичная оценка продаж, штук. */
        private Integer highSales;
        /** Прогноз денег в пессимистичном сценарии. */
        private BigDecimal lowCash;
        /** Прогноз денег в обычном сценарии. */
        private BigDecimal normalCash;
        /** Прогноз денег в оптимистичном сценарии. */
        private BigDecimal highCash;
        private Forecast forecast;
    }
}
