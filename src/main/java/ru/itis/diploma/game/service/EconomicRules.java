package ru.itis.diploma.game.service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;

public final class EconomicRules {
    public static final String VERSION = "economy-v2";
    private EconomicRules() {}

    public static BigDecimal interest(BigDecimal debt, BigDecimal annualRate, int days) {
        return debt.max(BigDecimal.ZERO).multiply(annualRate)
            .multiply(BigDecimal.valueOf(Math.max(0, days)))
            .divide(BigDecimal.valueOf(36500), 2, RoundingMode.UP);
    }

    public static BigDecimal available(BigDecimal balance) {
        return balance.max(BigDecimal.ZERO);
    }

    public static int activeAdvertising(Integer start, Integer end, Integer intensity, int day) {
        return start != null && end != null && intensity != null && start <= day && day <= end ? intensity : 0;
    }

    public static double attractiveness(BigDecimal quality, BigDecimal qualityWeight, int intensity,
            BigDecimal adWeight, int assortment, int count, BigDecimal assortmentWeight,
            double habit, BigDecimal habitWeight, BigDecimal price) {
        return (quality.doubleValue()*qualityWeight.doubleValue()
            + intensity/7.0*adWeight.doubleValue()
            + (double)assortment/count*assortmentWeight.doubleValue()
            + habit*habitWeight.doubleValue()) / price.doubleValue();
    }

    /**
     * Deterministic weighted allocation, in rounds. Shares use the remaining budget
     * and demand, constrained by stock and price. If all rounded shares are zero,
     * allocate one unit to the highest-weight affordable seller (stable input order).
     * No random sampling or unbounded per-unit allocation under ordinary conditions.
     */
    public record Offer(double weight, BigDecimal price, int stock) {}
    public static int[] allocate(List<Offer> offers, int demand, BigDecimal budget) {
        int[] result = new int[offers.size()];
        int remaining = Math.max(0, demand);
        BigDecimal cash = available(budget);
        while (remaining > 0 && cash.signum() > 0) {
            double total = 0;
            int eligible = 0, best = -1;
            for (int i=0;i<offers.size();i++) {
                var o=offers.get(i);
                if (o.stock()<=result[i] || o.price().compareTo(cash)>0) continue;
                total+=Math.max(0,o.weight()); eligible++;
                if (best<0 || o.weight()>offers.get(best).weight()) best=i;
            }
            if (eligible==0) break;
            int roundDemand=remaining;
            BigDecimal roundCash=cash;
            for (int i=0;i<offers.size() && remaining>0;i++) {
                var o=offers.get(i);
                if (o.stock()<=result[i] || o.price().compareTo(roundCash)>0) continue;
                double share=total>0 ? Math.max(0,o.weight())/total : 1.0/eligible;
                int affordable=cash.divideToIntegralValue(o.price()).min(BigDecimal.valueOf(remaining)).intValue();
                int budgetShare=roundCash.multiply(BigDecimal.valueOf(share))
                    .divideToIntegralValue(o.price()).min(BigDecimal.valueOf(remaining)).intValue();
                int n=Math.min(Math.min(o.stock()-result[i],affordable),
                    Math.min(budgetShare,(int)Math.floor(roundDemand*share)));
                if(n<=0) continue;
                result[i]+=n; remaining-=n; cash=cash.subtract(o.price().multiply(BigDecimal.valueOf(n)));
            }
            if(remaining==roundDemand) {
                // At least one affordable unit exists. Resolve rounding by highest weight.
                var o=offers.get(best); result[best]++; remaining--; cash=cash.subtract(o.price());
            }
        }
        return result;
    }
}
