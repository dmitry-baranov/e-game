package ru.itis.diploma.game.service;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import ru.itis.diploma.game.dto.StrategyAdvice;
import ru.itis.diploma.game.dto.StrategyPlan;
import ru.itis.diploma.game.dto.StrategySnapshot;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Objects;
import java.util.List;

@Service
public class StrategyCoordinator {
    private final StrategyMarketAgent marketAgent;
    private final StrategyProductionAgent productionAgent;
    private final StrategyFinancialAgent financialAgent;

    private final EconoFormerClient econoFormer;
    private final BigDecimal maxCashRisk;

    public StrategyCoordinator(StrategyMarketAgent marketAgent, StrategyProductionAgent productionAgent,
                               StrategyFinancialAgent financialAgent, EconoFormerClient econoFormer,
                               @Value("${strategy.econoformer.max-cash-risk:0.20}") BigDecimal maxCashRisk) {
        this.marketAgent = marketAgent;
        this.productionAgent = productionAgent;
        this.financialAgent = financialAgent;
        this.econoFormer = econoFormer;
        if (maxCashRisk.signum() < 0 || maxCashRisk.compareTo(BigDecimal.ONE) > 0)
            throw new IllegalArgumentException("Порог риска должен быть от 0 до 1");
        this.maxCashRisk = maxCashRisk;
    }

    public StrategyAdvice recommend(StrategySnapshot snapshot, StrategyPlan personal) {
        var evidence = marketAgent.inspect(snapshot);
        var result = new StrategyAdvice();
        result.setGameDay(snapshot.day());
        result.setGeneratedAt(LocalDateTime.now());
        result.setSelectedStrategy(snapshot.selectedStrategy());
        result.setOpening(!snapshot.opened());
        List<StrategyAdvice.Card> cards = new ArrayList<>();
        if (personal != null) {
            cards.add(card(snapshot, personal, "PERSONAL:" + personal.getId(), personal.getName(),
                "Ваш план; оценка при текущих видимых ценах.", "Изменение условий рынка не включено в расчёт.", evidence));
        }
        // When ML is enabled it is the only source of automatic production parameters.
        if (econoFormer.enabled()) {
            var recommendation = econoFormer.recommend(snapshot, maxCashRisk);
            if (recommendation != null && validPlan(snapshot, recommendation.action()) &&
                (recommendation.forecast() == null || recommendation.forecast().valid() &&
                    recommendation.forecast().cashRisk().compareTo(maxCashRisk) <= 0)) {
                var a = recommendation.action();
                var p = plan(a.productCount(), a.capacity(), a.price(), a.quality(), a.assortment(),
                    a.advertisingIntensity(), a.advertisingDays());
                p.setBusinessCreditAmount(a.businessCreditAmount());
                var suggested = card(snapshot, p, "ML_POLICY", "Рекомендация EconoFormer",
                    "Параметры сформированы обученной стратегией из состояния предприятия и рынка.",
                    recommendation.forecast() == null ?
                        "Риск учтён при обучении; вероятность не оценена." :
                        "Прогноз риска для предложенного плана не превышает заданный порог.", evidence);
                if (suggested != null) {
                    suggested.setForecast(recommendation.forecast());
                    cards.add(suggested);
                    result.setRecommendedKey(suggested.getKey());
                }
            }
            if (result.getRecommendedKey() == null)
                result.setCourseMismatch("EconoFormer не предложил допустимый план в пределах доступных средств и заданного риска.");
            cards.removeIf(Objects::isNull);
            result.setRecommendations(cards);
            return result;
        }
        // Explicit rules-only baseline when no ML endpoint is configured.
        if (!snapshot.opened()) {
            cards.add(start(snapshot, "CAUTIOUS", "Осторожный старт", 10, 10, "0.4", 1, 0, "1.8",
                "Небольшая партия и минимум расходов.", "Можно упустить спрос.", evidence));
            cards.add(start(snapshot, "AFFORDABLE", "Доступная цена", 20, 10, "0.5", 2, 0, "1.3",
                "Цена выше себестоимости, но маржа меньше.", "Продажи при снижении цены не гарантированы.", evidence));
            cards.add(start(snapshot, "QUALITY", "Качество и продвижение", 30, 10, "0.8", 3, 1, "2",
                "Выше качество и ограниченная реклама.", "Больше затрат и кредита без гарантии продаж.", evidence));
        } else {
            int count = snapshot.productCount();
            int capacity = snapshot.capacity();
            cards.add(card(snapshot, plan(count, capacity, snapshot.price(), snapshot.quality(),
                    snapshot.assortment(), snapshot.advertisingIntensity(), 0), "HOLD", "Сохранить курс",
                "Без смены цены и партии; дождитесь результатов следующего цикла.",
                "Остаток товара может накапливаться.", evidence));
            boolean expand = evidence.high() != null && snapshot.stock() <= count / 5 &&
                evidence.high() * Math.max(1, snapshot.cycleDays()) >= count * 0.8;
            int changed = expand ? Math.min(1_000_000, count + Math.max(1, count / 5)) :
                Math.max(1, count - Math.max(1, count / 5));
            if (changed != count) cards.add(card(snapshot, plan(changed, capacity, snapshot.price(), snapshot.quality(),
                    Math.min(changed, snapshot.assortment()), snapshot.advertisingIntensity(), 0),
                expand ? "EXPAND" : "PRESERVE", expand ? "Увеличить выпуск" : "Сохранить ликвидность",
                expand ? "Недавние продажи и небольшой остаток позволяют сравнить партию на 20% больше." :
                    "Партия на 20% меньше: ниже известные расходы.",
                expand ? "Расходы и риск непроданного товара растут." :
                    "При высоких продажах товара может не хватить.", evidence));
            if (evidence.cheapestCompetitor() != null && snapshot.price().compareTo(
                evidence.cheapestCompetitor().price()) > 0) {
                cards.add(card(snapshot, plan(count, capacity, priceBy(snapshot.price(), "0.90"), snapshot.quality(), snapshot.assortment(),
                        snapshot.advertisingIntensity(), 0), "PRICE", "Проверить цену",
                    "Снижение цены на 10% для сравнения с рынком.", "Маржа уменьшается; спрос может не вырасти.", evidence));
            } else if (snapshot.advertisingIntensity() < 7) {
                cards.add(card(snapshot, plan(count, capacity, snapshot.price(), snapshot.quality(),
                    snapshot.assortment(), snapshot.advertisingIntensity() + 1, 1),
                    "PROMOTE", "Осторожное продвижение", "Реклама на один уровень выше.",
                    "Дополнительные затраты без гарантии спроса.", evidence));
            }
        }
        cards.removeIf(Objects::isNull);
        var automatic = cards.stream().filter(card -> !card.getKey().startsWith("PERSONAL:")).toList();
        StrategyAdvice.Card suggested = choose(snapshot, evidence, automatic);
        var displayed = new ArrayList<>(cards.stream().limit(3).toList());
        if (suggested != null) {
            result.setRecommendedKey(suggested.getKey());
            if (!displayed.contains(suggested)) displayed.add(suggested);
        }
        result.setRecommendations(displayed);
        return result;
    }

