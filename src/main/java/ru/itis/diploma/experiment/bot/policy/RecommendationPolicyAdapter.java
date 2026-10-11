package ru.itis.diploma.experiment.bot.policy;

import ru.itis.diploma.game.service.StrategyCoordinator;

import java.util.List;

final class RecommendationPolicyAdapter {
    private final StrategyCoordinator coordinator;

    /**
     * Создаёт адаптер, переводящий карточки рекомендательной системы в план бота.
     *
     * @param coordinator источник рекомендаций правил и модели
     */
    RecommendationPolicyAdapter(StrategyCoordinator coordinator) {
        this.coordinator = coordinator;
    }

    /**
     * Выбирает карточку правил либо модели и нормализует её как рекомендацию. Модель
     * считается использованной только при полном модельном наборе сопоставимых карточек;
     * иначе решение явно помечается как fallback на правила.
     *
     * @param context снимок и ожидаемая версия модели
     * @param policy имя рекомендательной политики
     * @return решение с карточками-кандидатами либо {@code null}, если рекомендаций нет
     * @throws IllegalArgumentException если имя не относится к рекомендательным политикам
     * @throws IllegalStateException если версия применяемой модели отличается от ожидаемой
     */
    PolicyDecision decide(PolicyContext context, String policy) {
        boolean modelPolicy = switch (policy) {
            case "RULES", "EVAL_RULES" -> false;
            case "MODEL" -> true;
            default -> throw new IllegalArgumentException("Неизвестная политика бота: " + policy);
        };
        var s = context.snapshot();
        var advice = coordinator.recommend(s, null);
        var cards = advice.getRecommendations();
        if (cards.isEmpty()) return null;
        var initialKey = "RULES".equals(policy) ? "CAUTIOUS" : "QUALITY";
        var card = modelPolicy && s.opened() ? cards.get(0) :
            cards.stream().filter(c -> (s.opened() ? "HOLD" : initialKey).equals(c.getKey()))
                .findFirst().orElse(cards.get(0));
        boolean model = modelPolicy && s.opened() && cards.size() > 1 &&
            cards.stream().allMatch(c -> "MODEL".equals(c.getSource()) && c.getLowCash() != null);
        if (model && !context.expectedModelVersion().equals(card.getModelVersion()))
            throw new IllegalStateException("Версия модели изменилась во время оценки");
        if (modelPolicy && !model)
            card = cards.stream().filter(c -> (s.opened() ? "HOLD" : initialKey).equals(c.getKey()))
                .findFirst().orElse(cards.get(0));
        var action = PlanNormalizer.normalize(s, PlanNormalizer.Profile.RECOMMENDATION,
            card.getProductCount(), card.getPrice(), card.getQuality(), card.getAssortment(),
            card.getAdvertisingIntensity(), card.getAdvertisingDays());
        boolean fallback = modelPolicy && !model;
        String reason = fallback ? (s.opened() ?
            (advice.getModelFallbackReason() == null ? "NO_COMPARABLE_CARDS" : advice.getModelFallbackReason()) :
            "STARTING_GAME") : null;
        return new PolicyDecision(action, model, fallback, List.copyOf(cards), reason);
    }
}
