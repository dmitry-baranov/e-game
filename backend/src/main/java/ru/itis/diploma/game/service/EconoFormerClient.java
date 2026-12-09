package ru.itis.diploma.game.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import ru.itis.diploma.game.dto.StrategyAdvice;
import ru.itis.diploma.game.dto.StrategySnapshot;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

@Component
public class EconoFormerClient {
    private static final Logger log = LoggerFactory.getLogger(EconoFormerClient.class);
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(1)).build();
    private final ObjectMapper mapper;
    private final URI endpoint;

    public EconoFormerClient(ObjectMapper mapper, @Value("${strategy.econoformer.url:}") String url) {
        this.mapper = mapper;
        this.endpoint = url.isBlank() ? null : URI.create(url.strip().replaceAll("/+$", "") + "/recommend");
    }

    public boolean enabled() {
        return endpoint != null;
    }

    public Recommendation recommend(StrategySnapshot snapshot, BigDecimal maxCashRisk) {
        return recommendPinned(snapshot, maxCashRisk, null);
    }

    /** Evaluation requires the exact immutable V1 checkpoint. */
    public Recommendation recommendPinned(StrategySnapshot snapshot, BigDecimal maxCashRisk, String sha256) {
        if (!enabled()) return null;
        try {
            var request = HttpRequest.newBuilder(endpoint).timeout(Duration.ofSeconds(3))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofByteArray(mapper.writeValueAsBytes(new PolicyRequest(snapshot, maxCashRisk))))
                .build();
            var response = client.send(request, HttpResponse.BodyHandlers.ofByteArray());
            if (response.statusCode() == 200) {
                if (sha256 != null && (!sha256.equals(response.headers().firstValue("X-EconoFormer-Checkpoint-SHA256").orElse("")) ||
                    !"v1".equals(response.headers().firstValue("X-EconoFormer-Version").orElse(""))))
                    throw new IllegalStateException("Checkpoint ML_V1 не совпадает с закреплённым SHA-256");
                return mapper.readValue(response.body(), Recommendation.class);
            }
            log.debug("EconoFormer ответил HTTP {}", response.statusCode());
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        } catch (IOException ex) {
            log.debug("Рекомендация EconoFormer недоступна", ex);
        }
        return null;
    }

    private record PolicyRequest(StrategySnapshot snapshot, BigDecimal maxCashRisk) {}

    public record Recommendation(Action action, StrategyAdvice.Forecast forecast, String reason) {}

    public record Action(Integer productCount, BigDecimal price, BigDecimal quality, Integer assortment,
                         Integer advertisingIntensity, Integer advertisingDays, BigDecimal businessCreditAmount,
                         Integer horizonDays, Integer capacity) {}
}

