package mcai.common;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class BudgetMathTest {
    @Test
    void keepsFullBudgetWhenHealthy() {
        assertEquals(8192, BudgetMath.opsForTick(8192, 30.0));
        assertEquals(8, BudgetMath.msForTick(8, 39.9));
    }

    @Test
    void halvesBudgetAboveThreshold() {
        assertEquals(4096, BudgetMath.opsForTick(8192, 45.0));
        assertEquals(4, BudgetMath.msForTick(8, 40.1));
    }

    @Test
    void neverDropsBelowFloor() {
        assertEquals(64, BudgetMath.opsForTick(100, 50.0));
        assertEquals(1, BudgetMath.msForTick(1, 50.0));
    }
}
