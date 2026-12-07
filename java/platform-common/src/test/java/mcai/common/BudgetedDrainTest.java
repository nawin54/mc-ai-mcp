package mcai.common;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import mcai.core.control.OpJournal;
import org.junit.jupiter.api.Test;

class BudgetedDrainTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    void appliesWithinOpBudgetAndRekicksTheRest() {
        OpJournal journal = new OpJournal();
        int total = 150;
        for (int i = 0; i < total; i++) journal.enqueue("s1", "set_block", MAPPER.createObjectNode().put("i", i));
        List<Long> applied = new ArrayList<>();
        AtomicInteger rekicks = new AtomicInteger();
        int passes = 0;
        while (journal.depth("s1") > 0 && passes < 20) {
            BudgetedDrain.drain(journal, "s1", 0, 64, 1000,
                (sid, op) -> {
                    applied.add(op.seq());
                    journal.ack(sid, op.seq(), "applied", null);
                },
                sid -> rekicks.incrementAndGet());
            passes++;
        }
        assertEquals(0, journal.depth("s1"));
        assertEquals(total, applied.size());
        assertEquals(total, applied.stream().distinct().count());
        for (int i = 0; i < total; i++) assertEquals(i + 1L, applied.get(i));
        assertTrue(rekicks.get() >= 2, "150 ops with 64/tick must re-kick");
    }

    @Test
    void pauseStopsDrainAndSkipsRekickUntilResume() {
        OpJournal journal = new OpJournal();
        for (int i = 0; i < 5; i++) journal.enqueue("s3", "set_block", MAPPER.createObjectNode().put("i", i));
        journal.pause("s3");
        List<Long> applied = new ArrayList<>();
        AtomicInteger rekicks = new AtomicInteger();
        int passes = BudgetedDrain.drain(journal, "s3", 0, 64, 1000,
            (sid, op) -> {
                applied.add(op.seq());
                journal.ack(sid, op.seq(), "applied", null);
            },
            sid -> rekicks.incrementAndGet());
        assertEquals(0, passes);
        assertEquals(0, applied.size());
        assertEquals(0, rekicks.get(), "paused drain must not re-kick");
        assertEquals(5, journal.depth("s3"));
        journal.resume("s3");
        int guard = 0;
        while (journal.depth("s3") > 0 && guard++ < 5) {
            BudgetedDrain.drain(journal, "s3", 0, 64, 1000,
                (sid, op) -> {
                    applied.add(op.seq());
                    journal.ack(sid, op.seq(), "applied", null);
                },
                sid -> { });
        }
        assertEquals(5, applied.size());
        assertEquals(0, journal.depth("s3"));
    }

    @Test
    void stopsAtDeadlineWithoutLosingOps() {
        OpJournal journal = new OpJournal();
        for (int i = 0; i < 8; i++) journal.enqueue("s2", "set_block", MAPPER.createObjectNode().put("i", i));
        List<Long> applied = new ArrayList<>();
        AtomicInteger rekicks = new AtomicInteger();
        int passes = 0;
        while (journal.depth("s2") > 0 && passes < 20) {
            BudgetedDrain.drain(journal, "s2", 0, 1000, 3,
                (sid, op) -> {
                    try {
                        Thread.sleep(2);
                    } catch (InterruptedException ignored) {
                        Thread.currentThread().interrupt();
                    }
                    applied.add(op.seq());
                    journal.ack(sid, op.seq(), "applied", null);
                },
                sid -> rekicks.incrementAndGet());
            passes++;
        }
        assertEquals(0, journal.depth("s2"));
        assertEquals(8, applied.size());
        assertTrue(rekicks.get() >= 1, "deadline should force at least one re-kick");
    }
}
