package ru.itis.diploma.experiment.service;

import ru.itis.diploma.experiment.bot.BotPolicies;
import ru.itis.diploma.experiment.config.ExperimentConfig;

import ru.itis.diploma.experiment.model.ExperimentRun;
import ru.itis.diploma.experiment.model.ExperimentSeries;
import ru.itis.diploma.experiment.repository.ExperimentRunRepository;
import ru.itis.diploma.experiment.repository.ExperimentSeriesRepository;
import ru.itis.diploma.experiment.repository.ExperimentPairRepository;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import jakarta.annotation.PreDestroy;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Жизненный цикл серии: создаёт настройки, выдаёт свободные слоты играм и позволяет
 * приостановить/возобновить/остановить серию. Глобальный семафор ограничивает число
 * одновременно выполняемых игр десятью; собственный parallel каждой серии
 * проверяется в Engine.claim под блокировкой строки серии. Один поток = одна игра;
 * отдельные боты внутри игрового дня не запускаются параллельно.
 */
@Service @Slf4j @RequiredArgsConstructor
public class ExperimentManager {
    private final ExperimentSeriesRepository series;
    private final ExperimentRunRepository runs;
    private final ExperimentPairRepository pairs;
    private final ExperimentEngine engine;
    private final TransactionTemplate transactions;
    private final ObjectMapper mapper;
    @Value("${experiment.enabled:false}") private boolean enabled;
    @Value("${experiment.virtual-threads:true}") private boolean virtualThreads;
    private final ScheduledExecutorService dispatcher = Executors.newSingleThreadScheduledExecutor();
    // Keep the global number of games bounded even when workers use virtual threads.
    private final java.util.concurrent.Semaphore gameSlots = new java.util.concurrent.Semaphore(10);
    private java.util.concurrent.ExecutorService workers;
    private int nextSeriesOffset;

    /**
     * Сообщает, доступен ли экспериментальный режим в текущей конфигурации приложения.
     *
     * @return {@code true}, если операции с экспериментами разрешены
     */
    public boolean enabled() {
        return enabled;
    }

    /**
     * После готовности приложения восстанавливает прерванные запуски и запускает диспетчер.
     * При отключённом экспериментальном режиме не создаёт рабочие потоки.
     */
    @EventListener(ApplicationReadyEvent.class)
    public void start() {
        if (!enabled) {
            return;
        }
        // Виртуальные потоки включаются только для независимых игр эксперимента.
        if (virtualThreads) {
            workers = Executors.newVirtualThreadPerTaskExecutor();
        } else {
            workers = Executors.newFixedThreadPool(10);
        }
        recover();
        dispatcher.scheduleWithFixedDelay(this::dispatchSafe, 0, 1, TimeUnit.SECONDS);
    }

    /**
     * После рестарта атомарно возвращает RUNNING-запуски в очередь; игра и завершённые
     * дни не пересоздаются. Поддерживается ровно один экземпляр экспериментального приложения.
     */
    public void recover() {
        // Поддерживается ровно один экземпляр экспериментального приложения.
        transactions.executeWithoutResult(tx -> runs.requeueRunning());
    }

    /**
     * Останавливает диспетчер и рабочие потоки при завершении приложения.
     * Уже прерванные RUNNING-запуски будут восстановлены следующим вызовом {@link #recover()}.
     */
    @PreDestroy
    public void shutdown() {
        dispatcher.shutdownNow();
        if (workers != null) {
            workers.shutdownNow();
        }
    }

    /**
     * Создаёт серию, сохраняя исходную конфигурацию и версии генератора и политик.
     *
     * @param config конфигурация новой экспериментальной серии
     * @return сохранённая серия
     * @throws IllegalArgumentException если конфигурация некорректна или не сериализуется
     */
    public ExperimentSeries create(ExperimentConfig config) {
        requireEnabled();
        config.validateNewSeries();
        var group = new ExperimentSeries();
        group.setMode(config.getMode());
        group.setTarget(config.getTarget());
        group.setGeneratorVersion(ExperimentScenarios.VERSION);
        group.setPolicyVersion(BotPolicies.VERSION);
        group.setEngineVersion(ru.itis.diploma.game.service.EconomicRules.VERSION);
        group.setSourceCommit(System.getenv("EGAME_SOURCE_COMMIT"));
        try {
            String configJson = mapper.writeValueAsString(config);
            group.setConfigJson(configJson);
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("Ошибка конфигурации", e);
        }
        return series.save(group);
    }

