package ru.itis.diploma.experiment.bot.policy;

final class AdvertisingPolicies extends ThematicPolicy {
    /**
     * Выбирает рекламный импульс по номеру завершённого цикла либо прекращает расходы
     * после слабого полного рекламного цикла.
     *
     * @param policy имя рекламной политики
     * @param plan изменяемый черновик плана
     * @throws IllegalArgumentException если имя не поддерживается этим семейством
     */
    @Override
    void apply(String policy, Plan plan) {
        switch (policy) {
            case "ADS_PULSE" -> {
                plan.ads = plan.cycleNumber % 2 == 0 && (!plan.snapshot.opened() || plan.balance.signum() > 0) ? 2 : 0;
                plan.adDays = plan.ads == 0 ? 0 : 1;
            }
            case "ADS_STOP_LOSS" -> {
                plan.ads = plan.last != null && plan.last.advertising() > 0 &&
                    plan.last.sold() < plan.last.days() * 2 ? 0 : 2;
                plan.adDays = plan.ads == 0 ? 0 : 1;
            }
            default -> throw unknown(policy);
        }
    }
}
