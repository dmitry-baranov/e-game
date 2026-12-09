package ru.itis.diploma.game.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import ru.itis.diploma.game.dto.StrategyAdvice;
import ru.itis.diploma.game.dto.StrategySnapshot;
import java.math.BigDecimal;
import java.util.List;
import java.util.stream.IntStream;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class StrategyCoordinatorTest {
    private final StrategyCoordinator coordinator = new StrategyCoordinator(new StrategyMarketAgent(),
        new StrategyProductionAgent(), new StrategyFinancialAgent(),
        new EconoFormerClient(new ObjectMapper(), ""), new BigDecimal("0.20"));

    private StrategySnapshot snapshot(int days, BigDecimal balance, List<StrategySnapshot.Payment> payments) {
        return new StrategySnapshot(1, 12, true, balance, 10, new BigDecimal("2"),
            BigDecimal.ONE, BigDecimal.TEN, BigDecimal.TEN, BigDecimal.TEN, BigDecimal.TEN,
            12, 10, 20, 2, new BigDecimal("0.5"), new BigDecimal("2"), 0, 2,
            IntStream.range(0, days).mapToObj(i -> new StrategySnapshot.Sale(i + 1, i + 4, 10, 10)).toList(),
            List.of(new StrategySnapshot.Competitor(new BigDecimal("3"), BigDecimal.ONE, 2, 0)), payments, "HOLD");
    }

    @Test
    void withSevenDaysUsesObservedPercentilesAndKnownPayments() {
        var advice = coordinator.recommend(snapshot(7, new BigDecimal("100"),
            List.of(new StrategySnapshot.Payment(13, new BigDecimal("20"), "Кредит"))), null);
        assertEquals(3, advice.getRecommendations().size());
        assertNotNull(advice.getRecommendedKey());
        var hold = advice.getRecommendations().get(0);
        assertEquals(5, hold.getLowSales());
        assertEquals(7, hold.getNormalSales());
        assertEquals(9, hold.getHighSales());
        assertEquals(new BigDecimal("29.00"), hold.getReserve()); // 1.25*20 + 0.2*20
    }

    @Test
    void withoutHistoryNeverFabricatesNumericDemand() {
        var advice = coordinator.recommend(snapshot(2, new BigDecimal("100"), List.of()), null);
        assertFalse(advice.getRecommendations().isEmpty());
        assertNull(advice.getRecommendations().get(0).getLowSales());
    }

    @Test
    void returnsTheBestAffordableForecastInsideTheRiskLimit() {
        var snapshot = snapshot(7, new BigDecimal("100"), List.of());
        var scorer = mock(EconoFormerClient.class);
        when(scorer.forecast(eq(snapshot), anyList())).thenAnswer(invocation -> {
            List<StrategyAdvice.Card> cards = invocation.getArgument(1);
            assertTrue(cards.size() >= 3);
            assertTrue(cards.stream().allMatch(card -> card.getCycleDays() == snapshot.cycleDays()));
            return cards.stream().map(card -> {
                var key = card.getKey();
                var capital = BigDecimal.valueOf(key.equals("HIGHER_PRICE") ? 100 : key.equals("LOWER_PRICE") ? 50 : 10);
                var risk = new BigDecimal(key.equals("HIGHER_PRICE") ? "0.40" : "0.10");
                return new StrategyAdvice.Forecast(BigDecimal.TEN, capital, BigDecimal.ONE, risk);
            }).toList();
        });
        var advisor = new StrategyCoordinator(new StrategyMarketAgent(), new StrategyProductionAgent(),
            new StrategyFinancialAgent(), scorer, new BigDecimal("0.20"));

        var advice = advisor.recommend(snapshot, null);
        assertEquals("LOWER_PRICE", advice.getRecommendedKey());
        assertTrue(advice.getRecommendations().stream().anyMatch(card ->
            card.getKey().equals(advice.getRecommendedKey()) &&
                card.getForecast().capitalChange().compareTo(BigDecimal.valueOf(50)) == 0));
    }

    @Test
    void hybridUsesPolicyAmongRiskEligiblePlansRatherThanMaximumQ() {
        var snapshot = snapshot(7, new BigDecimal("100"), List.of());
        var scorer = mock(EconoFormerClient.class);
        when(scorer.forecast(eq(snapshot), anyList())).thenAnswer(invocation -> {
            List<StrategyAdvice.Card> cards = invocation.getArgument(1);
            return cards.stream().map(card -> {
                var key = card.getKey();
                var score = BigDecimal.valueOf(key.equals("HIGHER_PRICE") ? 0 : key.equals("LOWER_PRICE") ? -1 : -10);
                var risk = new BigDecimal(key.equals("HIGHER_PRICE") ? "0.40" : "0.10");
                return new StrategyAdvice.Forecast(BigDecimal.TEN, BigDecimal.TEN, BigDecimal.ONE, risk,
                    null, null, null, BigDecimal.valueOf(key.equals("LOWER_PRICE") ? 1 : 100), score);
            }).toList();
        });
        var advisor = new StrategyCoordinator(new StrategyMarketAgent(), new StrategyProductionAgent(),
            new StrategyFinancialAgent(), scorer, new BigDecimal("0.20"));
        assertEquals("LOWER_PRICE", advisor.recommend(snapshot, null).getRecommendedKey());
    }

    @Test
    void unaffordableAlternativesAreExcludedWithoutChangingInput() {
        var snapshot = snapshot(7, BigDecimal.ZERO, List.of());
        var advice = coordinator.recommend(snapshot, null);
        assertTrue(advice.getRecommendations().isEmpty());
        assertEquals(BigDecimal.ZERO, snapshot.balance());
    }

}
