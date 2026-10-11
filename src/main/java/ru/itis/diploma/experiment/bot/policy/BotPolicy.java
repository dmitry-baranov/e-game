package ru.itis.diploma.experiment.bot.policy;

@FunctionalInterface
public interface BotPolicy {
    /**
     * Формирует решение исключительно из доступного политике контекста.
     *
     * @param context снимок, воспроизводимый источник случайности и наблюдаемая история
     * @return нормализованное решение политики
     */
    PolicyDecision decide(PolicyContext context);
}
