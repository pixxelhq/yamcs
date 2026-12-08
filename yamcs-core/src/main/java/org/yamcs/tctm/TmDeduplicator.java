package org.yamcs.tctm;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.google.common.hash.HashCode;
import com.google.common.hash.HashFunction;
import com.google.common.hash.Hashing;

/**
 * Drops TM packets already seen on the same stream within a time window.
 * <p>
 * When two ground stations receive the same satellite at once, each station link delivers a copy of every packet.
 * Only the first copy must reach the stream, so that parameters, alarms, command verifiers and the archive are
 * updated once.
 * <p>
 * Packets are identified by a 128-bit hash of their bytes. The window runs on arrival time, not generation time, so
 * stored TM with old generation times is handled the same as realtime TM.
 * <p>
 * Thread-safe: links call {@link #isDuplicate(byte[], long)} from their own threads. The first caller to record a
 * packet wins.
 */
public class TmDeduplicator {
    private static final Logger log = LoggerFactory.getLogger(TmDeduplicator.class);
    private static final HashFunction HASH = Hashing.murmur3_128();
    private static final long EVICTION_WARN_INTERVAL_MILLIS = 60_000;

    private final String streamName;
    private final long windowMillis;
    private final int maxEntries;

    // insertion order = arrival order, so expired entries are at the head
    private final LinkedHashMap<HashCode, Long> seen = new LinkedHashMap<>();
    private long duplicateCount;
    private long evictedCount;
    private long lastEvictionWarn = Long.MIN_VALUE;

    /**
     * @param streamName
     *            used in log messages
     * @param windowMillis
     *            how long after its first arrival a packet is remembered
     * @param maxEntries
     *            maximum packets remembered; the oldest are forgotten first when exceeded
     */
    public TmDeduplicator(String streamName, long windowMillis, int maxEntries) {
        if (windowMillis <= 0) {
            throw new IllegalArgumentException("windowMillis must be positive");
        }
        if (maxEntries <= 0) {
            throw new IllegalArgumentException("maxEntries must be positive");
        }
        this.streamName = streamName;
        this.windowMillis = windowMillis;
        this.maxEntries = maxEntries;
    }

    /**
     * Records the packet and returns whether a copy of it already arrived within the window.
     *
     * @param packet
     *            the packet bytes
     * @param arrivalTime
     *            the arrival (reception) time in milliseconds
     * @return true if the packet is a duplicate and must be dropped
     */
    public boolean isDuplicate(byte[] packet, long arrivalTime) {
        HashCode key = HASH.hashBytes(packet);
        synchronized (this) {
            expire(arrivalTime);
            if (seen.containsKey(key)) {
                duplicateCount++;
                return true;
            }
            seen.put(key, arrivalTime);
            if (seen.size() > maxEntries) {
                evictOldest(arrivalTime);
            }
            return false;
        }
    }

    private void expire(long now) {
        long limit = now - windowMillis;
        Iterator<Map.Entry<HashCode, Long>> it = seen.entrySet().iterator();
        while (it.hasNext()) {
            if (it.next().getValue() > limit) {
                break;
            }
            it.remove();
        }
    }

    private void evictOldest(long now) {
        Iterator<HashCode> it = seen.keySet().iterator();
        it.next();
        it.remove();
        evictedCount++;
        if (lastEvictionWarn == Long.MIN_VALUE || now - lastEvictionWarn >= EVICTION_WARN_INTERVAL_MILLIS) {
            lastEvictionWarn = now;
            log.warn("Stream {}: more than {} TM packets within the {} ms de-duplication window; "
                    + "forgetting the oldest ({} so far). Raise deduplicateMaxEntries.",
                    streamName, maxEntries, windowMillis, evictedCount);
        }
    }

    public String getStreamName() {
        return streamName;
    }

    public long getWindowMillis() {
        return windowMillis;
    }

    public int getMaxEntries() {
        return maxEntries;
    }

    /**
     * @return the number of packets currently remembered
     */
    public synchronized int size() {
        return seen.size();
    }

    /**
     * @return the number of duplicates dropped since creation
     */
    public synchronized long getDuplicateCount() {
        return duplicateCount;
    }

    /**
     * @return the number of packets forgotten before their window ended, because of the entry cap
     */
    public synchronized long getEvictedCount() {
        return evictedCount;
    }
}
