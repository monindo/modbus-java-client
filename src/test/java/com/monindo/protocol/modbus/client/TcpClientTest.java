package com.monindo.protocol.modbus.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

import com.monindo.protocol.modbus.CoilValues;
import com.monindo.protocol.modbus.DataBytes;
import com.monindo.protocol.modbus.DecodeException;
import com.monindo.protocol.modbus.DiagnosticEvent;
import com.monindo.protocol.modbus.ExceptionCode;
import com.monindo.protocol.modbus.FileRecord;
import com.monindo.protocol.modbus.FileReference;
import com.monindo.protocol.modbus.FunctionCode;
import com.monindo.protocol.modbus.ModbusConnectionException;
import com.monindo.protocol.modbus.ModbusException;
import com.monindo.protocol.modbus.ModbusExceptionResponse;
import com.monindo.protocol.modbus.ModbusOverloadException;
import com.monindo.protocol.modbus.ModbusProtocolException;
import com.monindo.protocol.modbus.ModbusTimeoutException;
import com.monindo.protocol.modbus.RegisterValues;
import com.monindo.protocol.modbus.UnitId;
import com.monindo.protocol.modbus.codec.Mbap;
import com.monindo.protocol.modbus.kb.Requirement;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(60)
class TcpClientTest {

    private static final UnitId UNIT = new UnitId(1);

    private final List<DiagnosticEvent> events = new CopyOnWriteArrayList<>();
    private ScriptedServer server;
    private ModbusClient client;

    @BeforeEach
    void startServer() throws IOException {
        server = new ScriptedServer();
    }

    @AfterEach
    void stop() throws IOException {
        if (client != null) {
            client.close();
        }
        server.close();
    }

    private ModbusClient.Builder builder() {
        return ModbusClient.tcp("127.0.0.1", server.port()).listener(events::add);
    }

    private ModbusClient connected(ModbusClient.Builder builder) throws Exception {
        client = builder.build();
        get(client.connect());
        return client;
    }

    private static <T> T get(CompletionStage<T> stage) throws Exception {
        return stage.toCompletableFuture().get(20, TimeUnit.SECONDS);
    }

    private static <E extends ModbusException> E failure(CompletionStage<?> stage, Class<E> type) {
        var thrown = org.assertj.core.api.Assertions.catchThrowableOfType(ExecutionException.class, () -> get(stage));
        assertThat(thrown).isNotNull();
        assertThat(thrown.getCause()).isInstanceOf(type);
        return type.cast(thrown.getCause());
    }

    private void awaitEvent(DiagnosticEvent.Type type) throws InterruptedException {
        for (int i = 0; i < 500; i++) {
            if (events.stream().anyMatch(e -> e.type() == type)) {
                return;
            }
            Thread.sleep(10);
        }
        throw new AssertionError("no event " + type + " in " + events);
    }

    /** Sends one request, checks its bytes, answers, and gives the result. */
    private <T> T exchange(CompletionStage<T> stage, String request, String reply) throws Exception {
        var received = server.next();
        assertThat(received.pdu()).isEqualTo(request);
        received.reply(reply);
        return get(stage);
    }

