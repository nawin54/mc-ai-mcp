package mcai.core.control;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

class OpJournalTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    void perSessionSeqAndQueuedList() throws Exception {
        OpJournal j = new OpJournal();
        assertEquals(1, j.enqueue("s1", "fill_box", MAPPER.createObjectNode()).seq());
        assertEquals(2, j.enqueue("s1", "fill_box", MAPPER.createObjectNode()).seq());
        assertEquals(1, j.enqueue("s2", "fill_box", MAPPER.createObjectNode()).seq());
        assertEquals(2, j.queued("s1").size());
        assertEquals(1, j.depth("s2"));
    }

    @Test
    void ackChangesStateAndDepth() throws Exception {
        OpJournal j = new OpJournal();
        j.enqueue("s1", "fill_box", MAPPER.createObjectNode());
        j.ack("s1", 1, "applied", null);
        assertEquals(0, j.depth("s1"));
        assertEquals("applied", j.get("s1", 1).state());
    }

    @Test
    void rejectCarriesReason() throws Exception {
        OpJournal j = new OpJournal();
        j.enqueue("s1", "set_block", MAPPER.createObjectNode());
        j.ack("s1", 1, "rejected", "out_of_extent");
        assertEquals("rejected", j.get("s1", 1).state());
        assertEquals("out_of_extent", j.get("s1", 1).reason());
    }

    @Test
    void cancelAllKeepsHistory() throws Exception {
        OpJournal j = new OpJournal();
        j.enqueue("s1", "fill_box", MAPPER.createObjectNode());
        j.cancelAll("s1");
        assertEquals(0, j.depth("s1"));
        assertEquals(1, j.all("s1").size());
    }

    @Test
    void unknownSeqThrows() {
        OpJournal j = new OpJournal();
        assertThrows(IllegalStateException.class, () -> j.ack("s1", 99, "applied", null));
    }
}
