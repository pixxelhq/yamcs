package org.yamcs.tctm;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.junit.jupiter.api.Test;

public class TmDeduplicatorTest {

    private static byte[] packet(int apid, int seq, int payload) {
        return new byte[] { (byte) (apid >> 8), (byte) apid, (byte) (0xC0 | (seq >> 8)), (byte) seq, 0, 1,
                (byte) payload };
    }

    @Test
    public void secondCopyInWindowIsDuplicate() {
        var d = new TmDeduplicator("tm", 1000, 100);
        assertFalse(d.isDuplicate(packet(1, 1, 0), 0));
        assertTrue(d.isDuplicate(packet(1, 1, 0), 500));
        assertTrue(d.isDuplicate(packet(1, 1, 0), 999));
        assertEquals(2, d.getDuplicateCount());
    }

    @Test
    public void differentPacketsPass() {
        var d = new TmDeduplicator("tm", 1000, 100);
        assertFalse(d.isDuplicate(packet(1, 1, 0), 0));
        assertFalse(d.isDuplicate(packet(1, 2, 0), 0)); // seq count differs
        assertFalse(d.isDuplicate(packet(2, 1, 0), 0)); // apid differs
        assertFalse(d.isDuplicate(packet(1, 1, 1), 0)); // payload differs (e.g. time field)
        assertEquals(0, d.getDuplicateCount());
    }

    @Test
    public void copyAfterWindowPasses() {
        var d = new TmDeduplicator("tm", 1000, 100);
        assertFalse(d.isDuplicate(packet(1, 1, 0), 0));
        assertFalse(d.isDuplicate(packet(1, 1, 0), 1000));
        assertEquals(1, d.size());
        // the window restarts from the copy that passed
        assertTrue(d.isDuplicate(packet(1, 1, 0), 1500));
    }

    @Test
    public void windowRunsFromFirstArrivalNotLastCopy() {
        var d = new TmDeduplicator("tm", 1000, 100);
        assertFalse(d.isDuplicate(packet(1, 1, 0), 0));
        assertTrue(d.isDuplicate(packet(1, 1, 0), 900));
        assertFalse(d.isDuplicate(packet(1, 1, 0), 1000));
    }

    @Test
    public void expiredEntriesAreRemoved() {
        var d = new TmDeduplicator("tm", 1000, 100);
        for (int i = 0; i < 10; i++) {
            d.isDuplicate(packet(1, i, 0), i * 100);
        }
        assertEquals(10, d.size());
        d.isDuplicate(packet(2, 0, 0), 1450); // expires arrivals at 0..400
        assertEquals(6, d.size());
    }

    @Test
    public void capEvictsOldest() {
        var d = new TmDeduplicator("tm", 60_000, 3);
        d.isDuplicate(packet(1, 1, 0), 0);
        d.isDuplicate(packet(1, 2, 0), 1);
        d.isDuplicate(packet(1, 3, 0), 2);
        d.isDuplicate(packet(1, 4, 0), 3);
        assertEquals(3, d.size());
        assertEquals(1, d.getEvictedCount());
        assertFalse(d.isDuplicate(packet(1, 1, 0), 4)); // forgotten
        assertTrue(d.isDuplicate(packet(1, 4, 0), 5)); // still remembered
    }

    @Test
    public void invalidArguments() {
        assertThrows(IllegalArgumentException.class, () -> new TmDeduplicator("tm", 0, 1));
        assertThrows(IllegalArgumentException.class, () -> new TmDeduplicator("tm", 1, 0));
    }

    @Test
    public void concurrentCopiesAdmitExactlyOne() throws Exception {
        int threads = 8;
        int packets = 2000;
        var d = new TmDeduplicator("tm", 60_000, 1_000_000);
        var barrier = new CyclicBarrier(threads);
        ExecutorService exec = Executors.newFixedThreadPool(threads);
        try {
            List<Future<Integer>> results = new ArrayList<>();
            for (int t = 0; t < threads; t++) {
                Callable<Integer> task = () -> {
                    barrier.await();
                    int admitted = 0;
                    for (int i = 0; i < packets; i++) {
                        if (!d.isDuplicate(packet(i >> 8, i, 0), i)) {
                            admitted++;
                        }
                    }
                    return admitted;
                };
                results.add(exec.submit(task));
            }
            int total = 0;
            for (var f : results) {
                total += f.get();
            }
            assertEquals(packets, total);
            assertEquals((long) packets * (threads - 1), d.getDuplicateCount());
        } finally {
            exec.shutdownNow();
        }
    }
}
