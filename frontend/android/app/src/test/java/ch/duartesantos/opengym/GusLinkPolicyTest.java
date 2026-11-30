package ch.duartesantos.opengym;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;

import org.junit.Test;

/**
 * The native-side decision, and the refusal it sends when it cannot act.
 *
 * <p>The load-bearing case is the pair at the top: a {@code hello} is answered with no JS at all,
 * a {@code command} is refused with no JS at all. Answering a command natively is not an option
 * (the store actions that keep the watch and the phone UI identical live in JS), and applying it
 * optimistically is worse than refusing it. The refusal has to be {@code busy}, which is the one
 * reason the watch retries.
 */
public class GusLinkPolicyTest {

    private static final String HELLO = "{\"v\":1,\"type\":\"hello\",\"role\":\"watch\",\"proto\":[1],\"sentAt\":1791676082855}";
    private static final String COMMAND =
            "{\"v\":1,\"type\":\"command\",\"id\":\"c-1791665134901-4\",\"name\":\"completeSet\",\"baseRev\":17,\"issuedAt\":5,\"args\":{}}";
    private static final String PING = "{\"v\":1,\"type\":\"ping\",\"t\":7}";

    @Test
    public void aHelloIsServedFromNativeCodeWhetherOrNotJsIsAlive() {
        for (boolean js : new boolean[] {false, true}) {
            assertEquals(
                    "JS attached=" + js,
                    GusLinkPolicy.Action.SERVE_HELLO_AND_STATE,
                    GusLinkPolicy.decide(GusWire.parse(HELLO), js));
        }
    }

    @Test
    public void aCommandWithNoJsIsRefusedNotFaked() {
        assertEquals(GusLinkPolicy.Action.REJECT_COMMAND, GusLinkPolicy.decide(GusWire.parse(COMMAND), false));
    }

    @Test
    public void aCommandWithJsIsHandedToJs() {
        assertEquals(GusLinkPolicy.Action.HAND_TO_JS, GusLinkPolicy.decide(GusWire.parse(COMMAND), true));
    }

    @Test
    public void aPingIsAnsweredNativelyTooSoAProbeWorksWhileFrozen() {
        assertEquals(GusLinkPolicy.Action.PONG, GusLinkPolicy.decide(GusWire.parse(PING), false));
        assertEquals(GusLinkPolicy.Action.PONG, GusLinkPolicy.decide(GusWire.parse(PING), true));
    }

    @Test
    public void anythingElseIsIgnoredIncludingOurOwnFramesComingBack() {
        String[] ignored = {
            "{\"v\":1,\"type\":\"ack\",\"id\":\"c-1-1\",\"result\":\"applied\",\"rev\":18,\"sentAt\":6}",
            "{\"v\":1,\"type\":\"pong\",\"t\":7}",
            "{\"v\":1,\"type\":\"state\",\"rev\":17,\"sentAt\":5,\"workout\":null,\"rest\":{\"running\":false,\"total\":90}}",
            "{\"v\":1,\"type\":\"whatever\"}",
            "not json",
        };
        for (String text : ignored) {
            assertEquals("ignored: " + text, GusLinkPolicy.Action.IGNORE, GusLinkPolicy.decide(GusWire.parse(text), true));
        }
        assertEquals(GusLinkPolicy.Action.IGNORE, GusLinkPolicy.decide(null, true));
    }

    @Test
    public void theRefusalIsTheProtocolsOwnRejectedOutcomeUnderTheSameId() {
        GusWire.Frame command = GusWire.parse(COMMAND);
        GusWire.Frame ack = GusWire.parse(GusLinkPolicy.jsUnavailableAck(command, 17, 1791665134950L));
        assertNotNull(ack);
        assertEquals(GusWire.TYPE_ACK, ack.type);
        assertEquals("the id the watch issued it under, so its retry is idempotent", "c-1791665134901-4", ack.id);
        assertEquals(GusWire.ACK_REJECTED, ack.result);
        // `busy`, not `invalid` — see theRetryableReasonIsTheOnlyHonestOne. This assertion originally
        // said REASON_INVALID, which encoded a design that contradicts the fixed contract.
        assertEquals(GusWire.REASON_BUSY, ack.reason);
        assertEquals(17L, ack.rev);
        assertEquals(1791665134950L, ack.sentAt);
    }

    /**
     * The refusal has to be one the watch actually retries. `docs/protocol.md` §3.2 and §5.5: only
     * `busy` (and an unrecognised reason) is retryable; `stale`, `noWorkout` and `invalid` are
     * terminal on the watch (`TERMINAL_REFUSAL_REASONS` in the watch's `TransportWorkoutRepository`),
     * and `12-datalayer-decisions.md` §4 requires the refusal to be the kind the watch retries under
     * the same id. Sending `invalid` there would drop the user's tap for good.
     */
    @Test
    public void theRetryableReasonIsTheOnlyHonestOne() {
        String[] terminalOnTheWatch = {GusWire.REASON_STALE, GusWire.REASON_NO_WORKOUT, GusWire.REASON_INVALID};
        GusWire.Frame ack = GusWire.parse(GusLinkPolicy.jsUnavailableAck(GusWire.parse(COMMAND), 17, 1));
        assertNotNull(ack);
        assertEquals(GusWire.REASON_BUSY, ack.reason);
        for (String terminal : terminalOnTheWatch) {
            assertNotEquals("a " + terminal + " refusal would end the watch's retries", terminal, ack.reason);
        }
    }

    @Test
    public void theRefusalIsDeterministicSoBothTheImmediateAndTheTimedOutPathSendsOneShape() {
        GusWire.Frame command = GusWire.parse(COMMAND);
        assertEquals(
                GusLinkPolicy.jsUnavailableAck(command, 17, 1000),
                GusLinkPolicy.jsUnavailableAck(GusWire.parse(COMMAND), 17, 1000));
    }

    @Test
    public void anEmptyCacheStillProducesARevTheWatchCanUse() {
        GusWire.Frame ack = GusWire.parse(GusLinkPolicy.jsUnavailableAck(GusWire.parse(COMMAND), -1, 5));
        assertNotNull(ack);
        assertEquals(0L, ack.rev);
    }
}
