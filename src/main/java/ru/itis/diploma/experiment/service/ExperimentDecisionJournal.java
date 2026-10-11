package ru.itis.diploma.experiment.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import ru.itis.diploma.experiment.bot.BotDecisions;
import ru.itis.diploma.experiment.bot.BotPolicies;
import ru.itis.diploma.experiment.model.BotDecisionLog;
import ru.itis.diploma.experiment.model.ExperimentRun;
import ru.itis.diploma.experiment.repository.BotDecisionLogRepository;
import ru.itis.diploma.game.dto.StrategySnapshot;
import ru.itis.diploma.game.model.Manufacturer;

/**
 * Преобразует предложенный ботом план в историю конкретной экспериментальной серии.
 * Бот знает только прошлый снимок и политику, а принадлежность серии, хранение
 * решений и счётчики принятой модели — ответственность оркестратора эксперимента.
 */
@Service
@RequiredArgsConstructor
public class ExperimentDecisionJournal {
    private final BotDecisionLogRepository logs;
    private final BotDecisions botDecisions;
    private final ObjectMapper mapper;

    /**
     * Определяет, следует ли отложить повторное решение после последнего пропуска:
     * в первые три дня повтор блокируется безусловно, затем сравниваются склад и баланс.
     *
     * @param run текущий экспериментальный запуск
     * @param player проверяемый производитель
     * @param view актуальный снимок стратегии
     * @return {@code true}, если повторное предложение пока следует пропустить
     */
    public boolean unchangedAfterSkip(ExperimentRun run, Manufacturer player, StrategySnapshot view) {
        var previous = logs.findFirstByRunIdAndManufacturerIdOrderByDecisionDayDescIdDesc(
            run.getId(), player.getId()).orElse(null);
        return previous != null && botDecisions.unchangedAfterSkip(previous.getOutcome(),
            previous.getDecisionDay(), previous.getSnapshotJson(), view);
    }

    /**
     * Учитывает использование модели или резервной политики после принятия решения.
     * Счётчики применённой модели увеличиваются только после ACCEPTED.
     *
     * @param run запуск, статистика которого обновляется
     * @param decision принятое решение бота
     */
    public void recordDecision(ExperimentRun run, BotPolicies.Decision decision) {
        if (decision.usedModel()) run.setModelDecisions(run.getModelDecisions() + 1);
        if (decision.fallback()) run.setModelFallbacks(run.getModelFallbacks() + 1);
    }

    /**
     * Сохраняет снимок, предложение и результат проверки в транзакции игрового дня.
     *
     * @param run текущий экспериментальный запуск
     * @param player производитель, принявший решение
     * @param snapshot снимок состояния до принятия решения
     * @param decision предложение политики вместе с диагностикой модели
     * @param outcome результат проверки предложения
     * @param modelVersion версия модели, закреплённая за серией
     * @return сохранённая запись журнала
     * @throws IllegalStateException если решение не удалось сериализовать
     */
    public BotDecisionLog logDecision(ExperimentRun run, Manufacturer player, StrategySnapshot snapshot,
                                      BotPolicies.Decision decision, String outcome, String modelVersion) {
        try {
            var log = new BotDecisionLog();
            log.setRun(run);
            log.setManufacturer(player);
            log.setDecisionDay(snapshot.day());
            log.setPolicy(player.getSelectedStrategy());
            log.setModelVersion(modelVersion);
            log.setOutcome(outcome);
            log.setUsedModel(decision.usedModel());
            log.setFallback(decision.fallback());
            log.setFallbackReason(decision.fallbackReason());
            log.setRecommendationSource(decision.usedModel() ? "MODEL" :
                decision.fallback() ? "RULES_FALLBACK" : player.getSelectedStrategy());
            log.setSnapshotJson(mapper.writeValueAsString(snapshot));
            log.setProposedActionJson(mapper.writeValueAsString(decision.action()));
            log.setCandidatesJson(mapper.writeValueAsString(decision.candidates()));
            return logs.save(log);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Не удалось сохранить решение бота", e);
        }
    }

    /**
     * Связывает принятую запись решения с созданным производственным циклом в обе стороны.
     * Связь фиксируется в текущей транзакции игрового дня.
     *
     * @param decision сохранённая запись принятого решения
     * @param cycle созданный производственный цикл
     */
    public void acceptCycle(BotDecisionLog decision, ru.itis.diploma.game.model.ProductionParameters cycle) {
        decision.setAcceptedCycle(cycle);
        cycle.setDecisionLogId(decision.getId());
    }
}
