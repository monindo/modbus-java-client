package com.monindo.protocol.modbus.client;

import static com.monindo.protocol.modbus.client.TestSupport.failure;
import static com.monindo.protocol.modbus.client.TestSupport.get;
import static org.assertj.core.api.Assertions.assertThat;

import com.monindo.protocol.modbus.DecodeException;
import com.monindo.protocol.modbus.Delivery;
import com.monindo.protocol.modbus.ModbusConnectionException;
import com.monindo.protocol.modbus.ModbusException;
import com.monindo.protocol.modbus.ModbusExceptionResponse;
import com.monindo.protocol.modbus.ModbusOverloadException;
import com.monindo.protocol.modbus.ModbusProtocolException;
import com.monindo.protocol.modbus.ModbusTimeoutException;
import com.monindo.protocol.modbus.Received;
import com.monindo.protocol.modbus.UnitId;
import com.monindo.protocol.modbus.codec.Mbap;
import com.monindo.protocol.modbus.codec.ModbusRequest;
import java.net.ServerSocket;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/** Each failure of a write says if the device can have got it. The server counts what it received. */
@Timeout(60)
@Tag("security")
class DeliveryTest {

    private static final UnitId UNIT = new UnitId(1);

    private static ModbusClient.Builder tcp(ScriptedServer server) {
        return ModbusClient.tcp("127.0.0.1", server.port()).requestTimeout(Duration.ofSeconds(10));
    }

    private static CompletionStage<Void> write(ModbusClient client) {
        return client.writeSingleRegister(UNIT, 3, 100);
    }

    private static void check(CompletionStage<?> stage, Class<? extends ModbusException> type, Delivery delivery) {
        assertThat(failure(stage)).isInstanceOf(type).satisfies(e -> assertThat(e.delivery()).isEqualTo(delivery));
    }

    @Test
    void beforeTheConnection() throws Exception {
        int free;
        try (ServerSocket socket = new ServerSocket(0)) {
            free = socket.getLocalPort();
        }
        try (ModbusClient client = ModbusClient.tcp("127.0.0.1", free).build()) {
            check(write(client), ModbusConnectionException.class, Delivery.NOT_SENT);
            check(client.connect(), ModbusConnectionException.class, Delivery.NOT_SENT);
            check(write(client), ModbusConnectionException.class, Delivery.NOT_SENT);
        }
    }

    @Test
    void inTheQueue() throws Exception {
        try (ScriptedServer server = new ScriptedServer();
                ModbusClient client = tcp(server).maxPendingRequests(2).requestTimeout(Duration.ofMillis(900))
                        .build()) {
            get(client.connect());
            var first = write(client);
            // It ends well before the first one, which would make room for it.
            var second = client.submit(new Pending<>(UNIT, new ModbusRequest.WriteSingleRegister(3, 100), r -> null,
                    new Limits(Duration.ofMillis(200), null, 0, Set.of(), false, RegisterWrites.BOTH), null, null));
            check(write(client), ModbusOverloadException.class, Delivery.NOT_SENT);
            check(second, ModbusTimeoutException.class, Delivery.NOT_SENT);
            check(first, ModbusTimeoutException.class, Delivery.UNKNOWN);
            server.next();
            assertThat(server.silent()).isTrue();
        }
    }

    @Test
    void closeOfTheClient() throws Exception {
        try (ScriptedServer server = new ScriptedServer()) {
            ModbusClient client = tcp(server).build();
            get(client.connect());
            var sent = write(client);
            server.next();
            var waiting = write(client);
            client.close();
            check(sent, ModbusConnectionException.class, Delivery.UNKNOWN);
            check(waiting, ModbusConnectionException.class, Delivery.NOT_SENT);
            check(write(client), ModbusConnectionException.class, Delivery.NOT_SENT);
            assertThat(server.silent()).isTrue();
        }
    }

    @Test
    void aLostConnection() throws Exception {
        try (ScriptedServer server = new ScriptedServer(); ModbusClient client = tcp(server).autoReconnect(false)
                .build()) {
            get(client.connect());
            var sent = write(client);
            server.next().hangUp();
            check(sent, ModbusConnectionException.class, Delivery.UNKNOWN);
            check(write(client), ModbusConnectionException.class, Delivery.NOT_SENT);
        }
    }

    /** A read that was sent, then failed to go again, can have reached the device. */
    @Test
    void anEarlierAttemptCounts() throws Exception {
        ScriptedServer server = new ScriptedServer();
        try (ModbusClient client = tcp(server).readRetries(1).build()) {
            get(client.connect());
            var read = client.readHoldingRegisters(UNIT, 0, 1);
            server.next();
            server.close();
            check(read, ModbusConnectionException.class, Delivery.UNKNOWN);
        }
    }

