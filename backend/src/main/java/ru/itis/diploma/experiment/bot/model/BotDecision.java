package ru.itis.diploma.experiment.bot.model;

import ru.itis.diploma.game.dto.CommonProductionParameters;

/**
 * Данные предложенного ботом плана; принятие плана и его запись выполняет эксперимент.
 * @param action параметры партии, цены, качества, ассортимента и рекламы, предложенные политикой
 * @param reorderPoint при таком остатке или больше адаптивная политика ждёт; null, если она не проверяет запас
 * @param hasBudget хватает ли бюджета политики хотя бы на минимальную партию
 */
public record BotDecision(CommonProductionParameters action, Integer reorderPoint, boolean hasBudget,
                          ru.itis.diploma.game.service.EconoFormerClient.Action mlAction) {
    public BotDecision(CommonProductionParameters action, Integer reorderPoint, boolean hasBudget) {
        this(action, reorderPoint, hasBudget, null);
    }
}