    /**
     * Возвращает все экспериментальные серии от новых к старым.
     *
     * @return список серий в порядке убывания идентификатора
     */
    public List<ExperimentSeries> list() {
        requireEnabled();
        return series.findAllByOrderByIdDesc();
    }

    /**
     * Возвращает запуски указанной серии от новых к старым.
     *
     * @param id идентификатор серии
     * @return список запусков серии
     */
    public List<ExperimentRun> runs(Long id) {
        requireEnabled();
        return runs.findBySeriesIdOrderByNumberDesc(id);
    }

    /**
     * Находит экспериментальную серию по идентификатору.
     *
     * @param id идентификатор серии
     * @return найденная серия
     * @throws java.util.NoSuchElementException если серия не существует
     */
    public ExperimentSeries get(Long id) {
        requireEnabled();
        return series.findById(id).orElseThrow();
    }

    /**
     * Изменяет состояние серии под блокировкой; уже начатый игровой день завершается атомарно.
     * При остановке инвалидирует ожидающие пары и отменяет запуски в очереди.
     *
     * @param id идентификатор серии
     * @param operation операция {@code pause}, {@code resume} или {@code stop}
     * @throws IllegalArgumentException если передана неизвестная операция
     */
    @Transactional
    public void change(Long id, String operation) {
        requireEnabled();
        var group = series.lockById(id).orElseThrow();
        switch (operation) {
            case "pause":
                if ("RUNNING".equals(group.getStatus())) {
                    group.setStatus("PAUSED");
                }
                break;
            case "resume":
                if (!ru.itis.diploma.game.service.EconomicRules.VERSION.equals(group.getEngineVersion()))
                    throw new IllegalArgumentException("Серия создана старой версией экономики; используйте старую сборку или новую серию");
                if ("PAUSED".equals(group.getStatus())) {
                    group.setStatus("RUNNING");
                }
                break;
            case "stop":
                if ("RUNNING".equals(group.getStatus()) || "PAUSED".equals(group.getStatus())) {
                    group.setStatus("STOPPED");
                }
                for (var pair : pairs.lockWithQueuedRun(id)) {
                    List<ExperimentRun> pairRuns = runs.findByPairId(pair.getId());
                    pair.invalidate(pairRuns);
                }
                runs.cancelQueuedBySeriesId(id);
                break;
            default: throw new IllegalArgumentException("Неизвестная операция");
        }
    }

    /**
     * Запрещает обращение к экспериментальному API, когда режим отключён конфигурацией.
     *
     * @throws org.springframework.web.server.ResponseStatusException если экспериментальный режим отключён
     */
    private void requireEnabled() {
        if (!enabled) {
            throw new org.springframework.web.server.ResponseStatusException(
                org.springframework.http.HttpStatus.NOT_FOUND, "Экспериментальный режим недоступен");
        }
    }

    /**
     * Распределяет свободные глобальные слоты между активными сериями по кругу.
     * Ошибки планирования журналируются и не завершают периодическую задачу диспетчера.
     */
    private void dispatchSafe() {
        try {
            // Между активными сериями чередуем стартовую позицию. Слот берётся
            // до claim и освобождается после игры даже при ошибке или паузе.
            List<ExperimentSeries> active = series.findByStatusOrderByIdDesc("RUNNING");
            if (active.isEmpty()) {
                return;
            }
            int start = Math.floorMod(nextSeriesOffset++, active.size());
            boolean claimed;
            do {
                claimed = false;
                for (int i = 0; i < active.size(); i++) {
                    if (!gameSlots.tryAcquire()) {
                        return;
                    }
                    int seriesIndex = (start + i) % active.size();
                    ExperimentSeries group = active.get(seriesIndex);
                    if (startGame(group)) {
                        claimed = true;
                    }
                }
            } while (claimed);
        } catch (Exception e) {
            log.error("Ошибка планировщика экспериментов", e);
        }
    }

