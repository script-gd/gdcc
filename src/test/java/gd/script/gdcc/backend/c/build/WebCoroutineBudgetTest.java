package gd.script.gdcc.backend.c.build;

import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WebCoroutineBudgetTest {
    static long expectedAllocationBytes(WebCoroutineBudget budget) {
        // wasm32 layout: aligned mco_coro, context, storage, initial alignment slack and two guards.
        var overhead = 80 + 16 + 1024 + 16 + 2 * 16;
        return overhead + (budget.stackKiB() + (long) budget.asyncifyKiB()) * 1024;
    }

    @Test
    void defaultsResolveIndependently() {
        assertEquals(new WebCoroutineBudget(256, 16), WebCoroutineBudget.resolve(null, null));
        assertEquals(new WebCoroutineBudget(320, 16), WebCoroutineBudget.resolve(320, null));
        assertEquals(new WebCoroutineBudget(256, 24), WebCoroutineBudget.resolve(null, 24));
    }

    @Test
    void checksEachMinimumBeforeConvertingToBytes() {
        assertEquals(Set.of("-DGDCC_WEB_CORO_STACK_BYTES=32768u", "-DGDCC_WEB_CORO_ASYNCIFY_BYTES=1024u"),
                Set.copyOf(new WebCoroutineBudget(32, 1).compileFlags()));
        var stack = assertThrows(IllegalArgumentException.class, () -> new WebCoroutineBudget(31, 1));
        assertTrue(stack.getMessage().contains("gdcc/build/web_coro_stack_kib"));
        assertTrue(stack.getMessage().contains("32 KiB"));
        var buffer = assertThrows(IllegalArgumentException.class, () -> new WebCoroutineBudget(32, 0));
        assertTrue(buffer.getMessage().contains("gdcc/build/web_coro_asyncify_kib"));
        assertTrue(buffer.getMessage().contains("1 KiB"));
    }

    @Test
    void checksTheWholeAllocationWithoutWrapping() {
        assertEquals(4_194_302, WebCoroutineBudget.MAX_TOTAL_KIB);
        var largest = new WebCoroutineBudget(4_194_286, 16);
        assertTrue(expectedAllocationBytes(largest) <= 0xffff_ffffL);
        assertTrue(expectedAllocationBytes(largest) + 1024 > 0xffff_ffffL);
        assertTrue(largest.compileFlags().contains("-DGDCC_WEB_CORO_STACK_BYTES=4294948864u"));
        var error = assertThrows(IllegalArgumentException.class, () -> new WebCoroutineBudget(4_194_287, 16));
        assertTrue(error.getMessage().contains("4194302"));
        assertThrows(IllegalArgumentException.class, () -> new WebCoroutineBudget(Integer.MAX_VALUE, Integer.MAX_VALUE));
    }
}
