package com.monindo.protocol.modbus.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;
import static org.assertj.core.api.Assertions.catchThrowable;

import com.monindo.protocol.modbus.DiagnosticEvent;
import com.monindo.protocol.modbus.ModbusConnectionException;
import com.monindo.protocol.modbus.ModbusException;
import com.monindo.protocol.modbus.ModbusTimeoutException;
import com.monindo.protocol.modbus.RegisterValues;
import com.monindo.protocol.modbus.UnitId;
import com.monindo.protocol.modbus.codec.RtuFramer;
import com.monindo.protocol.modbus.kb.Requirement;
import com.monindo.protocol.modbus.serial.SerialChannel;
import com.monindo.protocol.modbus.serial.SerialMode;
import com.monindo.protocol.modbus.serial.SerialSettings;
import com.monindo.protocol.modbus.support.PipeChannel;
import com.monindo.protocol.modbus.support.TestPki;
import com.monindo.protocol.modbus.tls.ModbusTls;
import com.monindo.protocol.modbus.transport.MbapStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.net.ssl.SSLSocket;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/** Close, cancel, lost connections and executors: every request still ends. */
@Timeout(60)
@Tag("security")
@Requirement("SEC-AVAIL-001")
class LifecycleTest {

    private static final UnitId UNIT = new UnitId(1);
    private static final Duration LONG = Duration.ofSeconds(20);

    private static <T> T get(CompletionStage<T> stage) throws Exception {
        return stage.toCompletableFuture().get(10, TimeUnit.SECONDS);
    }

    private static Throwable failure(CompletionStage<?> stage) {
        Throwable thrown = catchThrowable(() -> get(stage));
        assertThat(thrown).isInstanceOf(ExecutionException.class);
        return thrown.getCause();
    }

    private static CompletableFuture<?> read(ModbusClient client) {
        return client.readHoldingRegisters(UNIT, 0, 1).toCompletableFuture();
    }

    private static ModbusClient.Builder tcp(ScriptedServer server) {
        return ModbusClient.tcp("127.0.0.1", server.port()).requestTimeout(LONG);
    }

    private static byte[] rtu(String pdu) {
        return RtuFramer.encode(UNIT, HexFormat.of().parseHex(pdu));
    }

    private static byte[] received(PipeChannel end) throws IOException {
        byte[] buffer = new byte[600];
        return Arrays.copyOf(buffer, end.read(buffer, 0, buffer.length, Duration.ofSeconds(5)));
    }

    @Test
    void closeFailsTheRequestInFlightAndTheWaitingOnes() throws Exception {
        try (ScriptedServer server = new ScriptedServer()) {
            ModbusClient client = tcp(server).build();
            get(client.connect());
            var first = read(client);
            var second = read(client);
            server.next();
            client.close();
            assertThat(failure(first)).isInstanceOf(ModbusConnectionException.class);
            assertThat(failure(second)).isInstanceOf(ModbusConnectionException.class);
            assertThat(failure(read(client))).hasMessageContaining("closed");
            assertThat(failure(client.connect())).hasMessageContaining("closed");
            client.close();
        }
    }

    @Test
    void aCancelledRequestLeavesItsPlaceToTheNext() throws Exception {
        try (ScriptedServer server = new ScriptedServer(); ModbusClient client = tcp(server).build()) {
            get(client.connect());
            var inFlight = read(client);
            var waiting = read(client);
            var last = read(client);
            server.next();
            waiting.cancel(false);
            inFlight.cancel(false);
            server.next().reply("03020007");
            get(last);
            assertThat(server.silent()).isTrue();
        }
    }

    @Test
    void aFailedConnectKeepsItsCause() throws Exception {
        int port;
        try (java.net.ServerSocket free = new java.net.ServerSocket(0)) {
            port = free.getLocalPort();
        }
        try (ModbusClient client = ModbusClient.tcp("127.0.0.1", port).build()) {
            assertThat(failure(client.connect())).isInstanceOf(ModbusConnectionException.class)
                    .hasCauseInstanceOf(java.net.ConnectException.class);
        }
    }