    private StrategyAdvice.Card choose(StrategySnapshot snapshot, StrategyMarketAgent.Evidence evidence,
                                       List<StrategyAdvice.Card> automatic) {
        if (automatic.isEmpty()) return null;
        int days = snapshot.opened() ? Math.max(1, snapshot.cycleDays()) : 2;
        if (!snapshot.opened()) return automatic.getFirst();
        var baseline = automatic.stream().filter(card -> card.getCycleDays() == days).toList();
        if (baseline.isEmpty()) {
            var shortest = automatic.stream().mapToInt(StrategyAdvice.Card::getCycleDays).min().orElseThrow();
            baseline = automatic.stream().filter(card -> card.getCycleDays() == shortest).toList();
        }
        return baseline.stream().min(Comparator
            .comparing((StrategyAdvice.Card card) -> card.getReserve().subtract(card.getRemaining()).max(BigDecimal.ZERO))
            .thenComparing(card -> card.getNormalCash(), Comparator.nullsLast(Comparator.reverseOrder()))
            .thenComparing(StrategyAdvice.Card::getCosts)).orElseThrow();
    }

    private static BigDecimal priceBy(BigDecimal price, String factor) {
        return price.multiply(new BigDecimal(factor)).setScale(2, RoundingMode.HALF_UP)
            .max(new BigDecimal("0.01")).min(new BigDecimal("1000000000"));
    }