    /**
     * Выдаёт запуск серии занявшему слот рабочему потоку; если работа не получена,
     * слот освобождается непосредственно в этом методе.
     *
     * @param group активная экспериментальная серия
     * @return {@code true}, если запуск передан рабочему потоку
     */
    private boolean startGame(ExperimentSeries group) {
        try {
            ExperimentConfig config = mapper.readValue(group.getConfigJson(), ExperimentConfig.class);
            Long runId = engine.claim(group.getId(), config);
            if (runId == null) {
                gameSlots.release();
                return false;
            }
            try {
                workers.submit(() -> {
                    try {
                        execute(runId);
                    } finally {
                        gameSlots.release();
                    }
                });
            } catch (java.util.concurrent.RejectedExecutionException e) {
                fail(runId, e); // Выданная игра не должна оставаться RUNNING без потока.
                throw e;
            }
            return true;
        } catch (Exception e) {
            gameSlots.release();
            log.error("Ошибка запуска игры серии {}", group.getId(), e);
            return false;
        }
    }

    /**
     * Последовательно проводит дни одной игры, каждый в собственной транзакции,
     * и при сбое переводит запуск в повтор или ошибку.
     *
     * @param id идентификатор исполняемого запуска
     */
    private void execute(Long id) {
        // Каждый вызов advance открывает СВОЮ транзакцию дня; ошибки не оставляют
        // половину обработанных продаж и учитываются через fail/повтор в очереди.
        List<Long> dayTimes = new ArrayList<>();
        long started = System.nanoTime();
        try {
            while (!Thread.currentThread().isInterrupted()) {
                long dayStarted = System.nanoTime();
                if (!engine.advance(id)) {
                    break;
                }
                dayTimes.add(System.nanoTime() - dayStarted);
            }
            if (!dayTimes.isEmpty()) {
                dayTimes.sort(Long::compareTo);
                int medianIndex = (dayTimes.size() - 1) / 2;
                int percentileIndex = (int) Math.ceil(dayTimes.size() * 0.95) - 1;
                long medianMs = TimeUnit.NANOSECONDS.toMillis(dayTimes.get(medianIndex));
                long percentileMs = TimeUnit.NANOSECONDS.toMillis(dayTimes.get(percentileIndex));
                long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
                log.info("Игра эксперимента {}: {} дней, p50={} мс, p95={} мс, участок={} мс",
                    id, dayTimes.size(), medianMs, percentileMs, elapsedMs);
            }
        } catch (Exception e) {
            log.error("Игра эксперимента {} остановлена", id, e);
            fail(id, e);
        }
    }

    /**
     * Атомарно учитывает ошибку запуска: первая ошибка возвращает игру в очередь,
     * повторная переводит её в ERROR и инвалидирует оценочную пару.
     *
     * @param id идентификатор ошибочного запуска
     * @param e исключение, описывающее причину сбоя
     */
    public void fail(Long id, Exception e) {
        // Первая ошибка даёт повтор существующей игры с сохранённого дня;
        // повторная завершает её ERROR и помечает ожидающего партнёра непригодным.
        transactions.executeWithoutResult(tx -> {
            var run = runs.findById(id).orElseThrow();
            run.setAttempts(run.getAttempts() + 1);
            boolean retry = run.getAttempts() < 2 && "RUNNING".equals(run.getSeries().getStatus());
            run.setStatus(retry ? "QUEUED" : "ERROR");
            if (!retry) {
                invalidatePair(run);
            }
            String error = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            int length = Math.min(1000, error.length());
            run.setError(error.substring(0, length));
        });
    }

    /**
     * Инвалидирует оценочную пару ошибочного запуска; для запуска без пары ничего не делает.
     * Метод вызывается внутри транзакции обработки ошибки.
     *
     * @param run ошибочный экспериментальный запуск
     */
    private void invalidatePair(ExperimentRun run) {
        if (run.getPair() == null) {
            return;
        }
        var pair = pairs.lockById(run.getPair().getId()).orElseThrow();
        List<ExperimentRun> pairRuns = runs.findByPairId(pair.getId());
        pair.invalidate(pairRuns);
    }
}
