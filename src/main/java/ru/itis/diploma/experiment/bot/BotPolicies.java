package ru.itis.diploma.experiment.bot;

import org.springframework.stereotype.Component;
import ru.itis.diploma.experiment.bot.policy.PolicyContext;
import ru.itis.diploma.experiment.bot.policy.PolicyRegistry;
import ru.itis.diploma.game.dto.CommonProductionParameters;
import ru.itis.diploma.game.dto.StrategyAdvice;
import ru.itis.diploma.game.dto.StrategySnapshot;
import ru.itis.diploma.game.service.StrategyCoordinator;

import java.util.List;
import java.util.Map;

/** Public facade for the bot policy registry. */
@Component
public class BotPolicies {
    public static final String[] NAMES = PolicyRegistry.selectableNames();
    public static final Map<String, String> DESCRIPTIONS = PolicyRegistry.selectableDescriptions();

    private final PolicyRegistry registry;

    /**
     * Создаёт фасад с реестром встроенных политик и адаптером рекомендательной системы.
     *
     * @param coordinator координатор получения рекомендаций правил и модели
     */
    public BotPolicies(StrategyCoordinator coordinator) {
        registry = new PolicyRegistry(coordinator);
    }

    /** usedModel denotes the proposal source; application is counted only after accepting the plan. */
    public record Decision(CommonProductionParameters action, boolean usedModel, boolean fallback,
                           List<StrategyAdvice.Card> candidates, String fallbackReason) {
        /**
         * Создаёт решение без списка кандидатов и текстовой причины fallback,
         * сохраняя переданные признаки источника решения.
         *
         * @param action нормализованный производственный план
         * @param usedModel признак фактического использования модели
         * @param fallback признак замены модельного решения правилами
         */
        public Decision(CommonProductionParameters action, boolean usedModel, boolean fallback) {
            this(action, usedModel, fallback, List.of(), null);
        }
    }

    /**
     * Вычисляет решение без истории завершённых циклов. Этот вариант сохраняет формат
     * входа старых версий политик.
     *
     * @param snapshot доступный политике снимок игры
     * @param policy имя политики
     * @param seed seed политики
     * @param index индекс бота
     * @param expectedModelVersion ожидаемая версия модели
     * @return нормализованное решение и признаки источника рекомендации
     * @throws IllegalArgumentException если политика не зарегистрирована
     */
    public Decision decide(StrategySnapshot snapshot, String policy, long seed, int index,
                           String expectedModelVersion) {
        return decide(snapshot, policy, seed, index, expectedModelVersion, List.of());
    }

    /**
     * Вычисляет решение с наблюдаемой историей завершённых собственных циклов.
     * Переданный seed вместе с индексом и днём обеспечивает повторяемость случайных политик.
     *
     * @param snapshot доступный политике снимок игры
     * @param policy имя политики
     * @param seed seed политики
     * @param index индекс бота
     * @param expectedModelVersion ожидаемая версия модели
     * @param history завершённые собственные циклы в хронологическом порядке
     * @return нормализованное решение и признаки источника рекомендации
     * @throws IllegalArgumentException если политика не зарегистрирована
     * @throws IllegalStateException если версия фактически применённой модели изменилась
     */
    public Decision decide(StrategySnapshot snapshot, String policy, long seed, int index,
                           String expectedModelVersion, List<ObservedCycle> history) {
        var decision = registry.decide(policy,
            new PolicyContext(snapshot, seed, index, expectedModelVersion, history));
        return new Decision(decision.action(), decision.usedModel(), decision.fallback(),
            decision.candidates(), decision.fallbackReason());
    }
}
