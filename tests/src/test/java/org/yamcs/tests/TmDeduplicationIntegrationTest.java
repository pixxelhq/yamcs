package org.yamcs.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.yamcs.TmPacket;
import org.yamcs.client.ParameterSubscription;
import org.yamcs.client.archive.ArchiveClient;
import org.yamcs.client.base.ResponseObserver;
import org.yamcs.protobuf.SubscribeParametersRequest;
import org.yamcs.protobuf.Yamcs.NamedObjectId;
import org.yamcs.protobuf.links.GetLinkRequest;
import org.yamcs.protobuf.links.LinkInfo;
import org.yamcs.protobuf.links.LinksApiClient;
import org.yamcs.protobuf.links.ResetLinkCountersRequest;
import org.yamcs.tctm.TmSink;
import org.yamcs.utils.TimeEncoding;

/**
 * TM de-duplication (R7.3.1, R7.3.3): the same packet arriving over two links on a stream with
 * {@code deduplicate: true} is processed and archived once.
 * <p>
 * Uses instance2: {@code tm_dedup_a} and {@code tm_dedup_b} write to {@code tm_dedup} (de-duplicated, 5 s window,
 * realtime processor). {@code tm_realtime} has no de-duplication.
 */
public class TmDeduplicationIntegrationTest extends AbstractIntegrationTest {

    private static final String INSTANCE = "instance2";
    private static final String PARAM = "/REFMDB/SUBSYS1/IntegerPara1_1_6";
    private static final String PKT1_1 = "/REFMDB/SUBSYS1/PKT1_1";

    private ParameterCaptor captor;
    private LinksApiClient linksApi;

    @BeforeEach
    public void prepare() throws Exception {
        linksApi = new LinksApiClient(yamcsClient.getMethodHandler());
        for (String link : List.of("tm_dedup_a", "tm_dedup_b", "tm_realtime")) {
            CompletableFuture<LinkInfo> f = new CompletableFuture<>();
            linksApi.resetLinkCounters(null, ResetLinkCountersRequest.newBuilder()
                    .setInstance(INSTANCE).setLink(link).build(), new ResponseObserver<>(f));
            f.get();
        }

        ParameterSubscription subscription = yamcsClient.createParameterSubscription();
        captor = ParameterCaptor.of(subscription);
        subscription.sendMessage(SubscribeParametersRequest.newBuilder()
                .setInstance(INSTANCE)
                .setProcessor("realtime")
                .addId(NamedObjectId.newBuilder().setName(PARAM))
                .setSendFromCache(false)
                .build());
        subscription.awaitConfirmation();
    }

    @Test
    public void sameRealtimePacketOverTwoLinksIsProcessedOnce() throws Exception {
        long gentime = TimeEncoding.parse("2026-03-01T10:00:00");
        byte[] packet = makePkt1_1(gentime);

        send(4, gentime, packet);
        send(5, gentime, packet);

        assertEquals(1, captor.expectTimely().size());
        captor.assertSilence();

        assertEquals(1, archivedPkt1_1(gentime));
        assertDuplicateCount("tm_dedup_a", 0);
        assertDuplicateCount("tm_dedup_b", 1);
    }

    /**
     * Stored TM dumped over two antennas: old generation time, same handling, since the window runs on arrival time.
     */
    @Test
    public void storedPacketWithOldGentimeIsProcessedOnce() throws Exception {
        long gentime = TimeEncoding.getWallclockTime() - 3 * 24 * 3600_000L;
        byte[] packet = makePkt1_1(gentime);

        send(5, gentime, packet);
        send(4, gentime, packet);

        assertEquals(1, captor.expectTimely().size());
        captor.assertSilence();

        assertEquals(1, archivedPkt1_1(gentime));
        assertDuplicateCount("tm_dedup_a", 1);
        assertDuplicateCount("tm_dedup_b", 0);
    }

    @Test
    public void differentPacketsBothPass() throws Exception {
        long gentime = TimeEncoding.parse("2026-03-02T10:00:00");
        send(4, gentime, makePkt1_1(gentime));
        send(5, gentime + 1000, makePkt1_1(gentime + 1000));

        assertEquals(1, captor.expectTimely().size());
        assertEquals(1, captor.expectTimely().size());
        captor.assertSilence();
        assertDuplicateCount("tm_dedup_a", 0);
        assertDuplicateCount("tm_dedup_b", 0);
    }

    /**
     * Guards the default: a stream without {@code deduplicate} processes every copy, and its links report no
     * duplicate count.
     */
    @Test
    public void streamWithoutDeduplicationProcessesEveryCopy() throws Exception {
        long gentime = TimeEncoding.parse("2026-03-03T10:00:00");
        byte[] packet = makePkt1_1(gentime);

        send(2, gentime, packet);
        send(2, gentime, packet);

        assertEquals(1, captor.expectTimely().size());
        assertEquals(1, captor.expectTimely().size());
        captor.assertSilence();

        assertFalse(getLink("tm_realtime").hasDuplicateCount());
    }

    /**
     * Builds a PKT1_1 with the given generation time; the time is inside the packet, so packets with different times
     * have different bytes.
     */
    private static byte[] makePkt1_1(long gentime) {
        var generator = new RefMdbPacketGenerator();
        List<TmPacket> captured = new ArrayList<>();
        generator.setTmSink(captured::add);
        generator.setGenerationTime(gentime);
        generator.generate_PKT1_1();
        return captured.get(0).getPacket();
    }

    /** Delivers a copy of the packet through the sink of PacketProvider link {@code num}. */
    private static void send(int num, long gentime, byte[] packet) {
        TmSink sink = PacketProvider.instance[num].mdbPacketGenerator.tmSink;
        sink.processPacket(new TmPacket(TimeEncoding.getWallclockTime(), gentime, 0, packet.clone()));
    }

    private int archivedPkt1_1(long gentime) throws Exception {
        ArchiveClient archiveClient = yamcsClient.createArchiveClient(INSTANCE);
        AtomicInteger count = new AtomicInteger();
        var start = TimeEncoding.toJavaInstant(gentime);
        archiveClient.streamPackets(p -> count.incrementAndGet(), start, start.plusMillis(1),
                ArchiveClient.StreamOptions.packets(PKT1_1)).get();
        return count.get();
    }

    private LinkInfo getLink(String link) throws Exception {
        CompletableFuture<LinkInfo> f = new CompletableFuture<>();
        linksApi.getLink(null, GetLinkRequest.newBuilder().setInstance(INSTANCE).setLink(link).build(),
                new ResponseObserver<>(f));
        return f.get();
    }

    private void assertDuplicateCount(String link, long expected) throws Exception {
        LinkInfo info = getLink(link);
        assertTrue(info.hasDuplicateCount(), link + " should report a duplicate count");
        assertEquals(expected, info.getDuplicateCount(), link);
    }
}
