package ru.itis.diploma.game.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import ru.itis.diploma.game.dto.StrategyAdvice;
import ru.itis.diploma.game.dto.StrategySnapshot;
import java.math.BigDecimal;
import java.util.List;
import java.util.stream.IntStream;
import static org.junit.jupiter.api.Assertions.*;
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
    void acceptsExactPolicyActionWithoutGeneratingAlternatives() {
        var snapshot = snapshot(7, new BigDecimal("100"), List.of());
        var model = mock(EconoFormerClient.class);
        when(model.enabled()).thenReturn(true);
        var action = new EconoFormerClient.Action(17, new BigDecimal("2.37"), new BigDecimal("0.6"),
            3, 1, 1, BigDecimal.ZERO, 2, 10);
        when(model.recommend(snapshot, new BigDecimal("0.20")))
            .thenReturn(new EconoFormerClient.Recommendation(action, null, null));
        var advisor = new StrategyCoordinator(new StrategyMarketAgent(), new StrategyProductionAgent(),
            new StrategyFinancialAgent(), model, new BigDecimal("0.20"));
        var advice = advisor.recommend(snapshot, null);
        assertEquals("ML_POLICY", advice.getRecommendedKey());
        assertEquals(1, advice.getRecommendations().size());
        var card = advice.getRecommendations().getFirst();
        assertEquals(17, card.getProductCount());
        assertEquals(new BigDecimal("2.37"), card.getPrice());
        assertEquals(3, card.getAssortment());
        assertEquals(1, card.getAdvertisingDays());
        assertNull(card.getForecast());
        org.mockito.Mockito.verify(model).recommend(snapshot, new BigDecimal("0.20"));
    }

    @Test
    void rejectsRiskyOrInvalidActionsWithoutRuleFallback() {
        var snapshot = snapshot(7, new BigDecimal("100"), List.of());
        var model = mock(EconoFormerClient.class);
        when(model.enabled()).thenReturn(true);
        var valid = new EconoFormerClient.Action(17, BigDecimal.TEN, new BigDecimal("0.6"),
            3, 0, 0, BigDecimal.ZERO, 2, 10);
        var invalid = new EconoFormerClient.Action(17, BigDecimal.TEN, new BigDecimal("0.6"),
            3, 0, 0, BigDecimal.ZERO, 1, 20);
        when(model.recommend(snapshot, new BigDecimal("0.20"))).thenReturn(
            new EconoFormerClient.Recommendation(valid,
                new StrategyAdvice.Forecast(BigDecimal.TEN, BigDecimal.TEN, BigDecimal.ONE, new BigDecimal("0.4")), null),
            new EconoFormerClient.Recommendation(invalid, null, null));
        var advisor = new StrategyCoordinator(new StrategyMarketAgent(), new StrategyProductionAgent(),
            new StrategyFinancialAgent(), model, new BigDecimal("0.20"));
        for (int i = 0; i < 2; i++) {
            var advice = advisor.recommend(snapshot, null);
            assertNull(advice.getRecommendedKey());
            assertTrue(advice.getRecommendations().isEmpty());
            assertNotNull(advice.getCourseMismatch());
        }
    }

    @Test
    void unaffordableAlternativesAreExcludedWithoutChangingInput() {
        var snapshot = snapshot(7, BigDecimal.ZERO, List.of());
        var advice = coordinator.recommend(snapshot, null);
        assertTrue(advice.getRecommendations().isEmpty());
        assertEquals(BigDecimal.ZERO, snapshot.balance());
    }

}