    @Test
    void anAnswer() throws Exception {
        try (ScriptedServer server = new ScriptedServer(); ModbusClient client = tcp(server).build()) {
            get(client.connect());
            var refused = write(client);
            server.next().reply("8602");
            check(refused, ModbusExceptionResponse.class, Delivery.ANSWERED);
            var wrong = write(client);
            server.next().reply("0600040064");
            check(wrong, ModbusProtocolException.class, Delivery.ANSWERED);
            var cut = write(client);
            server.next().reply("0600");
            check(cut, DecodeException.class, Delivery.ANSWERED);
        }
    }

    /**
     * The time limit of a request ends at the moment of its send, many times: the failure promises "not sent" only for
     * the requests that the server did not get.
     */
    @Test
    void theTimeLimitAndTheSendNeverContradictEachOther() throws Exception {
        int rounds = 400;
        List<CompletionStage<Void>> writes = new ArrayList<>();
        try (ScriptedServer server = new ScriptedServer();
                ModbusClient client = tcp(server).requestTimeout(Duration.ofMillis(1)).maxPendingRequests(1000)
                        .maxInFlight(16).reconnectDelay(Duration.ZERO).build()) {
            get(client.connect());
            for (int i = 0; i < rounds; i++) {
                writes.add(client.writeSingleRegister(UNIT, i, 1));
                // First a burst, where most requests end in the queue; then a rhythm close to the time limit.
                if (i >= rounds / 2 && i % 8 == 0) {
                    Thread.sleep(0, 300_000);
                }
            }
            java.util.Set<Integer> notSent = new java.util.HashSet<>();
            for (int i = 0; i < rounds; i++) {
                if (failure(writes.get(i)).delivery() == Delivery.NOT_SENT) {
                    notSent.add(i);
                }
            }
            int received = 0;
            for (ScriptedServer.Received r = server.poll(); r != null; r = server.poll()) {
                received++;
                // Function 06, then the address: the number of the write.
                assertThat(notSent).doesNotContain(Integer.parseInt(r.pdu().substring(2, 6), 16));
            }
            assertThat(received).isPositive();
            assertThat(notSent).isNotEmpty();
        }
    }

    private static void accepts(CompletionStage<?> stage, ClientTolerance tolerance) {
        ModbusException failure = failure(stage);
        assertThat(ClientTolerance.accepting(failure)).contains(tolerance);
        assertThat(ClientTolerance.accepting(new CompletionException(new ExecutionException(failure))))
                .contains(tolerance);
    }

    @Test
    void theToleranceThatAcceptsAFaultIsTyped() throws Exception {
        try (ScriptedServer server = new ScriptedServer(); ModbusClient client = tcp(server)
                .responseTimeout(Duration.ofMillis(400)).build()) {
            get(client.connect());
            var echo = write(client);
            server.next().reply("0600030065");
            accepts(echo, ClientTolerance.WRITE_ECHO_MISMATCH);
            var extra = client.readHoldingRegisters(UNIT, 0, 1);
            server.next().reply("030400070008");
            accepts(extra, ClientTolerance.EXTRA_DATA);
            var trailing = client.readHoldingRegisters(UNIT, 0, 1);
            server.next().reply("030200070000");
            accepts(trailing, ClientTolerance.TRAILING_BYTES);
            var unit = client.readHoldingRegisters(UNIT, 0, 1);
            ScriptedServer.Received request = server.next();
            request.send(Mbap.encode(request.id(), new UnitId(9), HexFormat.of().parseHex("03020007")));
            accepts(unit, ClientTolerance.UNIT_ID_MISMATCH);
            var protocol = client.readHoldingRegisters(UNIT, 0, 1);
            request = server.next();
            byte[] bytes = Mbap.encode(request.id(), UNIT, HexFormat.of().parseHex("03020007"));
            bytes[3] = 1;
            request.send(bytes);
            assertThat(((ModbusTimeoutException) failure(protocol)).received())
                    .containsExactly(Received.WRONG_PROTOCOL_ID);
            accepts(protocol, ClientTolerance.PROTOCOL_ID);

            var refused = client.readHoldingRegisters(UNIT, 0, 1);
            server.next().reply("8302");
            assertThat(ClientTolerance.accepting(failure(refused))).isEmpty();
            assertThat(ClientTolerance.accepting(new IllegalStateException())).isEmpty();
            assertThat(ClientTolerance.accepting(null)).isEmpty();
        }
    }

    /** The tolerance of one unit does not apply to another one. */
    @Test
    void aToleranceCanBelongToOneUnit() throws Exception {
        try (ScriptedServer server = new ScriptedServer(); ModbusClient client = tcp(server).build()) {
            get(client.connect());
            ModbusUnit faulty = client.unit(UNIT, UnitOptions.builder().tolerate(ClientTolerance.EXTRA_DATA).build());
            var accepted = faulty.readHoldingRegisters(0, 1);
            server.next().reply("030400070008");
            assertThat(get(accepted).get(0)).isEqualTo(7);
            var strict = client.unit(new UnitId(2)).readHoldingRegisters(0, 1);
            server.next().reply("030400070008");
            check(strict, ModbusProtocolException.class, Delivery.ANSWERED);
        }
    }
}
