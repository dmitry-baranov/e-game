package ru.itis.diploma.game.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import freemarker.template.Configuration;
import ru.itis.diploma.game.dto.StrategyAdvice;
import org.junit.jupiter.api.Test;
import ru.itis.diploma.game.dto.StrategyPlan;
import ru.itis.diploma.game.dto.StrategySnapshot;
import ru.itis.diploma.game.model.Manufacturer;
import ru.itis.diploma.game.model.Account;
import ru.itis.diploma.game.model.Game;
import ru.itis.diploma.game.model.enums.GameStatus;

import java.io.StringWriter;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.HashMap;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertFalse;

class StrategyTemplateTest {
    @Test
    void rendersStartingAndOperatingPagesWithoutDatabase() throws Exception {
        var config = new Configuration(Configuration.VERSION_2_3_31);
        config.setClassLoaderForTemplateLoading(getClass().getClassLoader(), "/templates");
        var owner = Manufacturer.builder().saveRecommendationHistory(false).build();
        for (boolean opened : List.of(false, true)) {
            var snapshot = new StrategySnapshot(1, 0, opened, BigDecimal.ZERO, 0,
                BigDecimal.ONE, BigDecimal.ONE, BigDecimal.ONE, BigDecimal.TEN, BigDecimal.TEN,
                BigDecimal.TEN, 12, opened ? 10 : null, opened ? 20 : null, opened ? 2 : null,
                opened ? new BigDecimal("0.5") : null, opened ? BigDecimal.TEN : null, 0, 0,
                List.of(), List.of(), List.of(), null);
            var writer = new StringWriter();
            var data = new HashMap<String, Object>(Map.of("gameId", 1, "snapshot", snapshot,
                "owner", owner, "plans", List.of(), "history", List.of(), "requestKey", "request",
                "plan", new StrategyPlan()));
            var advice = new StrategyCoordinator(new StrategyMarketAgent(), new StrategyProductionAgent(),
                new StrategyFinancialAgent(), new EconoFormerClient(new ObjectMapper(), ""), new BigDecimal("0.2"))
                .recommend(snapshot, null);
            if (!opened) advice.getRecommendations().getFirst().setForecast(
                new StrategyAdvice.Forecast(BigDecimal.ONE, BigDecimal.TEN, BigDecimal.ZERO, new BigDecimal("0.1"),
                    new StrategyAdvice.Quantiles(BigDecimal.ZERO, BigDecimal.TEN, BigDecimal.TEN),
                    null, null, BigDecimal.TEN, BigDecimal.ZERO));
            data.put("advice", advice);
            config.getTemplate("strategies.ftlh").process(data, writer);
            assertTrue(writer.toString().contains("Торговые стратегии"));
            assertTrue(writer.toString().contains("Осторожный старт") || opened);
            if (!opened) {
                assertTrue(writer.toString().contains("EconoFormer прогнозирует"));
                assertTrue(writer.toString().contains("P10–P90"));
                assertTrue(writer.toString().contains("IQL:"));
                assertTrue(writer.toString().contains("Перенести в форму производства"));
            }
        }
    }

    @Test
    void productionFormsCanBePrefilledAndStayEditable() throws Exception {
        var config = new Configuration(Configuration.VERSION_2_3_31);
        config.setClassLoaderForTemplateLoading(getClass().getClassLoader(), "/templates");
        var plan = new StrategyPlan();
        plan.setProductCount(123);
        plan.setPrice(new BigDecimal("17.25"));
        plan.setCapacity(15);
        var game = Game.builder().id(1L).baseCostPrice(BigDecimal.TEN)
            .productPower(BigDecimal.TEN).baseAdvertisementPrice(BigDecimal.ONE).build();
        var manufacturer = Manufacturer.builder().enteredInitialProductionParameters(true)
            .balance(BigDecimal.TEN).productionCapacityPerDay(15).build();
        for (var form : List.of("define_initial_production_params.ftlh", "define_new_production_params.ftlh")) {
            var writer = new StringWriter();
            config.getTemplate(form).process(Map.of("game", game, "manufacturer", manufacturer, "suggestedPlan", plan), writer);
            var html = writer.toString();
            assertTrue(html.contains("id=\"productCount\" value=\"123\""));
            assertTrue(html.contains("id=\"price\" value=\"17.25\""));
        }
    }

    @Test
    void gamePageRendersPlayersDailyResultsAndPayments() throws Exception {
        var config = new Configuration(Configuration.VERSION_2_3_31);
        config.setClassLoaderForTemplateLoading(getClass().getClassLoader(), "/templates");
        var game = Game.builder().id(1L).status(GameStatus.FINISHED).currentDay(1).timeUnit(1)
            .productPower(BigDecimal.TEN).salesTax(BigDecimal.TEN)
            .investmentCreditTermMonths(new BigDecimal("12"))
            .interestRateInvestmentCredit(BigDecimal.TEN).build();
        var snapshot = new StrategySnapshot(1, 1, true, BigDecimal.TEN, 5,
            BigDecimal.ONE, BigDecimal.ONE, BigDecimal.ONE, BigDecimal.TEN,
            BigDecimal.TEN, BigDecimal.TEN, 12, 10, 10, 1, BigDecimal.ONE,
            BigDecimal.TEN, 0, 1, List.of(), List.of(),
            List.of(new StrategySnapshot.Payment(30, BigDecimal.TEN, "Оборотный кредит")), null);
        var writer = new StringWriter();
        var model = new HashMap<String, Object>(Map.of("game", game, "account", Account.builder().id(2L).build(),
            "manufacturer", Manufacturer.builder().id(3L).build(), "productionParameters", List.of(),
            "gameResults", List.of(), "ownSnapshot", snapshot,
            "dailySales", List.of(new StrategySnapshot.Sale(1, 5, 10, 5))));
        model.put("experimentEnabled", false);
        config.getTemplate("game.ftlh").process(model, writer);
        assertTrue(writer.toString().contains("Сейчас на складе: 5"));
        assertTrue(writer.toString().contains("Оборотный кредит"));
        assertTrue(writer.toString().contains("/game/1/analysis"));
        model.put("experimentEnabled", true);
        writer = new StringWriter();
        config.getTemplate("game.ftlh").process(model, writer);
        assertFalse(writer.toString().contains("/game/1/analysis"));
    }
}
