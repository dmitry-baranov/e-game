package ru.itis.diploma.experiment;

import ru.itis.diploma.experiment.service.ExperimentScenarios;
import ru.itis.diploma.experiment.config.ExperimentConfig;

import org.junit.jupiter.api.Test;
import java.math.BigDecimal;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class ExperimentScenariosTest {
    private final ExperimentScenarios generator = new ExperimentScenarios();

    @Test
    void scenarioDoesNotDependOnWorkerOrder() {
        var c = new ExperimentConfig();
        c.setMinBots(4); c.setMaxBots(50); c.setMaxDays(200); c.setTarget(1000); c.setMaxAttempts(1500);
        var first = generator.generate(c, 42);
        generator.generate(c, 18);
        var again = generator.generate(c, 42);
        assertEquals(first.seed(), again.seed());
        assertEquals(first.market(), again.market());
        assertEquals(first.bots(), again.bots());
        assertEquals(first.horizon(), again.horizon());
        assertEquals(first.game().getDailySpendingLimit(), again.game().getDailySpendingLimit());
        assertTrue(first.horizon() >= c.getMinDays());
        assertTrue(java.util.stream.IntStream.rangeClosed(1, 30)
            .map(i -> generator.generate(c, i).horizon()).distinct().count() > 1,
            "Сроки партий должны различаться в зависимости от рынка");
    }

    @Test
    void currentGeneratorUsesConfiguredDayRange() {
        var c = new ExperimentConfig();
        c.setMinDays(75);
        c.setMaxDays(120);
        c.setTarget(100);
        c.setMaxAttempts(120);
        var horizons = java.util.stream.IntStream.rangeClosed(1, 100)
            .map(i -> generator.generate(c, i).horizon()).boxed().toList();
        assertTrue(horizons.stream().allMatch(days -> days >= 75 && days <= 120));
        assertTrue(horizons.stream().distinct().count() > 20,
            "Диапазон дней должен давать разные детерминированные горизонты");
    }

    @Test
    void evaluationCannotBeStartedWithoutRecommendationPolicies() {
        var c = new ExperimentConfig();
        c.setMode("EVALUATE");
        assertThrows(IllegalArgumentException.class, c::validate);
        assertThrows(IllegalArgumentException.class, () -> generator.generate(c, 1));
    }

    @Test
    void selectedMarketsAndPoliciesAreValidated() {
        var c = new ExperimentConfig();
        c.setMarketMix("BUDGET, ADVERTISING");
        c.setPolicyMix("CAUTIOUS, PRICE");
        c.validate();
        assertEquals(2, c.policies().length);
        assertTrue(java.util.stream.IntStream.rangeClosed(1, 15)
            .mapToObj(i -> generator.generate(c, i).market())
            .allMatch(m -> m.equals("Бюджетный") || m.equals("Дорогая реклама")));
        c.setPolicyMix("PRICE, HIDDEN");
        assertThrows(IllegalArgumentException.class, c::validate);
    }

    @Test
    void existingMarketsRetainMarketV3ParametersAndOldVersionRejectsNewTypes() {
        for (String market : List.of("BUDGET", "COMPETITIVE", "ADVERTISING")) {
            var c = new ExperimentConfig();
            c.setMarketMix(market);
            for (int number = 1; number <= 10; number++) {
                var old = generator.generate(c, number, "market-v3");
                var updated = generator.generate(c, number, "market-v4");
                assertEquals(old.seed(), updated.seed());
                assertEquals(old.market(), updated.market());
                assertEquals(old.bots(), updated.bots());
                assertEquals(old.horizon(), updated.horizon());
                assertEquals(old.game(), updated.game());
            }
        }
        var c = new ExperimentConfig();
        c.setMarketMix("PERISHABLE");
        assertThrows(IllegalArgumentException.class, () -> generator.generate(c, 1, "market-v3"));
    }

    @Test
    void newMarketsChangeOnlyTheirDeclaredConditions() {
        var c = new ExperimentConfig();
        assertEquals(List.of("BUDGET", "COMPETITIVE", "ADVERTISING"), List.of(c.markets()));
        c.setMarketMix("COMPETITIVE");
        var baseline = generator.generate(c, 1, "market-v5");
        var standard = baseline.game();
        for (String market : List.of("QUALITY_FOCUS", "LOYALTY", "CREDIT_CRUNCH", "PERISHABLE", "OVERSUPPLY")) {
            c.setMarketMix(market);
            var scenario = generator.generate(c, 1, "market-v5");
            var game = scenario.game();
            assertEquals(baseline.seed(), scenario.seed(), market);
            assertEquals(baseline.bots(), scenario.bots(), market);
            assertEquals(standard.getBaseCostPrice(), game.getBaseCostPrice(), market);
            assertEquals(standard.getDailySpendingLimit(), game.getDailySpendingLimit(), market);
            switch (market) {
                case "QUALITY_FOCUS" -> {
                    assertEquals(new BigDecimal("6"), game.getQualityWeight());
                    assertEquals(standard.getHabitWeight(), game.getHabitWeight());
                }
                case "LOYALTY" -> {
                    assertEquals(new BigDecimal("10"), game.getHabitWeight());
                    assertEquals(20, game.getHabitTrackingDays());
                }
                case "CREDIT_CRUNCH" -> {
                    assertEquals(new BigDecimal("18"), game.getInterestRateInvestmentCredit());
                    assertEquals(new BigDecimal("24"), game.getInterestRateBusinessCredit());
                    assertEquals(new BigDecimal("60"), game.getProductPower());
                }
                case "PERISHABLE" -> {
                    assertTrue(game.getAbsoluteQualityProductLife() >= 4 && game.getAbsoluteQualityProductLife() <= 7);
                    assertTrue(scenario.horizon() >= c.getMinDays() && scenario.horizon() <= c.getMaxDays());
                }
                case "OVERSUPPLY" -> {
                    assertEquals(Math.max(1, standard.getPurchaseLimit() / 3), game.getPurchaseLimit());
                    assertEquals(standard.getAbsoluteQualityProductLife(), game.getAbsoluteQualityProductLife());
                }
                default -> fail("Неизвестный рынок: " + market);
            }
        }
        c.setMarketMix("QUALITY_FOCUS,UNKNOWN");
        assertThrows(IllegalArgumentException.class, c::validate);
        c.setMarketMix("QUALITY_FOCUS");
        c.validate(); // сохранённая серия продолжает работать
        assertThrows(IllegalArgumentException.class, c::validateNewSeries);
    }

    @Test
    void newDefaultsAndBoundsCoverLongGamesAndFiftyBots() {
        var c = new ExperimentConfig();
        assertEquals(4, c.getMinBots());
        assertEquals(50, c.getMaxBots());
        assertEquals(100, c.getMinDays());
        assertEquals(200, c.getMaxDays());
        c.validateNewSeries();
        var games = java.util.stream.IntStream.rangeClosed(1, 300)
            .mapToObj(i -> generator.generate(c, i)).toList();
        assertTrue(games.stream().allMatch(g -> g.bots() >= 4 && g.bots() <= 50
            && g.horizon() >= 100 && g.horizon() <= 200));
        assertTrue(games.stream().map(ExperimentScenarios.Scenario::bots).distinct().count() > 30);
        assertTrue(games.stream().map(ExperimentScenarios.Scenario::horizon).distinct().count() > 60);
        c.setMinBots(3);
        assertThrows(IllegalArgumentException.class, c::validateNewSeries);
        c.setMinBots(4); c.setMaxBots(51);
        assertThrows(IllegalArgumentException.class, c::validateNewSeries);
        c.setMaxBots(50); c.setMaxDays(201);
        assertThrows(IllegalArgumentException.class, c::validateNewSeries);
    }

    @Test
    void calibratedMarketScalesByParticipantsAndVariesConditions() {
        for (String market : ExperimentScenarios.MARKETS) {
            var small = new ExperimentConfig();
            small.setMarketMix(market); small.setMinBots(4); small.setMaxBots(4);
            var large = new ExperimentConfig();
            large.setMarketMix(market); large.setMinBots(50); large.setMaxBots(50);
            var a = generator.generate(small, 17);
            var b = generator.generate(large, 17);
            assertEquals(a.seed(), b.seed());
            assertEquals(a.game().getPurchaseLimit() * 50, b.game().getPurchaseLimit() * 4);
            assertEquals(0, a.game().getDailySpendingLimit().multiply(BigDecimal.valueOf(50))
                .compareTo(b.game().getDailySpendingLimit().multiply(BigDecimal.valueOf(4))));
            assertEquals(a.game().getBaseCostPrice(), b.game().getBaseCostPrice());
            assertEquals(a.game().getAbsoluteQualityProductLife(), b.game().getAbsoluteQualityProductLife());
            assertTrue(a.game().getPurchaseLimit() > a.bots() * 4);
        }
    }
}