    @Test
    void withoutReconnectALostConnectionStaysLost() throws Exception {
        try (ScriptedServer server = new ScriptedServer();
                ModbusClient client = tcp(server).autoReconnect(false).build()) {
            get(client.connect());
            var first = read(client);
            server.next().hangUp();
            assertThat(failure(first)).isInstanceOf(ModbusConnectionException.class);
            assertThat(failure(read(client))).hasMessageContaining("cannot connect")
                    .hasCauseInstanceOf(java.io.IOException.class);
            assertThat(client.isConnected()).isFalse();
            assertThat(server.connections).hasSize(1);
        }
    }

    @Test
    void afterAFailedConnectionTheNextAttemptWaits() throws Exception {
        ScriptedServer server = new ScriptedServer();
        List<DiagnosticEvent> events = new CopyOnWriteArrayList<>();
        try (ModbusClient client = tcp(server).reconnectDelay(Duration.ofMinutes(5)).listener(events::add).build()) {
            get(client.connect());
            var first = read(client);
            server.next();
            server.close();
            assertThat(failure(first)).isInstanceOf(ModbusConnectionException.class);
            // The first of these tries to connect and fails; the second does not try.
            assertThat(failure(read(client))).hasMessageContaining("cannot connect");
            assertThat(failure(read(client))).hasMessageContaining("cannot connect");
        }
    }

    @Test
    void afterTheDelayTheClientConnectsAgain() throws Exception {
        try (ScriptedServer server = new ScriptedServer();
                ModbusClient client = tcp(server).reconnectDelay(Duration.ofMillis(1)).build()) {
            get(client.connect());
            var first = read(client);
            server.next().hangUp();
            assertThat(failure(first)).isInstanceOf(ModbusConnectionException.class);
            Thread.sleep(20);
            var second = read(client);
            server.next().reply("03020007");
            get(second);
            assertThat(server.connections).hasSize(2);
        }
    }

