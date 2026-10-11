package ru.itis.diploma.experiment.bot.policy;

import ru.itis.diploma.experiment.bot.ObservedCycle;
import ru.itis.diploma.game.dto.StrategySnapshot;

import java.util.List;
import java.util.SplittableRandom;

public record PolicyContext(StrategySnapshot snapshot, long seed, int index, String expectedModelVersion,
                            List<ObservedCycle> history) {
    /**
     * Защищает контекст от последующего изменения списка наблюдаемых циклов.
     *
     * @param snapshot доступный боту снимок игры
     * @param seed базовый seed политики
     * @param index индекс бота в игре
     * @param expectedModelVersion ожидаемая версия модели
     * @param history завершённые собственные циклы
     */
    public PolicyContext {
        history = List.copyOf(history);
    }

    /**
     * Создаёт новый генератор из стабильной комбинации seed, индекса бота и игрового дня.
     * Повторный расчёт того же хода поэтому даёт ту же последовательность и не зависит
     * от порядка вызовов политик других участников.
     *
     * @return воспроизводимый генератор для текущего решения
     */
    public SplittableRandom random() {
        return new SplittableRandom(seed ^ (index * 0x9e3779b97f4a7c15L) ^ ((long) snapshot.day() << 32));
    }
}
