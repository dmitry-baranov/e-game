package ru.itis.diploma.experiment.bot;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import ru.itis.diploma.experiment.config.ExperimentConfig;
import ru.itis.diploma.game.dto.StrategySnapshot;
import ru.itis.diploma.game.model.Manufacturer;
import ru.itis.diploma.game.service.EconoFormerClient;
import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class MlEvaluationPolicyTest {
    private static final String HASH = "a".repeat(64);

    @Test
    void mlRequiresPinnedHashAndIsNotDefaultCollectionPolicy() {
        var config = new ExperimentConfig();
        assertFalse(config.getPolicyMix().contains("ML_V1"));
        config.setPolicyMix("CAUTIOUS,ML_V1");
        assertThrows(IllegalArgumentException.class, config::validateNewSeries);
        config.setModelSha256(HASH);
        assertDoesNotThrow(config::validateNewSeries);
    }

    @Test
    void usesModelPlanWithoutRankOrRuleFallback() {
        var client = mock(EconoFormerClient.class);
        var rules = mock(BotPolicies.class);
        var decisions = new BotDecisions(rules, new ObjectMapper());
        ReflectionTestUtils.setField(decisions, "econoFormer", client);
        var manufacturer = mock(Manufacturer.class);
        var snapshot = mock(StrategySnapshot.class);
        when(manufacturer.getSelectedStrategy()).thenReturn("ML_V1");
        when(snapshot.opened()).thenReturn(true);
        when(snapshot.capacity()).thenReturn(10);
        when(client.enabled()).thenReturn(true);
        var action = new EconoFormerClient.Action(20, BigDecimal.TEN, new BigDecimal("0.5"),
            2, 1, 2, new BigDecimal("12"), 2, 10);
        when(client.recommendPinned(snapshot, BigDecimal.ONE, HASH))
            .thenReturn(new EconoFormerClient.Recommendation(action,null,null));
        var config = "{\"modelSha256\":\"" + HASH + "\"}";
        var decision=decisions.decideEvaluation(manufacturer,snapshot,0,BotPolicies.VERSION,config);
        assertEquals(action,decision.mlAction());
        assertEquals(20,decision.action().getProductCount());
        assertEquals(BigDecimal.TEN,decision.action().getPrice());
        verifyNoInteractions(rules);
        when(client.recommendPinned(snapshot,BigDecimal.ONE,HASH)).thenReturn(null);
        assertThrows(IllegalStateException.class,
            () -> decisions.decideEvaluation(manufacturer,snapshot,0,BotPolicies.VERSION,config));
    }
}
