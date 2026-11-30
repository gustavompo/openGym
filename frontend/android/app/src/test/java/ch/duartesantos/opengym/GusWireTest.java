package ch.duartesantos.opengym;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * The native frame codec. The vectors are the ones {@code src/lib/wear-frames.test.js} uses — the
 * bytes the watch really put on the wire, captured in `docs/notes/08-protocol-transport.md` — so the
 * Java half is checked against the wire, not against itself.
 */
public class GusWireTest {

    /** The exact hello the watch sent to the host listener on emulator-5554. */
    private static final String WATCH_HELLO_AS_RECEIVED =
            "{\"v\":1,\"type\":\"hello\",\"role\":\"watch\",\"proto\":[1],\"sentAt\":1791676082855}";

    @Test
    public void decodesTheHelloTheWatchActuallySent() {
        GusWire.Frame frame = GusWire.parse(WATCH_HELLO_AS_RECEIVED);
        assertNotNull(frame);
        assertEquals(GusWire.TYPE_HELLO, frame.type);
        assertEquals(GusWire.ROLE_WATCH, frame.role);
        assertEquals(1, frame.proto.length);
        assertEquals(1, frame.proto[0]);
        assertEquals(1791676082855L, frame.sentAt);
    }

    @Test
    public void decodesTheCommandTheWatchSends() {
        GusWire.Frame frame = GusWire.parse(
                "{\"v\":1,\"type\":\"command\",\"id\":\"c-1-4\",\"name\":\"adjustWeight\",\"baseRev\":17,\"issuedAt\":5,\"args\":{\"deltaKg\":0.5}}");
        assertNotNull(frame);
        assertTrue(frame.isCommand());
        assertEquals("c-1-4", frame.id);
        assertEquals("adjustWeight", frame.name);
    }

    @Test
    public void aNestedArgumentObjectCannotBeMistakenForTheFramesOwnFields() {
        // The scanner must skip nested values by balance: the args object here repeats both field
        // names the decision depends on, and neither may win.
        GusWire.Frame frame = GusWire.parse(
                "{\"v\":1,\"type\":\"command\",\"id\":\"c-1-1\",\"name\":\"adjustWeight\",\"args\":{\"id\":\"nested\",\"name\":\"nested\",\"type\":\"command\"}}");
        assertNotNull(frame);
        assertEquals("c-1-1", frame.id);
        assertEquals("adjustWeight", frame.name);
        assertEquals(GusWire.TYPE_COMMAND, frame.type);
    }

    @Test
    public void decodesTheStateFrameItHasToCache() {
        GusWire.Frame frame = GusWire.parse(
                "{\"v\":1,\"type\":\"state\",\"rev\":17,\"sentAt\":1791665144842,\"workout\":null,\"rest\":{\"running\":false,\"total\":90}}");
        assertNotNull(frame);
        assertEquals(GusWire.TYPE_STATE, frame.type);
        assertEquals(17L, frame.rev);
        assertEquals(1791665144842L, frame.sentAt);
    }

    @Test
    public void decodesAckAndPingAndPong() {
        GusWire.Frame ack = GusWire.parse("{\"v\":1,\"type\":\"ack\",\"id\":\"c-1-4\",\"result\":\"applied\",\"reason\":null,\"rev\":18,\"sentAt\":6}");
        assertNotNull(ack);
        assertEquals(GusWire.ACK_APPLIED, ack.result);
        assertNull(ack.reason);
        assertEquals(18L, ack.rev);

        GusWire.Frame ping = GusWire.parse("{\"v\":1,\"type\":\"ping\",\"t\":7}");
        assertNotNull(ping);
        assertEquals(7L, ping.t);

        // A null `t` is 0, exactly as the JS decoder reads it.
        GusWire.Frame nullT = GusWire.parse("{\"v\":1,\"type\":\"ping\",\"t\":null}");
        assertNotNull(nullT);
        assertEquals(0L, nullT.t);
    }

    @Test
    public void decodingIsTotalABadFrameIsDroppedAndNothingThrows() {
        String[] bad = {
            null,
            "",
            "   ",
            "not json at all",
            "[1,2,3]",
            "\"a string\"",
            "null",
            "{",
            "{\"v\":1",
            "{\"v\":1,",
            "{\"v\":1,\"type\":\"hello\"",
            "{\"v\":2,\"type\":\"hello\",\"role\":\"watch\",\"proto\":[1]}",
            "{\"type\":\"hello\",\"role\":\"watch\",\"proto\":[1]}",
            "{\"v\":\"1\",\"type\":\"hello\",\"role\":\"watch\",\"proto\":[1]}",
            "{\"v\":1,\"type\":\"hello\",\"role\":\"fridge\",\"proto\":[1]}",
            "{\"v\":1,\"type\":\"hello\",\"role\":\"watch\",\"proto\":\"one\"}",
            "{\"v\":1,\"type\":\"hello\",\"role\":\"watch\"}",
            "{\"v\":1,\"type\":\"command\",\"id\":\"c-1-1\"}",
            "{\"v\":1,\"type\":\"command\",\"name\":\"completeSet\"}",
            "{\"v\":1,\"type\":\"ack\",\"id\":\"c-1-1\"}",
            "{\"v\":1,\"type\":\"state\",\"rev\":\"17\"}",
            "{\"v\":1,\"type\":\"state\"}",
            "{\"v\":1,\"type\":\"whatever\"}",
        };
        for (String text : bad) {
            assertNull("should not decode: " + text, GusWire.parse(text));
        }
    }

    @Test
    public void decodesAProtoListOfSeveralVersions() {
        GusWire.Frame frame = GusWire.parse("{\"v\":1,\"type\":\"hello\",\"role\":\"watch\",\"proto\":[1,2],\"sentAt\":0}");
        assertNotNull(frame);
        assertEquals(2, frame.proto.length);
        assertEquals(2, frame.proto[1]);
    }

    @Test
    public void whatItEncodesItCanReadBack() {
        GusWire.Frame hello = GusWire.parse(GusWire.encodeHello(GusWire.ROLE_PHONE, 1791676082860L, new int[] {1}));
        assertNotNull(hello);
        assertEquals(GusWire.ROLE_PHONE, hello.role);
        assertEquals(1, hello.proto[0]);

        GusWire.Frame ack = GusWire.parse(GusWire.encodeAck("c-1-4", GusWire.ACK_REJECTED, GusWire.REASON_INVALID, 18, 6));
        assertNotNull(ack);
        assertEquals("c-1-4", ack.id);
        assertEquals(GusWire.ACK_REJECTED, ack.result);
        assertEquals(GusWire.REASON_INVALID, ack.reason);

        GusWire.Frame pong = GusWire.parse(GusWire.encodePong(7));
        assertNotNull(pong);
        assertEquals(GusWire.TYPE_PONG, pong.type);
        assertEquals(7L, pong.t);
    }

    @Test
    public void anIdWithQuotesOrEscapesSurvivesTheEncoder() {
        String id = "c-\"1\"-\\4-\n";
        GusWire.Frame ack = GusWire.parse(GusWire.encodeAck(id, GusWire.ACK_REJECTED, GusWire.REASON_INVALID, 1, 2));
        assertNotNull(ack);
        assertEquals(id, ack.id);
    }

    @Test
    public void oversizedInputIsNotParsed() {
        StringBuilder big = new StringBuilder("{\"v\":1,\"type\":\"command\",\"id\":\"c\",\"name\":\"x\",\"pad\":\"");
        while (big.length() < GusWire.MAX_FRAME_CHARS + 10) big.append('a');
        big.append("\"}");
        assertNull(GusWire.parse(big.toString()));
    }
}