    @Test
    @Requirement({"REQ-CLNT-001", "REQ-CLNT-002", "REQ-TCPC-012"})
    void everyFunctionSendsItsRequestAndReadsItsAnswer() throws Exception {
        connected(builder());
        assertThat(exchange(client.readCoils(UNIT, 19, 3), "0100130003", "010105").toArray())
                .containsExactly(true, false, true);
        assertThat(exchange(client.readDiscreteInputs(UNIT, 0, 9), "0200000009", "02020101").size()).isEqualTo(9);
        assertThat(exchange(client.readHoldingRegisters(UNIT, 107, 2), "03006b0002", "030400010002").toArray())
                .containsExactly(1, 2);
        assertThat(exchange(client.readInputRegisters(UNIT, 8, 1), "0400080001", "04020007").get(0)).isEqualTo(7);
        exchange(client.writeSingleCoil(UNIT, 172, true), "0500acff00", "0500acff00");
        exchange(client.writeSingleRegister(UNIT, 1, 3), "0600010003", "0600010003");
        exchange(client.writeMultipleCoils(UNIT, 19, CoilValues.of(true, true)), "0f001300020103", "0f00130002");
        exchange(client.writeMultipleRegisters(UNIT, 1, RegisterValues.of(10)), "100001000102000a", "1000010001");
        exchange(client.maskWriteRegister(UNIT, 4, 0xF2, 0x25), "16000400f20025", "16000400f20025");
        assertThat(exchange(client.readWriteMultipleRegisters(UNIT, 3, 1, 14, RegisterValues.of(255)),
                "1700030001000e00010200ff", "170200fe").get(0)).isEqualTo(254);
        assertThat(exchange(client.readFifoQueue(UNIT, 1246), "1804de", "180004000101b8").get(0)).isEqualTo(440);
        assertThat(exchange(client.readFileRecord(UNIT, List.of(new FileReference(4, 1, 1))),
                "14070600040001" + "0001", "14040306" + "0dfe").get(0).get(0)).isEqualTo(0x0DFE);
        exchange(client.writeFileRecord(UNIT, List.of(new FileRecord(4, 7, RegisterValues.of(0x06AF)))),
                "15090600040007000106af", "15090600040007000106af");
        assertThat(exchange(client.readDeviceIdentification(UNIT, 1, 0), "2b0e0100", "2b0e01010000010001" + "41")
                .objects()).hasSize(1);
        assertThat(exchange(client.encapsulatedInterface(UNIT, 13, DataBytes.of((byte) 1)), "2b0d01", "2b0d02")
                .length()).isOne();
        assertThat(exchange(client.readExceptionStatus(UNIT), "07", "076d")).isEqualTo(0x6D);
        assertThat(exchange(client.diagnostics(UNIT, 0, DataBytes.of((byte) 1, (byte) 2)), "0800000102",
                "0800000102").length()).isEqualTo(2);
        assertThat(exchange(client.diagnostics(UNIT, 12, DataBytes.of((byte) 0, (byte) 0)), "08000c0000",
                "08000c0005").get(1)).isEqualTo((byte) 5);
        assertThat(exchange(client.getCommEventCounter(UNIT), "0b", "0bffff0108").eventCount()).isEqualTo(0x108);
        assertThat(exchange(client.getCommEventLog(UNIT), "0c", "0c08000001080121" + "2000").messageCount())
                .isEqualTo(0x121);
        assertThat(exchange(client.reportServerId(UNIT), "11", "1102" + "01ff").length()).isEqualTo(2);
        assertThat(exchange(client.custom(UNIT, new FunctionCode(65), DataBytes.of((byte) 9)), "4109", "410a")
                .get(0)).isEqualTo((byte) 10);
        assertThat(client.statistics().requests()).isEqualTo(22);
        assertThat(client.statistics().successes()).isEqualTo(22);
        assertThat(client.isConnected()).isTrue();
    }

    @Test
    @Requirement({"REQ-TCPC-009", "REQ-CLNT-003", "SEC-MATCH-001"})
    @Tag("security")
    void anAnswerThatDoesNotAgreeWithItsRequestFailsIt() throws Exception {
        connected(builder());
        String[][] wrong = {
            {"03006b0002", "03020001"},
            {"03006b0002", "040400010002"},
        };
        for (String[] pair : wrong) {
            var stage = client.readHoldingRegisters(UNIT, 107, 2);
            server.next().reply(pair[1]);
            failure(stage, ModbusException.class);
        }
        var coils = client.readCoils(UNIT, 0, 3);
        server.next().reply("01020000");
        failure(coils, ModbusProtocolException.class);
        var write = client.writeSingleRegister(UNIT, 1, 3);
        server.next().reply("0600010004");
        failure(write, ModbusProtocolException.class);
        var echo = client.diagnostics(UNIT, 0, DataBytes.of((byte) 1, (byte) 2));
        server.next().reply("0800000103");
        failure(echo, ModbusProtocolException.class);
        var files = client.readFileRecord(UNIT, List.of(new FileReference(4, 1, 2)));
        server.next().reply("140403060dfe");
        failure(files, ModbusProtocolException.class);
        var broken = client.readHoldingRegisters(UNIT, 0, 1);
        server.next().reply("0305000000");
        failure(broken, DecodeException.class);
        var refused = client.readHoldingRegisters(UNIT, 0, 1);
        server.next().reply("8302");
        assertThat(failure(refused, ModbusExceptionResponse.class).exceptionCode())
                .isEqualTo(ExceptionCode.ILLEGAL_DATA_ADDRESS);
        assertThat(client.statistics().exceptionsByCode()).containsEntry(2, 1L);
        // The connection is still good.
        assertThat(exchange(client.readHoldingRegisters(UNIT, 0, 1), "0300000001", "03020001").get(0)).isOne();
        assertThat(server.connections).hasSize(1);
    }

