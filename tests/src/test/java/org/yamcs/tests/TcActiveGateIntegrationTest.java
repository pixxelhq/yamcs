package org.yamcs.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.ExecutionException;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.yamcs.client.ClientException;
import org.yamcs.client.CommandSubscription;
import org.yamcs.client.processor.ProcessorClient;
import org.yamcs.cmdhistory.CommandHistoryPublisher;
import org.yamcs.management.LinkManager;
import org.yamcs.protobuf.Commanding.CommandHistoryEntry;
import org.yamcs.protobuf.SubscribeCommandsRequest;
import org.yamcs.protobuf.links.LinkInfo;

/**
 * Active-TC gate: links configured with {@code tcActiveGate: true} send commands only while marked active.
 * <p>
 * Uses instance2: {@code datalink_tc3} and {@code datalink_tc4} are gated and share {@code tcstream3}, which carries
 * {@code FLOAT_ARG_TC}. {@code datalink_tc1} has no gate.
 * <p>
 * Tests that disable a link leave it disabled; {@link #resetLinks()} re-enables both gated links after each test.
 */
public class TcActiveGateIntegrationTest extends AbstractIntegrationTest {

    private static final String INSTANCE = "instance2";
    private static final String CMD = "/REFMDB/SUBSYS1/FLOAT_ARG_TC";
    private static final String SENT_MESSAGE = CommandHistoryPublisher.AcknowledgeSent_KEY + "_Message";

    private ProcessorClient processorClient;
    private CommandSubscription subscription;
    private MessageCaptor<CommandHistoryEntry> captor;
    private TcDataLink tc3;
    private TcDataLink tc4;
    private int seq = 100;

    @BeforeEach
    public void prepareTests() throws Exception {
        processorClient = yamcsClient.createProcessorClient(INSTANCE, "realtime");
        subscription = yamcsClient.createCommandSubscription();
        captor = MessageCaptor.of(subscription);
        subscription.sendMessage(SubscribeCommandsRequest.newBuilder()
                .setInstance(INSTANCE)
                .setProcessor("realtime")
                .build());
        subscription.awaitConfirmation();

        tc3 = TcDataLink.instance[3];
        tc4 = TcDataLink.instance[4];
        assertNotNull(tc3);
        assertNotNull(tc4);
        tc3.commands.clear();
        tc4.commands.clear();
    }

    @AfterEach
    public void resetLinks() throws Exception {
        yamcsClient.enableLink(INSTANCE, "datalink_tc3").get();
        yamcsClient.enableLink(INSTANCE, "datalink_tc4").get();
        yamcsClient.deactivateTcLink(INSTANCE, "datalink_tc3").get();
        yamcsClient.deactivateTcLink(INSTANCE, "datalink_tc4").get();
    }

    @Test
    public void testNothingActiveFailsWithReason() throws Exception {
        LinkInfo info = yamcsClient.deactivateTcLink(INSTANCE, "datalink_tc3").get();
        assertTrue(info.getTcActiveGate());
        assertFalse(info.getTcActive());

        issue();

        assertEquals(LinkManager.NO_ACTIVE_TC_LINK, awaitSentFailureMessage());
        assertEquals(0, tc3.commands.size());
        assertEquals(0, tc4.commands.size());
    }

    @Test
    public void testCommandGoesToActiveLinkOnly() throws Exception {
        LinkInfo info = yamcsClient.activateTcLink(INSTANCE, "datalink_tc4").get();
        assertTrue(info.getTcActive());

        issue();
        assertEquals(0, tc3.commands.size());
        assertEquals(1, tc4.commands.size());

        // Move TC with one call: activating tc3 deactivates tc4 (one active TC path, R7.4.1)
        yamcsClient.activateTcLink(INSTANCE, "datalink_tc3").get();
        assertFalse(linkInfo("datalink_tc4").getTcActive());
        assertTrue(linkInfo("datalink_tc3").getTcActive());

        issue();
        assertEquals(1, tc3.commands.size());
        assertEquals(1, tc4.commands.size());
    }

    @Test
    public void testOnlyOneActivePerStream() throws Exception {
        yamcsClient.activateTcLink(INSTANCE, "datalink_tc3").get();
        yamcsClient.activateTcLink(INSTANCE, "datalink_tc4").get();
        yamcsClient.activateTcLink(INSTANCE, "datalink_tc3").get();

        assertTrue(linkInfo("datalink_tc3").getTcActive());
        assertFalse(linkInfo("datalink_tc4").getTcActive());

        issue();
        assertEquals(1, tc3.commands.size());
        assertEquals(0, tc4.commands.size());
    }

    /**
     * Current link info. Enabling an enabled link changes nothing and returns its info.
     */
    private LinkInfo linkInfo(String link) throws Exception {
        return yamcsClient.enableLink(INSTANCE, link).get();
    }

    @Test
    public void testDisabledButActiveDoesNotSend() throws Exception {
        yamcsClient.activateTcLink(INSTANCE, "datalink_tc3").get();
        yamcsClient.disableLink(INSTANCE, "datalink_tc3").get();

        issue();

        // tc3 is active but disabled; tc4 is enabled but inactive
        assertEquals(LinkManager.NO_ACTIVE_TC_LINK, awaitSentFailureMessage());
        assertEquals(0, tc3.commands.size());
        assertEquals(0, tc4.commands.size());

        // with both disabled, the reason is the usual one
        yamcsClient.disableLink(INSTANCE, "datalink_tc4").get();
        issue();
        assertEquals("no link available", awaitSentFailureMessage());
    }

    @Test
    public void testLinkWithoutGateRejectsActivate() {
        ExecutionException e = assertThrows(ExecutionException.class,
                () -> yamcsClient.activateTcLink(INSTANCE, "datalink_tc1").get());
        assertTrue(e.getCause() instanceof ClientException, e.getCause().toString());
        assertTrue(e.getCause().getMessage().contains("no active-TC gate"), e.getCause().getMessage());
    }

    @Test
    public void testLinkWithoutGateHasNoActiveField() throws Exception {
        LinkInfo info = yamcsClient.enableLink(INSTANCE, "datalink_tc1").get();
        assertFalse(info.hasTcActiveGate());
        assertFalse(info.hasTcActive());
    }

    private void issue() throws Exception {
        processorClient.prepareCommand(CMD)
                .withArgument("float_arg", -15)
                .withArgument("double_arg", 0)
                .withOrigin("IntegrationTest")
                .withSequenceNumber(seq++)
                .issue()
                .get();
    }

    /**
     * Reads command history updates until the Sent ack message arrives and returns it.
     */
    private String awaitSentFailureMessage() throws Exception {
        for (int i = 0; i < 20; i++) {
            CommandHistoryEntry entry = captor.expectTimely();
            for (var attr : entry.getAttrList()) {
                if (SENT_MESSAGE.equals(attr.getName())) {
                    return attr.getValue().getStringValue();
                }
            }
        }
        throw new AssertionError("no " + SENT_MESSAGE + " in command history");
    }
}
