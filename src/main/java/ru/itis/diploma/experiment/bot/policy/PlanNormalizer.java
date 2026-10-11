package ru.itis.diploma.experiment.bot.policy;

import ru.itis.diploma.game.dto.CommonProductionParameters;
import ru.itis.diploma.game.dto.StrategySnapshot;

import java.math.BigDecimal;
import java.math.RoundingMode;

public final class PlanNormalizer {
    /**
     * Запрещает создание служебного класса нормализации.
     */
    private PlanNormalizer() {}

    public enum Profile { BASIC, EXPANDED, RECOMMENDATION }

    /**
     * Приводит предложенные параметры к ограничениям выбранного профиля, используя
     * видимую производственную мощность или безопасное стартовое значение. Профиль
     * {@code EXPANDED} ограничивает все управляемые параметры и минимальную маржу;
     * остальные профили сохраняют семантику источника рекомендации.
     *
     * @param snapshot снимок с базовой стоимостью и мощностью
     * @param profile набор правил нормализации
     * @param count предлагаемый размер партии
     * @param price предлагаемая цена
     * @param quality предлагаемый индекс качества
     * @param assortment предлагаемый ассортимент
     * @param ads предлагаемая интенсивность рекламы
     * @param days предлагаемая длительность рекламы
     * @return новый объект допустимых производственных параметров
     */
    public static CommonProductionParameters normalize(StrategySnapshot snapshot, Profile profile, int count,
                                                        BigDecimal price, BigDecimal quality, int assortment,
                                                        int ads, int days) {
        return normalize(snapshot, profile, count, price, quality, assortment, ads, days,
            snapshot.capacity() == null ? 10 : snapshot.capacity());
    }

    /**
     * Нормализует план с явно заданной эффективной мощностью. Это позволяет тематическим
     * политикам применять ту же вычисленную мощность и не расходиться на стартовом ходу.
     *
     * @param snapshot снимок с базовыми параметрами игры
     * @param profile набор правил нормализации
     * @param count предлагаемый размер партии
     * @param price предлагаемая цена
     * @param quality предлагаемый индекс качества
     * @param assortment предлагаемый ассортимент
     * @param ads предлагаемая интенсивность рекламы
     * @param days предлагаемая длительность рекламы
     * @param effectiveCapacity мощность, относительно которой ограничивается партия и реклама
     * @return новый объект допустимых производственных параметров
     */
    static CommonProductionParameters normalize(StrategySnapshot snapshot, Profile profile, int count,
                                                 BigDecimal price, BigDecimal quality, int assortment,
                                                 int ads, int days, int effectiveCapacity) {
        if (profile == Profile.EXPANDED) {
            int capacity = Math.max(1, effectiveCapacity);
            count = bounded(count, 1, capacity * 6);
            quality = quality.max(new BigDecimal("0.20")).min(BigDecimal.ONE);
            assortment = bounded(assortment, 1, count);
            ads = bounded(ads, 0, 7);
            days = ads == 0 ? 0 : bounded(days == 0 ? 1 : days, 1, (count + capacity - 1) / capacity);
            price = price.max(snapshot.baseCost().multiply(quality).multiply(new BigDecimal("1.05")))
                .max(new BigDecimal("0.01")).setScale(2, RoundingMode.HALF_UP);
        } else {
            if (profile == Profile.BASIC) assortment = Math.min(count, assortment);
            days = ads == 0 ? 0 : Math.max(1, days);
        }
        var plan = new CommonProductionParameters();
        plan.setProductCount(count);
        plan.setPrice(price);
        plan.setQualityIndex(quality);
        plan.setAssortment(assortment);
        plan.setAdvertisingIntensityIndex(ads);
        plan.setAdvertisingDays(days);
        return plan;
    }

    /**
     * Ограничивает целое значение замкнутым диапазоном.
     *
     * @param value исходное значение
     * @param low нижняя граница
     * @param high верхняя граница
     * @return значение внутри диапазона
     */
    private static int bounded(int value, int low, int high) {
        return Math.max(low, Math.min(high, value));
    }
}