    @Test
    @Requirement({"REQ-TCPC-008", "REQ-CLNT-004", "REQ-CLNT-005", "SEC-MATCH-001"})
    @Tag("security")
    void onlyTheAnswerOfTheRequestIsTaken() throws Exception {
        connected(builder());
        var stage = client.readHoldingRegisters(UNIT, 0, 1);
        var request = server.next();
        // Another transaction id, then another protocol id: both are discarded and the request still waits.
        request.send(Mbap.encode(request.id() + 1 & 0xFFFF, UNIT, HexFormat.of().parseHex("03020063")));
        byte[] alien = Mbap.encode(request.id(), UNIT, HexFormat.of().parseHex("03020062"));
        alien[3] = 1;
        request.send(alien);
        request.reply("03020001");
        assertThat(get(stage).get(0)).isOne();
        // A late duplicate of that answer changes nothing.
        request.reply("03020001");
        var other = client.readHoldingRegisters(UNIT, 0, 1);
        var second = server.next();
        second.send(Mbap.encode(second.id(), new UnitId(2), HexFormat.of().parseHex("03020001")));
        failure(other, ModbusProtocolException.class);
        var direct = client.readHoldingRegisters(UnitId.TCP_DIRECT, 0, 1);
        var third = server.next();
        third.send(Mbap.encode(third.id(), UnitId.BROADCAST, HexFormat.of().parseHex("03020004")));
        assertThat(get(direct).get(0)).isEqualTo(4);
        awaitEvent(DiagnosticEvent.Type.UNEXPECTED_REPLY);
        assertThat(client.statistics().count(DiagnosticEvent.Type.UNEXPECTED_REPLY)).isEqualTo(4);
    }