    private static boolean validPlan(StrategySnapshot s, EconoFormerClient.Action a) {
        if (a == null || a.productCount() == null || a.capacity() == null || a.price() == null ||
            a.quality() == null || a.assortment() == null || a.advertisingIntensity() == null ||
            a.advertisingDays() == null || a.businessCreditAmount() == null || a.horizonDays() == null)
            return false;
        int n = a.productCount(), capacity = a.capacity(), ads = a.advertisingIntensity(), days = a.advertisingDays();
        if (n < 1 || n > 1_000_000 || capacity < 1 || capacity > 1_000_000 ||
            s.opened() && !Objects.equals(s.capacity(), capacity)) return false;
        int horizon = (n + capacity - 1) / capacity;
        return a.horizonDays() == horizon && a.assortment() >= 1 && a.assortment() <= n &&
            a.price().compareTo(new BigDecimal("0.01")) >= 0 &&
            a.price().compareTo(new BigDecimal("1000000000")) <= 0 &&
            a.price().stripTrailingZeros().scale() <= 2 &&
            a.quality().signum() >= 0 && a.quality().compareTo(BigDecimal.ONE) <= 0 &&
            a.quality().stripTrailingZeros().scale() <= 2 &&
            ads >= 0 && ads <= 7 && days >= 0 && days <= horizon && (ads == 0) == (days == 0) &&
            a.businessCreditAmount().signum() >= 0 && a.businessCreditAmount().stripTrailingZeros().scale() <= 2 &&
            (s.opened() || a.businessCreditAmount().signum() == 0);
    }

    private StrategyAdvice.Card start(StrategySnapshot s, String key, String name, int count, int capacity,
                                      String quality, int assortment, int ads, String margin,
                                      String reason, String risk, StrategyMarketAgent.Evidence evidence) {
        BigDecimal cost = s.baseCost().multiply(new BigDecimal(quality)).setScale(2, RoundingMode.HALF_UP);
        BigDecimal price = cost.multiply(new BigDecimal(margin)).max(new BigDecimal("0.01"))
            .setScale(2, RoundingMode.HALF_UP);
        return card(s, plan(count, capacity, price, new BigDecimal(quality), assortment, ads, ads),
            key, name, reason, risk, evidence);
    }

    private StrategyPlan plan(int count, int capacity, BigDecimal price, BigDecimal quality, int assortment,
                              int ads, int days) {
        var p = new StrategyPlan();
        p.setProductCount(count); p.setCapacity(capacity); p.setPrice(price); p.setQuality(quality);
        p.setAssortment(assortment); p.setAdvertisingIntensity(ads);
        p.setAdvertisingDays(ads == 0 ? 0 : Math.max(1, days));
        return p;
    }

    private StrategyAdvice.Card card(StrategySnapshot s, StrategyPlan p, String key, String name,
                                     String reason, String risk, StrategyMarketAgent.Evidence evidence) {
        var c = new StrategyAdvice.Card();
        c.setKey(key); c.setName(name); c.setReason(reason); c.setRisk(risk);
        c.setProductCount(p.getProductCount()); c.setCapacity(p.getCapacity()); c.setPrice(p.getPrice());
        c.setQuality(p.getQuality()); c.setAssortment(p.getAssortment());
        c.setAdvertisingIntensity(p.getAdvertisingIntensity()); c.setAdvertisingDays(p.getAdvertisingDays());
        c.setCredit(p.getBusinessCreditAmount() == null ? BigDecimal.ZERO : p.getBusinessCreditAmount());
        productionAgent.evaluate(s, c);
        if (s.opened() && !key.startsWith("PERSONAL:") && !key.equals("ML_POLICY") && c.getPrice().compareTo(
            productionAgent.unitCost(s.baseCost(), c)) <= 0) return null;
        if (key.startsWith("PERSONAL:") && c.getPrice().compareTo(
            productionAgent.unitCost(s.baseCost(), c)) <= 0)
            c.setRisk(c.getRisk() + " Цена не покрывает расчётную себестоимость единицы.");
        c.setObservations(evidence.observations());
        c.setLowSales(evidence.low()); c.setNormalSales(evidence.base()); c.setHighSales(evidence.high());
        c.setAssumption("Наблюдаемые продажи за последние " + evidence.observations() +
            " суток; изменения спроса от новой цены/рекламы неизвестны." +
            (evidence.observations() >= 3 && evidence.observations() < 7 ?
                " Короткая история: оценка имеет низкую надёжность." : "") +
            (evidence.low() != null && evidence.low().equals(evidence.high()) ?
                " Одинаковые продажи не означают отсутствия неопределённости." : "") +
            (evidence.stockLimited() ? " Часть дней товар заканчивался — спрос мог быть выше." : "") +
            (evidence.cheapestCompetitor() == null ? " Цены конкурентов пока неизвестны." :
                " Минимальная видимая цена конкурента: " + evidence.cheapestCompetitor().price() +
                    ", качество: " + evidence.cheapestCompetitor().quality() +
                    ", ассортимент: " + evidence.cheapestCompetitor().assortment() +
                    ", реклама: " + evidence.cheapestCompetitor().advertisingIntensity() + "."));
        if (!financialAgent.evaluate(s, c, evidence)) return null;
        return c;
    }
}
