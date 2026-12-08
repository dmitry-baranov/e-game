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
import java.util.Arrays;
import java.util.List;

@Component
public class EconoFormerClient {
    private static final Logger log = LoggerFactory.getLogger(EconoFormerClient.class);
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(1)).build();
    private final ObjectMapper mapper;
    private final URI endpoint;

    public EconoFormerClient(ObjectMapper mapper, @Value("${strategy.econoformer.url:}") String url) {
        this.mapper = mapper;
        this.endpoint = url.isBlank() ? null : URI.create(url.strip().replaceAll("/+$", "") + "/forecast");
    }

    public List<StrategyAdvice.Forecast> forecast(StrategySnapshot snapshot, List<StrategyAdvice.Card> candidates) {
        if (endpoint == null || candidates.size() < 2) return List.of();
        var actions = candidates.stream().map(card -> Action.from(card, snapshot.opened())).toList();
        try {
            var request = HttpRequest.newBuilder(endpoint).timeout(Duration.ofSeconds(3))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofByteArray(mapper.writeValueAsBytes(new ForecastRequest(snapshot, actions))))
                .build();
            var response = client.send(request, HttpResponse.BodyHandlers.ofByteArray());
            if (response.statusCode() != 200) {
                log.debug("EconoFormer ответил HTTP {}", response.statusCode());
                return List.of();
            }
            var results = mapper.readValue(response.body(), StrategyAdvice.Forecast[].class);
            if (results == null || results.length != candidates.size() ||
                Arrays.stream(results).anyMatch(result -> result == null || !result.valid())) return List.of();
            return List.of(results);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        } catch (IOException ex) {
            log.debug("Прогноз EconoFormer недоступен", ex);
        }
        return List.of();
    }

    private record ForecastRequest(StrategySnapshot snapshot, List<Action> actions) {}

    private record Action(int productCount, BigDecimal price, BigDecimal quality, int assortment,
                          int advertisingIntensity, int advertisingDays, BigDecimal businessCreditAmount,
                          int horizonDays, int capacity) {
        static Action from(StrategyAdvice.Card card, boolean opened) {
            var credit = opened ? card.getCredit() : BigDecimal.ZERO;
            return new Action(card.getProductCount(), card.getPrice(), card.getQuality(), card.getAssortment(),
                card.getAdvertisingIntensity(), card.getAdvertisingDays(), credit, card.getCycleDays(), card.getCapacity());
        }
    }
}