    @Test
    @Requirement({"REQ-TCPC-006", "REQ-TCPC-007"})
    void pipelinedRequestsAreMatchedInAnyOrder() throws Exception {
        connected(builder().maxInFlight(3));
        List<CompletionStage<RegisterValues>> stages = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            stages.add(client.readHoldingRegisters(UNIT, i, 1));
        }
        var first = server.next();
        var second = server.next();
        var third = server.next();
        assertThat(List.of(first.id(), second.id(), third.id())).doesNotHaveDuplicates();
        assertThat(server.silent()).isTrue();
        third.reply("03020002");
        var fourth = server.next();
        second.reply("03020001");
        first.reply("03020000");
        fourth.reply("03020003");
        for (int i = 0; i < 4; i++) {
            assertThat(get(stages.get(i)).get(0)).isEqualTo(i);
        }
    }

    @Test
    @Requirement({"SEC-RETRY-001", "REQ-TCPC-010"})
    @Tag("security")
    void aWriteIsSentOnceAndAReadOnlyAsOftenAsSet() throws Exception {
        connected(builder().requestTimeout(Duration.ofMillis(300)).readRetries(2));
        var write = client.writeSingleRegister(UNIT, 1, 1);
        server.next();
        failure(write, ModbusTimeoutException.class);
        assertThat(server.silent()).isTrue();
        var read = client.readHoldingRegisters(UNIT, 0, 1);
        for (int i = 0; i < 3; i++) {
            server.next();
        }
        failure(read, ModbusTimeoutException.class);
        assertThat(server.silent()).isTrue();
        assertThat(client.statistics().count(DiagnosticEvent.Type.RETRY)).isEqualTo(2);
        // Several requests without answer: the client opens a new connection.
        var after = client.readHoldingRegisters(UNIT, 0, 1);
        server.next().reply("03020001");
        assertThat(get(after).get(0)).isOne();
        assertThat(server.connections).hasSizeGreaterThan(1);
    }

    @Test
    void aLostConnectionFailsWhatWaitsAndOpensAgainForTheNextRequest() throws Exception {
        connected(builder().reconnectDelay(Duration.ZERO).maxInFlight(2));
        var write = client.writeSingleRegister(UNIT, 1, 1);
        var read = client.readHoldingRegisters(UNIT, 0, 1);
        var request = server.next();
        server.next();
        request.hangUp();
        failure(write, ModbusConnectionException.class);
        failure(read, ModbusConnectionException.class);
        assertThat(exchange(client.readHoldingRegisters(UNIT, 0, 1), "0300000001", "03020001").get(0)).isOne();
        awaitEvent(DiagnosticEvent.Type.RECONNECTED);
        // A reply that is not MBAP closes the connection.
        var broken = client.readHoldingRegisters(UNIT, 0, 1);
        server.next().send(HexFormat.of().parseHex("00010000ffffff"));
        failure(broken, ModbusConnectionException.class);
        awaitEvent(DiagnosticEvent.Type.MALFORMED_FRAME);
    }

    @Test
    void withoutReconnectionALostConnectionStaysLost() throws Exception {
        connected(builder().autoReconnect(false));
        var read = client.readHoldingRegisters(UNIT, 0, 1);
        server.next().hangUp();
        failure(read, ModbusConnectionException.class);
        failure(client.readHoldingRegisters(UNIT, 0, 1), ModbusConnectionException.class);
        assertThat(client.isConnected()).isFalse();
        get(client.connect());
        assertThat(client.isConnected()).isTrue();
    }

    @Test
    void noRequestBeforeConnectAndNoneAfterClose() throws Exception {
        client = builder().build();
        assertThat(server.connections).isEmpty();
        failure(client.readHoldingRegisters(UNIT, 0, 1), ModbusConnectionException.class);
        get(client.connect());
        get(client.connect());
        var waiting = client.readHoldingRegisters(UNIT, 0, 1);
        var queued = client.writeSingleRegister(UNIT, 0, 1);
        server.next();
        client.close();
        failure(waiting, ModbusConnectionException.class);
        failure(queued, ModbusConnectionException.class);
        failure(client.readHoldingRegisters(UNIT, 0, 1), ModbusConnectionException.class);
        failure(client.connect(), ModbusConnectionException.class);
        assertThat(client.isConnected()).isFalse();
        client.close();
    }

    @Test
    @Requirement("SEC-AVAIL-001")
    @Tag("security")
    void thereIsNoUnboundedQueue() throws Exception {
        connected(builder().maxPendingRequests(2));
        var first = client.readHoldingRegisters(UNIT, 0, 1);
        var second = client.readHoldingRegisters(UNIT, 1, 1);
        failure(client.readHoldingRegisters(UNIT, 2, 1), ModbusOverloadException.class);
        awaitEvent(DiagnosticEvent.Type.OVERLOAD);
        // A cancelled request gives its place back and frees the line.
        first.toCompletableFuture().cancel(false);
        var third = client.readHoldingRegisters(UNIT, 3, 1);
        server.next().reply("03020009");
        server.next().reply("03020001");
        assertThat(get(second).get(0)).isOne();
        server.next().reply("03020003");
        assertThat(get(third).get(0)).isEqualTo(3);
        assertThat(first.toCompletableFuture()).isCancelled();
    }

    @Test
    void aCallerThatWaitsCanSendTheNextRequestAtOnce() throws Exception {
        connected(builder().maxPendingRequests(1));
        for (int i = 0; i < 200; i++) {
            var stage = client.readHoldingRegisters(UNIT, 0, 1);
            server.next().reply("03020001");
            assertThat(get(stage).get(0)).isOne();
        }
    }

    @Test
    @Requirement("SEC-AVAIL-001")
    @Tag("security")
    void callbacksThatDoNotRunCannotPileUpWithoutBound() throws Exception {
        List<Runnable> held = new CopyOnWriteArrayList<>();
        connected(builder().maxPendingRequests(1).callbackExecutor(held::add));
        for (int i = 0; i < 17; i++) {
            client.readHoldingRegisters(UNIT, 0, 1);
            server.next().reply("03020001");
            for (int wait = 0; wait < 500 && held.size() <= i; wait++) {
                Thread.sleep(10);
            }
        }
        var refused = client.readHoldingRegisters(UNIT, 0, 1);
        assertThat(refused.toCompletableFuture()).isCompletedExceptionally();
        held.forEach(Runnable::run);
    }

    @Test
    void applicationExecutorsAreUsedAndNeverShutDown() throws Exception {
        ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor();
        var callbacks = Executors.newSingleThreadExecutor(Thread.ofPlatform().name("app-callback").factory());
        try {
            connected(builder().scheduler(scheduler).callbackExecutor(callbacks));
            var stage = client.readHoldingRegisters(UNIT, 0, 1);
            var thread = stage.thenApply(v -> Thread.currentThread().getName());
            server.next().reply("03020001");
            assertThat(get(thread)).isEqualTo("app-callback");
            client.close();
            assertThat(scheduler.isShutdown()).isFalse();
            assertThat(callbacks.isShutdown()).isFalse();
        } finally {
            scheduler.shutdownNow();
            callbacks.shutdownNow();
        }
    }

    @Test
    void anExecutorThatRefusesDoesNotLoseACompletion() throws Exception {
        var callbacks = Executors.newSingleThreadExecutor();
        callbacks.shutdown();
        connected(builder().callbackExecutor(callbacks));
        assertThat(exchange(client.readHoldingRegisters(UNIT, 0, 1), "0300000001", "03020001").get(0)).isOne();
    }

    @Test
    void anUnreachableServerFailsWithinTheTimeLimit() throws IOException, InterruptedException {
        int port;
        try (ServerSocket free = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            port = free.getLocalPort();
        }
        client = ModbusClient.tcp("127.0.0.1", port).build();
        failure(client.connect(), ModbusConnectionException.class);
        assertThat(client.isConnected()).isFalse();
    }

    @Test
    @Tag("security")
    @Requirement("SEC-MATCH-001")
    void everyKindOfWrongEchoIsRefused() throws Exception {
        connected(builder());
        record Case(java.util.function.Supplier<CompletionStage<?>> send, String reply) {
        }
        CoilValues two = CoilValues.of(true, true);
        RegisterValues one = RegisterValues.of(10);
        List<Case> cases = List.of(
                new Case(() -> client.readDiscreteInputs(UNIT, 0, 9), "020101"),
                new Case(() -> client.readInputRegisters(UNIT, 0, 2), "04020001"),
                new Case(() -> client.writeSingleCoil(UNIT, 1, true), "0500010000"),
                new Case(() -> client.writeSingleCoil(UNIT, 1, true), "050002ff00"),
                new Case(() -> client.writeSingleRegister(UNIT, 1, 3), "0600020003"),
                new Case(() -> client.writeMultipleCoils(UNIT, 19, two), "0f00140002"),
                new Case(() -> client.writeMultipleCoils(UNIT, 19, two), "0f00130003"),
                new Case(() -> client.writeMultipleRegisters(UNIT, 1, one), "1000020001"),
                new Case(() -> client.writeMultipleRegisters(UNIT, 1, one), "1000010002"),
                new Case(() -> client.maskWriteRegister(UNIT, 4, 2, 3), "16000500020003"),
                new Case(() -> client.maskWriteRegister(UNIT, 4, 2, 3), "16000400010003"),
                new Case(() -> client.maskWriteRegister(UNIT, 4, 2, 3), "16000400020004"),
                new Case(() -> client.readWriteMultipleRegisters(UNIT, 0, 2, 0, one), "170200fe"),
                new Case(() -> client.diagnostics(UNIT, 12, DataBytes.of((byte) 0, (byte) 0)), "08000d0000"),
                new Case(() -> client.readFileRecord(UNIT, List.of(new FileReference(4, 1, 1),
                        new FileReference(4, 2, 1))), "14040306 0dfe".replace(" ", "")),
                new Case(() -> client.writeFileRecord(UNIT, List.of(new FileRecord(4, 7, one))),
                        "150906000400080001000a"),
                new Case(() -> client.readDeviceIdentification(UNIT, 1, 0), "2b0e0201000001000141"),
                new Case(() -> client.encapsulatedInterface(UNIT, 13, DataBytes.of()), "2b0c"));
        for (Case test : cases) {
            var stage = test.send().get();
            server.next().reply(test.reply());
            failure(stage, ModbusException.class);
        }
        assertThat(client.isConnected()).isTrue();
    }

    @Test
    void closingWhileAConnectionOpensEndsEverything() throws Exception {
        try (ServerSocket deaf = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            // The TLS handshake never ends: nothing answers on this port.
            client = ModbusClient.tcp("127.0.0.1", deaf.getLocalPort())
                    .tls(com.monindo.protocol.modbus.support.TestPki.client("x", null))
                    .connectTimeout(Duration.ofSeconds(30)).build();
            var connecting = client.connect();
            Thread.sleep(300);
            client.close();
            assertThatExceptionOfType(ExecutionException.class).isThrownBy(() -> get(connecting));
        }
    }

    @Test
    void theUsualPortIsTheDefault() throws Exception {
        assertThat(ModbusClient.tcp("h").port()).isEqualTo(502);
        assertThat(ModbusClient.tcp("h").tls(com.monindo.protocol.modbus.support.TestPki.client("x", null)).port())
                .isEqualTo(802);
        assertThat(ModbusClient.tcp("h", 1502)
                .tls(com.monindo.protocol.modbus.support.TestPki.client("x", null)).port()).isEqualTo(1502);
    }

    @Test
    void settingsAreChecked() {
        ModbusClient.Builder builder = builder();
        assertThatIllegalArgumentException().isThrownBy(() -> ModbusClient.tcp("h", 0));
        assertThatIllegalArgumentException().isThrownBy(() -> ModbusClient.tcp("h", 65536));
        assertThatIllegalArgumentException().isThrownBy(() -> builder.requestTimeout(Duration.ZERO));
        assertThatIllegalArgumentException().isThrownBy(() -> builder.connectTimeout(Duration.ofHours(2)));
        assertThatIllegalArgumentException().isThrownBy(() -> builder.maxInFlight(17));
        assertThatIllegalArgumentException().isThrownBy(() -> builder.maxInFlight(0));
        assertThatIllegalArgumentException().isThrownBy(() -> builder.maxPendingRequests(0));
        assertThatIllegalArgumentException().isThrownBy(() -> builder.readRetries(6));
        builder.turnaroundDelay(Duration.ZERO).frameSilence(Duration.ofMillis(5))
                .asciiCharacterTimeout(Duration.ofSeconds(2));
        client = builder.build();
        assertThatIllegalStateException().isThrownBy(() -> ModbusClient
                .serial(() -> null, com.monindo.protocol.modbus.serial.SerialMode.RTU,
                        com.monindo.protocol.modbus.serial.SerialSettings.DEFAULT)
                .tls(com.monindo.protocol.modbus.support.TestPki.client("x", null)));
        // A request that cannot be sent is refused at once.
        assertThatIllegalArgumentException().isThrownBy(() -> client.readHoldingRegisters(UNIT, 0, 126));
        assertThatExceptionOfType(NullPointerException.class)
                .isThrownBy(() -> client.readHoldingRegisters(null, 0, 1));
    }
}