    /** A peer that stops reading blocks the write. The time limit of the request frees the client. */
    @Test
    void aPeerThatStopsReadingLosesTheConnection() throws Exception {
        List<DiagnosticEvent> events = new CopyOnWriteArrayList<>();
        try (ServerSocket server = new ServerSocket()) {
            server.setReceiveBufferSize(1024);
            server.bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0));
            server.setSoTimeout(10_000);
            try (ModbusClient client = ModbusClient.tcp("127.0.0.1", server.getLocalPort())
                    .requestTimeout(Duration.ofMillis(5)).maxInFlight(16).maxPendingRequests(10_000)
                    .autoReconnect(false).listener(events::add).build()) {
                get(client.connect());
                try (Socket peer = server.accept()) {
                    int[] values = new int[123];
                    long end = System.nanoTime() + Duration.ofSeconds(30).toNanos();
                    while (client.isConnected() && System.nanoTime() < end) {
                        List<CompletableFuture<?>> batch = new ArrayList<>();
                        for (int i = 0; i < 200; i++) {
                            batch.add(client.writeMultipleRegisters(UNIT, 0, RegisterValues.of(values))
                                    .toCompletableFuture());
                        }
                        // Every one of them ends, also while the writer is blocked.
                        batch.forEach(request -> assertThat(failure(request)).isNotNull());
                    }
                    assertThat(client.isConnected()).isFalse();
                }
            }
        }
    }

    @Test
    void aTransactionIdThatStillWaitsIsNotUsedAgain() throws Exception {
        try (ScriptedServer server = new ScriptedServer();
                ModbusClient client = tcp(server).maxInFlight(2).requestTimeout(Duration.ofMinutes(2)).build()) {
            get(client.connect());
            var held = read(client);
            int heldId = server.next().id();
            // One full turn of the 16 bit counter while the first request waits.
            for (int i = 0; i < 0x10000; i++) {
                var next = read(client);
                ScriptedServer.Received request = server.next();
                assertThat(request.id()).isNotEqualTo(heldId);
                request.reply("03020007");
                get(next);
            }
            assertThat(held).isNotDone();
        }
    }

    @Test
    void aSchedulerThatRefusesFailsTheRequest() throws Exception {
        ScheduledThreadPoolExecutor scheduler = new ScheduledThreadPoolExecutor(1);
        try (ScriptedServer server = new ScriptedServer();
                ModbusClient client = tcp(server).scheduler(scheduler).build()) {
            get(client.connect());
            scheduler.shutdownNow();
            assertThat(failure(read(client))).hasMessageContaining("scheduler");
        }
    }

    /** A request whose time limit ends before its turn is never sent. A time limit after the answer does nothing. */
    @Test
    void aRequestThatTimesOutBeforeItsTurnIsNeverSent() throws Exception {
        try (HeldTimers timers = new HeldTimers(); ScriptedServer server = new ScriptedServer();
                ModbusClient client = tcp(server).maxInFlight(1).scheduler(timers).build()) {
            get(client.connect());
            int first = timers.count();
            var answered = read(client);
            ScriptedServer.Received request = server.next();
            var late = client.writeSingleRegister(UNIT, 0, 1);
            timers.fire(first + 1);
            assertThat(failure(late)).isInstanceOf(ModbusTimeoutException.class);
            request.reply("03020007");
            get(answered);
            timers.fire(first);
            assertThat(answered).isNotCompletedExceptionally();
            assertThat(client.statistics().count(DiagnosticEvent.Type.TIMEOUT)).isOne();
            assertThat(server.silent()).isTrue();
        }
    }

    /** A time limit that ends while the connection opens again keeps its result when the opening fails. */
    @Test
    void aTimeLimitDuringAReconnectionKeepsItsResult() throws Exception {
        ModbusTls tls = TestPki.server();
        try (HeldTimers timers = new HeldTimers();
                ServerSocket server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
                ModbusClient client = ModbusClient.tcp("127.0.0.1", server.getLocalPort())
                        .tls(TestPki.client("operator", "Operator")).scheduler(timers)
                        .connectTimeout(Duration.ofSeconds(30)).reconnectDelay(Duration.ofMinutes(5)).build()) {
            server.setSoTimeout(10_000);
            var connected = client.connect();
            try (Socket plain = server.accept()) {
                SSLSocket secure = (SSLSocket) tls.context().getSocketFactory()
                        .createSocket(plain, null, plain.getPort(), false);
                secure.setUseClientMode(false);
                secure.setSSLParameters(tls.parameters(false));
                secure.startHandshake();
                get(connected);
                secure.close();
            }
            for (int i = 0; i < 500 && client.isConnected(); i++) {
                Thread.sleep(10);
            }
            assertThat(client.isConnected()).isFalse();
            int timer = timers.count();
            var write = client.writeSingleRegister(UNIT, 0, 1);
            try (Socket reopened = server.accept()) {
                // The client opens a connection again: it sent a TLS handshake record and waits for the answer.
                reopened.setSoTimeout(10_000);
                assertThat(reopened.getInputStream().read()).isEqualTo(0x16);
                timers.fire(timer);
                assertThat(failure(write)).isInstanceOf(ModbusTimeoutException.class);
            }
            // The server closed that connection, so the opening failed. The next request fails at once, and the
            // first keeps its time-out.
            assertThat(failure(read(client))).hasMessageContaining("cannot connect");
            assertThat(failure(write)).isInstanceOf(ModbusTimeoutException.class);
        }
    }

    /** A callback can close the client, also on the thread that sends the requests. */
    @Test
    void aCallbackCanCloseTheClient() throws Exception {
        ModbusClient[] client = new ModbusClient[1];
        AtomicBoolean closeInCallback = new AtomicBoolean();
        try (ScriptedServer server = new ScriptedServer()) {
            client[0] = tcp(server).autoReconnect(false).callbackExecutor(task -> {
                // Read before the task runs: the task wakes the test, which can change the flag.
                boolean close = closeInCallback.get();
                task.run();
                if (close) {
                    client[0].close();
                }
            }).build();
            try {
                get(client[0].connect());
                var lost = read(client[0]);
                server.next().hangUp();
                assertThat(failure(lost)).isInstanceOf(ModbusConnectionException.class);
                closeInCallback.set(true);
                // Not connected: the sending thread fails this request, and the callback closes the client there.
                assertThat(failure(read(client[0]))).hasMessageContaining("cannot connect");
                assertThat(failure(read(client[0]))).hasMessageContaining("closed");
                assertThat(server.connections).hasSize(1);
            } finally {
                client[0].close();
            }
        }
    }

    @Test
    void aCallbackExecutorThatRefusesDoesNotLoseTheResult() throws Exception {
        try (ScriptedServer server = new ScriptedServer();
                ModbusClient client = tcp(server).callbackExecutor(task -> {
                    throw new RejectedExecutionException();
                }).build()) {
            get(client.connect());
            var stage = read(client);
            server.next().reply("03020007");
            get(stage);
        }
    }

    @Test
    void aBadAnswerWithPaddingIsNotBlamedOnThePadding() throws Exception {
        List<DiagnosticEvent> events = new CopyOnWriteArrayList<>();
        try (ScriptedServer server = new ScriptedServer();
                ModbusClient client = tcp(server).listener(events::add).build()) {
            get(client.connect());
            var stage = read(client);
            server.next().reply("0301070000");
            failure(stage);
            for (int i = 0; i < 200 && events.size() < 2; i++) {
                Thread.sleep(10);
            }
            assertThat(events).extracting(DiagnosticEvent::detail).noneMatch(d -> d.contains("TRAILING_BYTES)"));
        }
    }

    @Test
    void theTlsFlagsOfASerialClient() {
        ModbusClient.Builder serial = ModbusClient.serial(() -> null, SerialMode.RTU, SerialSettings.DEFAULT);
        assertThatIllegalStateException().isThrownBy(() -> serial.tolerate(ClientTolerance.PROTOCOL_ID));
        serial.tolerate(ClientTolerance.WRITE_ECHO_MISMATCH).build().close();
    }

    @Test
    void aFailureOfTlsWhileReadingIsReported() throws Exception {
        List<DiagnosticEvent> events = new CopyOnWriteArrayList<>();
        ModbusTls tls = TestPki.server();
        try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
                ModbusClient client = ModbusClient.tcp("127.0.0.1", server.getLocalPort())
                        .tls(TestPki.client("operator", "Operator")).listener(events::add).build()) {
            server.setSoTimeout(10_000);
            var connected = client.connect();
            try (Socket plain = server.accept()) {
                SSLSocket secure = (SSLSocket) tls.context().getSocketFactory()
                        .createSocket(plain, null, plain.getPort(), false);
                secure.setUseClientMode(false);
                secure.setSSLParameters(tls.parameters(false));
                secure.startHandshake();
                get(connected);
                // Bytes that are no TLS record.
                plain.getOutputStream().write(new byte[] {1, 2, 3, 4, 5, 6, 7, 8});
                for (int i = 0; i < 500 && events.stream()
                        .noneMatch(e -> e.type() == DiagnosticEvent.Type.TLS_HANDSHAKE_FAILED); i++) {
                    Thread.sleep(10);
                }
                assertThat(events).extracting(DiagnosticEvent::type)
                        .contains(DiagnosticEvent.Type.TLS_HANDSHAKE_FAILED, DiagnosticEvent.Type.DISCONNECTED);
            }
        }
    }

    @Test
    void closeOfASerialClientFailsEverything() throws Exception {
        PipeChannel[] line = PipeChannel.pair();
        ModbusClient client = ModbusClient.serial(() -> line[0], SerialMode.RTU, SerialSettings.DEFAULT)
                .requestTimeout(LONG).build();
        get(client.connect());
        assertThat(client.isConnected()).isTrue();
        var first = read(client);
        var second = read(client);
        var third = read(client);
        third.cancel(false);
        received(line[1]);
        client.close();
        assertThat(failure(first)).isInstanceOf(ModbusConnectionException.class);
        assertThat(failure(second)).isInstanceOf(ModbusConnectionException.class);
        assertThat(client.isConnected()).isFalse();
    }

    @Test
    void aCancelWhileTheLineSettlesSendsNothing() throws Exception {
        PipeChannel[] line = PipeChannel.pair();
        try (ModbusClient client = ModbusClient.serial(() -> line[0], SerialMode.RTU, SerialSettings.DEFAULT)
                .requestTimeout(Duration.ofSeconds(1)).build()) {
            get(client.connect());
            var first = read(client);
            received(line[1]);
            assertThat(failure(first)).isInstanceOf(ModbusTimeoutException.class);
            var second = read(client);
            Thread.sleep(100);
            second.cancel(false);
            assertThat(line[1].read(new byte[16], 0, 16, Duration.ofSeconds(1))).isZero();
        }
    }

    @Test
    void withoutReconnectAFailedSerialLineStaysClosed() throws Exception {
        PipeChannel[] line = PipeChannel.pair();
        try (ModbusClient client = ModbusClient.serial(() -> line[0], SerialMode.RTU, SerialSettings.DEFAULT)
                .autoReconnect(false).requestTimeout(LONG).build()) {
            get(client.connect());
            var first = read(client);
            received(line[1]);
            line[0].fail();
            assertThat(failure(first)).hasMessageContaining("serial line failed");
            assertThat(failure(read(client))).hasMessageContaining("serial line failed");
            assertThat(client.isConnected()).isFalse();
        }
    }

    /** A channel that fails to close does not hide the result, and close during a reopen leaves nothing open. */
    @Test
    void closeWhileTheLineOpensAgain() throws Exception {
        PipeChannel[] line = PipeChannel.pair();
        ModbusClient[] client = new ModbusClient[1];
        int[] opens = new int[1];
        SerialChannel channel = new SerialChannel() {
            @Override
            public void open(SerialSettings settings) throws IOException {
                if (opens[0]++ > 0) {
                    client[0].close();
                }
                line[0].open(settings);
            }

            @Override
            public int read(byte[] buffer, int offset, int length, Duration timeout) throws IOException {
                return line[0].read(buffer, offset, length, timeout);
            }

            @Override
            public void write(byte[] data) throws IOException {
                line[0].write(data);
            }

            @Override
            public void discardInput() {
                line[0].discardInput();
            }

            @Override
            public void close() throws IOException {
                throw new IOException("scripted close failure");
            }
        };
        client[0] = ModbusClient.serial(() -> channel, SerialMode.RTU, SerialSettings.DEFAULT).requestTimeout(LONG)
                .build();
        get(client[0].connect());
        line[0].failWrite = true;
        assertThat(failure(read(client[0]))).hasMessageContaining("serial line failed");
        line[0].failWrite = false;
        assertThat(failure(read(client[0]))).isInstanceOf(ModbusConnectionException.class);
        assertThat(opens[0]).isEqualTo(2);
        assertThat(client[0].isConnected()).isFalse();
    }

    /** The time limit of a write ends while the connection opens again: the write is not sent when it is open. */
    @Test
    void aWriteThatTimesOutWhileTheConnectionOpensIsNeverSent() throws Exception {
        ModbusTls tls = TestPki.server();
        try (HeldTimers timers = new HeldTimers();
                ServerSocket server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
                ModbusClient client = ModbusClient.tcp("127.0.0.1", server.getLocalPort())
                        .tls(TestPki.client("operator", "Operator")).scheduler(timers)
                        .connectTimeout(Duration.ofSeconds(30)).build()) {
            server.setSoTimeout(10_000);
            var connected = client.connect();
            try (Socket first = server.accept(); SSLSocket secure = handshake(tls, first)) {
                get(connected);
            }
            awaitDisconnected(client);
            int timer = timers.count();
            var write = client.writeSingleRegister(UNIT, 0, 1);
            try (Socket reopened = server.accept()) {
                timers.fire(timer);
                assertThat(failure(write)).isInstanceOf(ModbusTimeoutException.class);
                try (SSLSocket secure = handshake(tls, reopened)) {
                    var read = read(client);
                    MbapStream stream = new MbapStream(secure, Duration.ofSeconds(10), Duration.ofSeconds(10));
                    assertThat(stream.next().pdu().toByteArray()[0]).isEqualTo((byte) 3);
                    assertThat(read).isNotDone();
                }
            }
        }
    }

    private static SSLSocket handshake(ModbusTls tls, Socket plain) throws IOException {
        SSLSocket secure = (SSLSocket) tls.context().getSocketFactory()
                .createSocket(plain, null, plain.getPort(), true);
        secure.setUseClientMode(false);
        secure.setSSLParameters(tls.parameters(false));
        secure.startHandshake();
        return secure;
    }

    private static void awaitDisconnected(ModbusClient client) throws InterruptedException {
        for (int i = 0; i < 1000 && client.isConnected(); i++) {
            Thread.sleep(10);
        }
        assertThat(client.isConnected()).isFalse();
    }

    /** Sends and cancels requests until the buffers of the connection are full and the writer is blocked. */
    private static void blockTheWriter(ModbusClient client) throws InterruptedException {
        RegisterValues values = RegisterValues.of(new int[123]);
        for (int i = 0; i < 1500 && client.isConnected(); i++) {
            List<CompletableFuture<?>> batch = new ArrayList<>();
            for (int j = 0; j < 16; j++) {
                batch.add(client.writeMultipleRegisters(UNIT, 0, values).toCompletableFuture());
            }
            Thread.sleep(1);
            batch.forEach(request -> request.cancel(false));
        }
    }

    private static ServerSocket smallServer() throws IOException {
        ServerSocket server = new ServerSocket();
        server.setReceiveBufferSize(1024);
        server.bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0));
        server.setSoTimeout(10_000);
        return server;
    }

    /** A cancelled request can leave its write blocked. The time limit of a later request frees the client. */
    @Test
    void aCancelledRequestWhoseWriteIsBlockedDoesNotStopTheClient() throws Exception {
        try (ServerSocket server = smallServer();
                ModbusClient client = ModbusClient.tcp("127.0.0.1", server.getLocalPort())
                        .requestTimeout(Duration.ofSeconds(3)).maxInFlight(16).autoReconnect(false).build()) {
            get(client.connect());
            try (Socket peer = server.accept()) {
                blockTheWriter(client);
                // It times out, or a slow machine already lost the connection.
                assertThat(failure(read(client))).isInstanceOf(ModbusException.class);
                awaitDisconnected(client);
                assertThat(peer.isClosed()).isFalse();
            }
        }
    }

    private static void sendAndCancel(ScriptedServer server, ModbusClient client, boolean answerLate)
            throws InterruptedException {
        var request = read(client);
        ScriptedServer.Received received = server.next();
        request.cancel(false);
        if (answerLate) {
            received.reply("03020007");
        }
    }

    /** An application that always cancels before the time limit still gets a new connection to a silent peer. */
    @Test
    void cancelledRequestsWithoutAnswerOpenTheConnectionAgain() throws Exception {
        Duration limit = Duration.ofSeconds(1);
        try (ScriptedServer server = new ScriptedServer();
                ModbusClient client = tcp(server).requestTimeout(limit).build()) {
            get(client.connect());
            for (int i = 0; i < 3; i++) {
                sendAndCancel(server, client, false);
            }
            Thread.sleep(limit.plusMillis(100));
            sendAndCancel(server, client, false);
            var last = read(client);
            server.next().reply("03020007");
            get(last);
            assertThat(server.connections).hasSize(2);
        }
    }

    /** Quick cancels say nothing about the peer, and a late answer shows that it is there. */
    @Test
    void cancelledRequestsDoNotCloseAConnectionThatWorks() throws Exception {
        Duration limit = Duration.ofSeconds(1);
        try (ScriptedServer server = new ScriptedServer();
                ModbusClient client = tcp(server).maxInFlight(16).build();
                ModbusClient slow = tcp(server).requestTimeout(limit).build()) {
            get(client.connect());
            for (int i = 0; i < 10; i++) {
                sendAndCancel(server, client, false);
            }
            assertThat(client.isConnected()).isTrue();
            get(slow.connect());
            for (int i = 0; i < 3; i++) {
                sendAndCancel(server, slow, true);
            }
            Thread.sleep(limit.plusMillis(100));
            sendAndCancel(server, slow, true);
            var last = read(slow);
            server.next().reply("03020007");
            get(last);
            assertThat(server.connections).hasSize(2);
        }
    }

    /** The close of a TLS socket waits for a blocked write: it must not stop the time limits, nor close(). */
    @Test
    void aBlockedTlsWriteStopsNeitherTheTimeLimitsNorClose() throws Exception {
        ModbusTls tls = TestPki.server();
        try (ServerSocket server = smallServer()) {
            ModbusClient client = ModbusClient.tcp("127.0.0.1", server.getLocalPort())
                    .tls(TestPki.client("operator", "Operator")).requestTimeout(Duration.ofSeconds(3))
                    .maxInFlight(16).autoReconnect(false).build();
            var connected = client.connect();
            try (Socket peer = server.accept()) {
                handshake(tls, peer);
                get(connected);
                blockTheWriter(client);
                // It times out, or a slow machine already lost the connection.
                assertThat(failure(read(client))).isInstanceOf(ModbusException.class);
                awaitDisconnected(client);
            }
            connected = client.connect();
            try (Socket peer = server.accept()) {
                handshake(tls, peer);
                get(connected);
                blockTheWriter(client);
                assertThat(CompletableFuture.runAsync(client::close, Thread::startVirtualThread))
                        .succeedsWithin(Duration.ofSeconds(10));
            }
        }
    }

    /** An unchecked exception while the connection opens fails the request, not the thread that sends. */
    @Test
    void anUncheckedFailureOfAReconnectionDoesNotStopTheClient() throws Exception {
        AtomicBoolean refuse = new AtomicBoolean();
        ScheduledThreadPoolExecutor scheduler = new ScheduledThreadPoolExecutor(1) {
            @Override
            public ScheduledFuture<?> schedule(Runnable command, long delay, TimeUnit unit) {
                if (refuse.get() && unit.toSeconds(delay) == 7) {
                    throw new RejectedExecutionException("scripted");
                }
                return super.schedule(command, delay, unit);
            }
        };
        try (scheduler; ScriptedServer server = new ScriptedServer();
                ModbusClient client = tcp(server).scheduler(scheduler).connectTimeout(Duration.ofSeconds(7))
                        .reconnectDelay(Duration.ZERO).build()) {
            get(client.connect());
            var first = read(client);
            server.next().hangUp();
            assertThat(failure(first)).isInstanceOf(ModbusConnectionException.class);
            refuse.set(true);
            assertThat(failure(read(client))).isInstanceOf(ModbusConnectionException.class);
            refuse.set(false);
            var last = read(client);
            server.next().reply("03020007");
            get(last);
        }
    }

    /** A serial line that a test controls: what its open and its write do. */
    private static final class ScriptedLine implements SerialChannel {
        private final SerialChannel line;
        private final Runnable onOpen;
        private final Runnable onWrite;
        private int closes;

        ScriptedLine(SerialChannel line, Runnable onOpen, Runnable onWrite) {
            this.line = line;
            this.onOpen = onOpen;
            this.onWrite = onWrite;
        }

        @Override
        public void open(SerialSettings settings) throws IOException {
            onOpen.run();
            line.open(settings);
        }

        @Override
        public int read(byte[] buffer, int offset, int length, Duration timeout) throws IOException {
            return line.read(buffer, offset, length, timeout);
        }

        @Override
        public void write(byte[] data) throws IOException {
            onWrite.run();
            line.write(data);
        }

        @Override
        public void discardInput() throws IOException {
            line.discardInput();
        }

        @Override
        public void close() {
            closes++;
        }
    }

    /** An unchecked exception of a channel fails the request and closes the line, as an IOException does. */
    @Test
    void anUncheckedFailureOfASerialChannelDoesNotStopTheClient() throws Exception {
        PipeChannel[] line = PipeChannel.pair();
        AtomicBoolean failOpen = new AtomicBoolean();
        AtomicBoolean failWrite = new AtomicBoolean(true);
        List<ScriptedLine> opened = new CopyOnWriteArrayList<>();
        try (ModbusClient client = ModbusClient.serial(() -> {
            ScriptedLine next = new ScriptedLine(line[0], () -> failIf(failOpen), () -> failIf(failWrite));
            opened.add(next);
            return next;
        }, SerialMode.RTU, SerialSettings.DEFAULT).requestTimeout(LONG).build()) {
            get(client.connect());
            assertThat(failure(read(client))).isInstanceOf(ModbusConnectionException.class);
            failWrite.set(false);
            failOpen.set(true);
            assertThat(failure(read(client))).isInstanceOf(ModbusConnectionException.class);
            assertThat(opened).hasSize(2).allMatch(channel -> channel.closes == 1);
            failOpen.set(false);
            var last = read(client);
            assertThat(received(line[1])).isEqualTo(rtu("0300000001"));
            line[1].write(rtu("03020007"));
            get(last);
        }
    }

    private static void failIf(AtomicBoolean condition) {
        if (condition.get()) {
            throw new IllegalStateException("scripted");
        }
    }

    /** The time limit of a write ends while the line opens again: the write is not sent when it is open. */
    @Test
    void aWriteThatTimesOutWhileTheLineOpensIsNeverSent() throws Exception {
        PipeChannel[] line = PipeChannel.pair();
        CountDownLatch opening = new CountDownLatch(2);
        Semaphore mayOpen = new Semaphore(1);
        try (HeldTimers timers = new HeldTimers(); ModbusClient client = ModbusClient.serial(
                () -> new ScriptedLine(line[0], () -> {
                    opening.countDown();
                    mayOpen.acquireUninterruptibly();
                }, () -> { }), SerialMode.RTU, SerialSettings.DEFAULT).scheduler(timers).build()) {
            get(client.connect());
            line[0].failWrite = true;
            assertThat(failure(read(client))).isInstanceOf(ModbusConnectionException.class);
            line[0].failWrite = false;
            int timer = timers.count();
            // Another unit: the line does not settle for it.
            var write = client.writeSingleRegister(new UnitId(2), 0, 1);
            assertThat(opening.await(10, TimeUnit.SECONDS)).isTrue();
            timers.fire(timer);
            assertThat(failure(write)).isInstanceOf(ModbusTimeoutException.class);
            var read = read(client);
            mayOpen.release();
            assertThat(received(line[1])).isEqualTo(rtu("0300000001"));
            line[1].write(rtu("03020007"));
            get(read);
        }
    }

    /**
     * A scheduler that keeps its tasks: a task runs only when the test fires it, so the order of the time limits
     * does not depend on the speed of the machine.
     */
    private static final class HeldTimers extends ScheduledThreadPoolExecutor {

        private final List<Runnable> tasks = new CopyOnWriteArrayList<>();

        HeldTimers() {
            super(1);
            setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
        }

        @Override
        public ScheduledFuture<?> schedule(Runnable command, long delay, TimeUnit unit) {
            tasks.add(command);
            // The returned future is cancelled as usual; the task itself never runs from here.
            return super.schedule(() -> { }, 1, TimeUnit.HOURS);
        }

        int count() {
            return tasks.size();
        }

        void fire(int index) {
            tasks.get(index).run();
        }
    }
}
