package ru.itis.diploma.game.service;
import org.junit.jupiter.api.Test;
import java.math.BigDecimal;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;
class EconomicRulesTest {
    @Test void advertisingExpires() {
        assertEquals(0,EconomicRules.activeAdvertising(2,4,5,1));
        assertEquals(5,EconomicRules.activeAdvertising(2,4,5,4));
        assertEquals(0,EconomicRules.activeAdvertising(2,4,5,5));
    }
    @Test void annualInterestAndNonnegativeCash() {
        assertEquals(0,new BigDecimal("50").compareTo(EconomicRules.interest(new BigDecimal("1000"),new BigDecimal("5"),365)));
        assertEquals(0,EconomicRules.available(new BigDecimal("-5")).signum());
    }
    @Test void allocationRespectsConstraints() {
        var offers=List.of(new EconomicRules.Offer(2,new BigDecimal("10"),4),new EconomicRules.Offer(1,new BigDecimal("5"),20));
        int[] n=EconomicRules.allocate(offers,10,new BigDecimal("70"));
        assertTrue(n[0]>=0 && n[0]<=4 && n[1]>=0 && n[1]<=20);
        assertTrue(n[0]+n[1]<=10 && n[0]*10+n[1]*5<=70);
        assertTrue(n[1]>0);
    }
}
