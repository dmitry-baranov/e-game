package ru.itis.diploma.game.service;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import ru.itis.diploma.game.dto.StrategyAdvice;
import ru.itis.diploma.game.dto.StrategyPlan;
import ru.itis.diploma.game.dto.StrategySnapshot;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

@Service
@RequiredArgsConstructor
public class StrategyCoordinator {
    private final StrategyMarketAgent marketAgent;
    private final StrategyProductionAgent productionAgent;
    private final StrategyFinancialAgent financialAgent;

    public StrategyAdvice recommend(StrategySnapshot snapshot, StrategyPlan personal) {
        var evidence = marketAgent.inspect(snapshot);
        var result = new StrategyAdvice();
        result.setGameDay(snapshot.day());
        result.setGeneratedAt(LocalDateTime.now());
        result.setSelectedStrategy(snapshot.selectedStrategy());
        List<StrategyAdvice.Card> cards = new ArrayList<>();
        if (personal != null) {
            cards.add(card(snapshot, personal, "PERSONAL:" + personal.getId(), personal.getName(),
                "Ваш план; оценка при текущих видимых ценах.", "Изменение условий рынка не включено в расчёт.", evidence));
        }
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
            int changed = expand ? count + Math.max(1, count / 5) : Math.max(1, count - Math.max(1, count / 5));
            if (changed != count) cards.add(card(snapshot, plan(changed, capacity, snapshot.price(), snapshot.quality(),
                    Math.min(changed, snapshot.assortment()), snapshot.advertisingIntensity(), 0),
                expand ? "EXPAND" : "PRESERVE", expand ? "Увеличить выпуск" : "Сохранить ликвидность",
                expand ? "Недавние продажи и небольшой остаток позволяют сравнить партию на 20% больше." :
                    "Партия на 20% меньше: ниже известные расходы.",
                expand ? "Расходы и риск непроданного товара растут." :
                    "При высоких продажах товара может не хватить.", evidence));
            if (evidence.cheapestCompetitor() != null && snapshot.price().compareTo(
                evidence.cheapestCompetitor().price()) > 0) {
                cards.add(card(snapshot, plan(count, capacity, snapshot.price().multiply(new BigDecimal("0.90"))
                        .setScale(2, RoundingMode.HALF_UP), snapshot.quality(), snapshot.assortment(),
                        snapshot.advertisingIntensity(), 0), "PRICE", "Проверить цену",
                    "Снижение цены на 10% для сравнения с рынком.", "Маржа уменьшается; спрос может не вырасти.", evidence));
            } else if (snapshot.advertisingIntensity() < 7) {
                cards.add(card(snapshot, plan(count, capacity, snapshot.price(), snapshot.quality(),
                    snapshot.assortment(), snapshot.advertisingIntensity() + 1, 1),
                    "PROMOTE", "Осторожное продвижение", "Реклама на один уровень выше.",
                    "Дополнительные затраты без гарантии спроса.", evidence));
            }
        }
        result.setRecommendations(cards.stream().filter(c -> c != null).limit(3).toList());
        return result;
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
        if (s.opened() && !key.startsWith("PERSONAL:") && c.getPrice().compareTo(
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
