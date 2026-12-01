package ru.itis.diploma.experiment.bot;

import org.springframework.stereotype.Component;
import ru.itis.diploma.experiment.bot.model.BotDecision;
import ru.itis.diploma.game.dto.CommonProductionParameters;
import ru.itis.diploma.game.dto.StrategySnapshot;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalDouble;

/** Выбирает одну из трёх политик и рассчитывает предлагаемый ботом план производства. */
@Component
public class BotPolicies {
    public static final String VERSION = "bots-v8";
    public static final String[] NAMES = {"CAUTIOUS", "PRICE", "STOCK"};
    public static final Map<String, String> DESCRIPTIONS;

    static {
        Map<String, String> descriptions = new LinkedHashMap<>();
        descriptions.put("CAUTIOUS", "Небольшие партии с резервом под ближайшие платежи");
        descriptions.put("PRICE", "Цена по продажам и сопоставимым предложениям");
        descriptions.put("STOCK", "Пополнение склада по недавнему спросу");
        DESCRIPTIONS = Collections.unmodifiableMap(descriptions);
    }

    /**
     * Вычисляет решение выбранной политики по доступному снимку игры.
     *
     * @param snapshot доступный политике снимок игры
     * @param policy имя политики
     * @param index индекс бота
     * @param version сохранённая версия политик серии
     * @return нормализованное решение
     * @throws IllegalArgumentException если политика не зарегистрирована
     */
    public BotDecision decide(StrategySnapshot snapshot, String policy, int index, String version) {
        return VERSION.equals(version) ? adaptivePlan(snapshot, policy, index) : legacyPlan(snapshot, policy, index);
    }

    private BotDecision adaptivePlan(StrategySnapshot view, String policy, int index) {
        int capacity = view.capacity() == null ? 10 + index % 5 : view.capacity();
        int coverageDays = switch (policy) {
            case "CAUTIOUS" -> 2;
            case "PRICE" -> 3;
            case "STOCK" -> 4;
            default -> throw new IllegalArgumentException("Неизвестная политика бота: " + policy);
        };
        BigDecimal quality = view.quality() != null ? view.quality()
            : new BigDecimal("CAUTIOUS".equals(policy) ? "0.5" : "0.6");
        BigDecimal unitCost = view.baseCost().multiply(quality).setScale(2, RoundingMode.HALF_UP);
        var observedDemand = dailyDemand(view, capacity);
        double demand = observedDemand.orElse(capacity / 2.0);
        BigDecimal price = price(view, policy, capacity, demand, quality, unitCost);

        if (!view.opened()) {
            int count = "CAUTIOUS".equals(policy) ? capacity : capacity * 2;
            return new BotDecision(plan(count, quality, price, 2), null, true);
        }

        int targetStock = Math.max(1, (int) Math.ceil(demand * coverageDays));
        // Цена меняется только с новым циклом. При затоваривании PRICE может уценить весь
        // остаток через минимальную партию, не запуская полноценное пополнение склада.
        boolean repriceStock = "PRICE".equals(policy) && view.stock() >= targetStock
            && view.price() != null && price.compareTo(view.price()) < 0;
        int count = Math.max(1, targetStock - view.stock());
        boolean hasBudget = true;
        if (unitCost.signum() > 0 && view.balance() != null) {
            BigDecimal budget = view.balance();
            if ("CAUTIOUS".equals(policy)) {
                for (var payment : view.payments()) {
                    if (payment.day() <= view.day() + 7) {
                        budget = budget.subtract(payment.amount());
                    }
                }
            } else if (observedDemand.orElse(0) >= capacity / 2.0) {
                // При подтверждённом сбыте допускаем небольшой кредит, но не на всю партию.
                budget = budget.add(unitCost.multiply(BigDecimal.valueOf(capacity)));
            }
            int affordableCount = budget.max(BigDecimal.ZERO).divideToIntegralValue(unitCost)
                .min(BigDecimal.valueOf(count)).intValueExact();
            hasBudget = affordableCount > 0;
            count = Math.max(1, affordableCount);
        }
        return new BotDecision(plan(count, quality, price, 2), repriceStock ? null : targetStock, hasBudget);
    }

    private OptionalDouble dailyDemand(StrategySnapshot view, int capacity) {
        double weightedSales = 0;
        int weights = 0;
        for (var sale : view.sales()) {
            int age = view.day() - sale.day();
            // Нулевые продажи при отсутствии товара не означают нулевой спрос.
            if (age < 0 || age >= 7 || (sale.sold() == 0 && sale.stock() == 0)) {
                continue;
            }
            int weight = 7 - age;
            weightedSales += (double) sale.sold() * weight;
            weights += weight;
        }
        return weights == 0 ? OptionalDouble.empty() : OptionalDouble.of(Math.min(capacity, weightedSales / weights));
    }

