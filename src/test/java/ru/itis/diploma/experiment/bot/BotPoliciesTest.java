package ru.itis.diploma.experiment.bot;

import org.junit.jupiter.api.Test;
import ru.itis.diploma.experiment.bot.model.BotDecision;
import ru.itis.diploma.game.dto.StrategySnapshot;

import java.math.BigDecimal;
import java.util.HashSet;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BotPoliciesTest {
    private final BotPolicies policies = new BotPolicies();

    @Test
    void eightUserPoliciesAreSelectable() {
        assertEquals(List.of("CAUTIOUS", "PRICE", "STOCK", "QUALITY", "ADVERTISING", "ASSORTMENT", "MARGIN", "EXPLORER"), List.of(BotPolicies.NAMES));
        assertEquals(new HashSet<>(List.of(BotPolicies.NAMES)), BotPolicies.DESCRIPTIONS.keySet());
        assertTrue(!BotPolicies.DESCRIPTIONS.containsKey("RULES"));
        assertTrue(!BotPolicies.DESCRIPTIONS.containsKey("EVAL_RULES"));
        assertTrue(!BotPolicies.DESCRIPTIONS.containsKey("MODEL"));
    }

    @Test
    void startNeedsNeitherSalesHistoryNorOwnBalance() {
        var start = new StrategySnapshot(1, 0, false, null, 0, BigDecimal.TEN,
            BigDecimal.ONE, BigDecimal.TEN, new BigDecimal("5"), BigDecimal.ONE, BigDecimal.ONE,
            12, null, null, null, null, null, 0, 0, List.of(), List.of(), List.of(), null);

        assertEquals(10, decide(start, "CAUTIOUS").action().getProductCount());
        assertEquals(20, decide(start, "PRICE").action().getProductCount());
        assertEquals(20, decide(start, "STOCK").action().getProductCount());
        assertEquals(40, policies.decide(start, "STOCK", 0, "bots-v7").action().getProductCount());
        assertThrows(IllegalArgumentException.class,
            () -> decide(start, "PRICE_MEDIAN"));
    }

    @Test
    void priceUsesVisibleCompetitorWithoutSellingBelowMinimumMarkup() {
        var competitor = new StrategySnapshot.Competitor(
            new BigDecimal("5"), new BigDecimal("0.5"), 2, 0);
        var view = new StrategySnapshot(1, 4, true, BigDecimal.TEN, 0, BigDecimal.TEN,
            BigDecimal.ONE, BigDecimal.TEN, new BigDecimal("5"), BigDecimal.ONE, BigDecimal.ONE,
            12, 10, 30, 2, new BigDecimal("0.6"), BigDecimal.TEN, 0, 3,
            List.of(), List.of(competitor), List.of(), null);

        var plan = policies.decide(view, "PRICE", 0, "bots-v7").action();
        assertEquals(new BigDecimal("6.30"), plan.getPrice());
        assertEquals(30, plan.getProductCount());
    }

    @Test
    void stockPolicyReducesBatchWhenStockExceedsPreviousProduction() {
        var view = new StrategySnapshot(1, 4, true, BigDecimal.TEN, 40, BigDecimal.TEN,
            BigDecimal.ONE, BigDecimal.TEN, new BigDecimal("5"), BigDecimal.ONE, BigDecimal.ONE,
            12, 10, 30, 2, new BigDecimal("0.6"), BigDecimal.TEN, 0, 3,
            List.of(), List.of(), List.of(), null);

        var plan = policies.decide(view, "STOCK", 0, "bots-v7").action();
        assertEquals(20, plan.getProductCount());
    }

    @Test
    void recommendationPoliciesCannotBeSelected() {
        var view = new StrategySnapshot(1, 0, false, null, 0, BigDecimal.TEN,
            BigDecimal.ONE, BigDecimal.TEN, new BigDecimal("5"), BigDecimal.ONE, BigDecimal.ONE,
            12, null, null, null, null, null, 0, 0, List.of(), List.of(), List.of(), null);
        for (String name : List.of("RULES", "EVAL_RULES", "MODEL"))
            assertThrows(IllegalArgumentException.class, () -> decide(view, name));
    }

    @Test
    void stockReplenishesOnlyMissingUnitsAndIgnoresDaysWithNoGoods() {
        var sold = new StrategySnapshot.Sale(9, 6, 0, 4);
        var emptyDay = new StrategySnapshot.Sale(10, 0, 0, 0);
        var decision = decide(view(14, "100", List.of(emptyDay, sold), List.of(), List.of()), "STOCK");

        assertEquals(24, decision.reorderPoint());
        assertEquals(10, decision.action().getProductCount());
        // The old guard would skip because 14 > 10; the new guard compares 14 with 24.
    }

    @Test
    void stockWaitsOnExcessInventoryWhenRecentSalesFall() {
        var slowDay = new StrategySnapshot.Sale(10, 0, 0, 10);
        var betterDay = new StrategySnapshot.Sale(9, 6, 0, 10);
        var decision = decide(view(10, "100", List.of(slowDay, betterDay), List.of(), List.of()), "STOCK");

        assertEquals(12, decision.reorderPoint());
        assertEquals(2, decision.action().getProductCount());
        var wait = decide(view(12, "100", List.of(slowDay, betterDay), List.of(), List.of()), "STOCK");
        assertEquals(12, wait.reorderPoint());
    }

    @Test
    void cautiousReservesUpcomingPaymentsAndDoesNotBorrowToReplenish() {
        var sales = List.of(new StrategySnapshot.Sale(10, 6, 0, 0));
        var due = new StrategySnapshot.Payment(13, new BigDecimal("15"), "кредит");
        var later = new StrategySnapshot.Payment(19, new BigDecimal("100"), "кредит");
        var limited = decide(view(0, "30", sales, List.of(), List.of(due, later)), "CAUTIOUS");
        var broke = decide(view(0, "15", sales, List.of(), List.of(due)), "CAUTIOUS");

        assertEquals(2, limited.action().getProductCount());
        assertTrue(limited.hasBudget());
        assertFalse(broke.hasBudget());
    }

    @Test
    void stockOnlyBudgetsForLimitedCreditWhenSalesSupportIt() {
        var strongSales = List.of(new StrategySnapshot.Sale(10, 10, 10, 0));
        var slowSales = List.of(new StrategySnapshot.Sale(10, 1, 1, 0));

        var strong = decide(view(0, "0", strongSales, List.of(), List.of()), "STOCK");
        var slow = decide(view(0, "0", slowSales, List.of(), List.of()), "STOCK");

        assertEquals(10, strong.action().getProductCount());
        assertTrue(strong.hasBudget());
        assertFalse(slow.hasBudget());
        assertFalse(decide(view(0, "0", List.of(), List.of(), List.of()), "STOCK").hasBudget());
    }

    @Test
    void priceUsesMedianComparableOffersRatherThanChasingACheapOutlier() {
        var sales = List.of(new StrategySnapshot.Sale(10, 0, 0, 20));
        var competitors = List.of(competitor("2", "0.2"), competitor("1", "0.6"),
            competitor("9.8", "0.6"), competitor("10", "0.6"));
        var decision = decide(view(20, "100", sales, competitors, List.of()), "PRICE");

        assertEquals(new BigDecimal("9.51"), decision.action().getPrice());
        assertEquals(1, decision.action().getProductCount());
        assertNull(decision.reorderPoint(), "Allow repricing excess inventory without a full new batch");
    }

    @Test
    void priceRisesAfterStrongSalesAndDoesNotPriceBelowAfterTaxMargin() {
        var strongSales = List.of(new StrategySnapshot.Sale(10, 10, 10, 0));
        var noSales = List.of(new StrategySnapshot.Sale(10, 0, 0, 20));
        var strong = decide(view(0, "100", strongSales, List.of(), List.of()), "PRICE");
        var low = decide(view(20, "100", noSales, List.of(competitor("1", "0.6")), List.of()), "PRICE");
        var atFloor = new StrategySnapshot(1, 10, true, BigDecimal.TEN, 20, BigDecimal.TEN,
            BigDecimal.ONE, BigDecimal.TEN, new BigDecimal("5"), BigDecimal.ONE, BigDecimal.ONE,
            12, 10, 30, 2, new BigDecimal("0.6"), new BigDecimal("7.58"), 0, 3,
            noSales, List.of(competitor("1", "0.6")), List.of(), null);

        assertEquals(new BigDecimal("10.30"), strong.action().getPrice());
        assertEquals(new BigDecimal("9.20"), low.action().getPrice());
        var floor = decide(atFloor, "PRICE");
        assertEquals(new BigDecimal("7.58"), floor.action().getPrice());
        assertEquals(1, floor.reorderPoint());
    }

    @Test
    void fiveNewPoliciesUseDistinctEconomicLevers() {
        var start = new StrategySnapshot(1, 0, false, null, 0, BigDecimal.TEN,
            BigDecimal.ONE, BigDecimal.TEN, new BigDecimal("5"), BigDecimal.ONE, BigDecimal.ONE,
            12, null, null, null, null, null, 0, 0, List.of(), List.of(), List.of(), null);
        assertEquals(new BigDecimal("0.85"), decide(start, "QUALITY").action().getQualityIndex());
        assertTrue(decide(start, "ADVERTISING").action().getAdvertisingIntensityIndex() > 0);
        assertEquals(6, decide(start, "ASSORTMENT").action().getAssortment());
        var margin = decide(start, "MARGIN").action();
        assertTrue(margin.getPrice().compareTo(margin.getQualityIndex().multiply(BigDecimal.TEN).multiply(BigDecimal.TWO)) > 0);
        var explorer = new HashSet<String>();
        for (int i = 0; i < 50; i++) {
            var plan = policies.decide(start, "EXPLORER", i, BotPolicies.VERSION).action();
            assertEquals(plan, policies.decide(start, "EXPLORER", i, BotPolicies.VERSION).action());
            explorer.add(plan.toString());
            assertValidPlan(plan, 10 + i % 5);
        }
        assertTrue(explorer.size() > 20);
        assertThrows(IllegalArgumentException.class, () -> policies.decide(start, "QUALITY", 0, "bots-v8"));
    }

    @Test
    void allPoliciesProduceValidPlansUnderLongGameConditions() {
        for (String name : BotPolicies.NAMES) {
            for (String cash : List.of("0", "1", "100", "1000")) {
                for (int stock : List.of(0, 5, 100)) {
                    for (int sold : List.of(0, 2, 10)) {
                        var snapshot = view(stock, cash,
                            List.of(new StrategySnapshot.Sale(10, sold, 10, stock)),
                            List.of(competitor("12", "0.6")), List.of());
                        var decision = decide(snapshot, name);
                        assertValidPlan(decision.action(), 10);
                    }
                }
            }
        }
    }

    @Test
    void legacyV8KeepsAdaptiveStockRules() {
        var snapshot = view(14, "100", List.of(new StrategySnapshot.Sale(9, 6, 0, 4)),
            List.of(), List.of());
        var old = policies.decide(snapshot, "STOCK", 0, "bots-v8");
        assertEquals(24, old.reorderPoint());
        assertEquals(old.action(), decide(snapshot, "STOCK").action());
        assertTrue(BotPolicies.isAdaptive("bots-v8"));
    }

    private void assertValidPlan(ru.itis.diploma.game.dto.CommonProductionParameters plan, int capacity) {
        assertTrue(plan.getProductCount() >= 1);
        assertTrue(plan.getPrice().signum() > 0);
        assertTrue(plan.getQualityIndex().signum() >= 0 && plan.getQualityIndex().compareTo(BigDecimal.ONE) <= 0);
        assertTrue(plan.getAssortment() >= 1 && plan.getAssortment() <= plan.getProductCount());
        assertTrue(plan.getAdvertisingIntensityIndex() >= 0 && plan.getAdvertisingIntensityIndex() <= 7);
        assertTrue(plan.getAdvertisingDays() >= 0 && plan.getAdvertisingDays() <= (plan.getProductCount()+capacity-1)/capacity);
        assertEquals(plan.getAdvertisingIntensityIndex()==0, plan.getAdvertisingDays()==0);
    }

    private BotDecision decide(StrategySnapshot view, String policy) {
        return policies.decide(view, policy, 0, BotPolicies.VERSION);
    }

    private static StrategySnapshot view(int stock, String balance, List<StrategySnapshot.Sale> sales,
                                         List<StrategySnapshot.Competitor> competitors,
                                         List<StrategySnapshot.Payment> payments) {
        return new StrategySnapshot(1, 10, true, new BigDecimal(balance), stock, BigDecimal.TEN,
            BigDecimal.ONE, BigDecimal.TEN, new BigDecimal("5"), BigDecimal.ONE, BigDecimal.ONE,
            12, 10, 30, 2, new BigDecimal("0.6"), BigDecimal.TEN, 0, 3, sales, competitors, payments, null);
    }

    private static StrategySnapshot.Competitor competitor(String price, String quality) {
        return new StrategySnapshot.Competitor(new BigDecimal(price), new BigDecimal(quality), 2, 0);
    }
}