    private BigDecimal price(StrategySnapshot view, String policy, int capacity, double demand,
                             BigDecimal quality, BigDecimal unitCost) {
        BigDecimal normalPrice = unitCost.multiply(new BigDecimal("1.8"));
        BigDecimal price = normalPrice;
        if ("PRICE".equals(policy)) {
            BigDecimal marketPrice = comparablePrice(view, quality, normalPrice);
            BigDecimal previous = view.price();
            if (previous == null) {
                price = marketPrice.multiply(new BigDecimal("0.97"));
            } else if (demand < capacity / 2.0) {
                price = previous.min(marketPrice).multiply(new BigDecimal("0.97"))
                    .max(previous.multiply(new BigDecimal("0.92")));
            } else {
                price = previous;
                if (demand >= capacity * 0.75 && view.stock() <= capacity / 2) {
                    price = previous.multiply(new BigDecimal("1.03")).min(normalPrice.max(marketPrice)).max(previous);
                }
            }
        }
        // После налога с продаж оставляем не меньше 20% наценки к себестоимости.
        BigDecimal netShare = BigDecimal.ONE.subtract(view.taxRate().movePointLeft(2));
        BigDecimal floor = netShare.signum() > 0
            ? unitCost.multiply(new BigDecimal("1.20")).divide(netShare, 2, RoundingMode.CEILING) : normalPrice;
        return price.setScale(2, RoundingMode.HALF_UP).max(floor).max(new BigDecimal("0.01"));
    }

    private BigDecimal comparablePrice(StrategySnapshot view, BigDecimal quality, BigDecimal fallback) {
        List<BigDecimal> comparable = view.competitors().stream()
            .filter(c -> c.price() != null && c.price().signum() > 0 && c.quality() != null && c.quality().signum() > 0)
            .filter(c -> c.quality().subtract(quality).abs().compareTo(new BigDecimal("0.15")) <= 0)
            .map(c -> c.price().multiply(quality).divide(c.quality(), 4, RoundingMode.HALF_UP))
            .sorted().toList();
        int size = comparable.size();
        if (size == 0) {
            return fallback;
        }
        return size % 2 == 1 ? comparable.get(size / 2)
            : comparable.get(size / 2 - 1).add(comparable.get(size / 2)).divide(BigDecimal.TWO);
    }

    private BotDecision legacyPlan(StrategySnapshot snapshot, String policy, int index) {
        // На старте часть полей снимка ещё не заполнена: берём стартовые значения.
        int capacity = 10 + index % 5;
        if (snapshot.capacity() != null) {
            capacity = snapshot.capacity();
        }

        int count = capacity * 3;
        if (snapshot.productCount() != null) {
            count = snapshot.productCount();
        }

        BigDecimal quality = new BigDecimal("0.6");
        if (snapshot.quality() != null) {
            quality = snapshot.quality();
        }

        int assortment = 2;
        if (snapshot.assortment() != null) {
            assortment = snapshot.assortment();
        }

        // Каждая политика меняет только нужные ей параметры.
        switch (policy) {
            case "CAUTIOUS" -> {
                count = capacity * 2;
                quality = new BigDecimal("0.5");
            }
            case "PRICE" -> count = capacity * 3;
            case "STOCK" -> {
                int change = capacity;
                if (snapshot.stock() > count) {
                    change = -capacity;
                }
                int proposedCount = count + change;
                int maximumCount = capacity * 5;
                count = Math.min(proposedCount, maximumCount);
                count = Math.max(count, capacity);
            }
            default -> throw new IllegalArgumentException("Неизвестная политика бота: " + policy);
        }

        // Базовая цена учитывает качество; PRICE может снизить её относительно конкурента.
        BigDecimal cost = snapshot.baseCost().multiply(quality);
        BigDecimal price = cost.multiply(new BigDecimal("1.8"));
        if ("PRICE".equals(policy)) {
            BigDecimal cheapest = null;
            for (StrategySnapshot.Competitor competitor : snapshot.competitors()) {
                BigDecimal competitorPrice = competitor.price();
                if (cheapest == null || competitorPrice.compareTo(cheapest) < 0) {
                    cheapest = competitorPrice;
                }
            }
            if (cheapest != null) {
                price = cheapest.multiply(new BigDecimal("0.95"));
            }
        }

        BigDecimal minimumPrice = cost.multiply(new BigDecimal("1.05"));
        price = price.max(minimumPrice);
        price = price.setScale(2, RoundingMode.HALF_UP);

        return new BotDecision(plan(count, quality, price, assortment), null, true);
    }

    private CommonProductionParameters plan(int count, BigDecimal quality, BigDecimal price, int assortment) {
        // Все три политики работают без рекламы; ассортимент не может превышать партию.
        CommonProductionParameters plan = new CommonProductionParameters();
        plan.setProductCount(count);
        plan.setPrice(price);
        plan.setQualityIndex(quality);
        plan.setAssortment(Math.min(count, assortment));
        plan.setAdvertisingIntensityIndex(0);
        plan.setAdvertisingDays(0);
        return plan;
    }
}
