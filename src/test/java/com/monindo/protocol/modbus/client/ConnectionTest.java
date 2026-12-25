package com.monindo.protocol.modbus.client;

import static com.monindo.protocol.modbus.client.TestSupport.failure;
import static com.monindo.protocol.modbus.client.TestSupport.get;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;

import com.monindo.protocol.modbus.Delivery;
import com.monindo.protocol.modbus.ModbusConnectionException;
import com.monindo.protocol.modbus.ModbusTimeoutException;
import com.monindo.protocol.modbus.UnitId;
import com.monindo.protocol.modbus.support.TestPki;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/** The address of a connection, a device that starts late, the shared timer and the blocking call. */
@Timeout(60)
class ConnectionTest {

    private static final UnitId UNIT = new UnitId(1);

    /** The application decides for each connection, also when a lost one opens again. */
    @Test
    @Tag("security")
    void theResolverChoosesTheAddressOfEachConnection() throws Exception {
        List<String> asked = new CopyOnWriteArrayList<>();
        IOException refusal = new IOException("not permitted");
        try (FakeDevice device = new FakeDevice(); ModbusClient client = ModbusClient.tcp("device.example.com",
                device.port()).reconnectDelay(Duration.ZERO).addressResolver(host -> {
                    asked.add(host);
                    if (asked.size() == 3) {
                        throw refusal;
                    }
                    return asked.size() == 4 ? null : InetAddress.getByName("127.0.0.1");
                }).build()) {
            get(client.connect());
            get(client.readHoldingRegisters(UNIT, 0, 1));
            assertThat(asked).containsExactly("device.example.com");
            device.drop();
            TestSupport.await(() -> !client.isConnected());
            get(client.readHoldingRegisters(UNIT, 0, 1));
            assertThat(asked).hasSize(2);
            device.drop();
            TestSupport.await(() -> !client.isConnected());
            assertThat(failure(client.writeSingleRegister(UNIT, 0, 1))).hasCause(refusal)
                    .satisfies(e -> assertThat(e.delivery()).isEqualTo(Delivery.NOT_SENT));
            assertThat(failure(client.writeSingleRegister(UNIT, 0, 1))).cause().hasMessageContaining("no address");
            get(client.writeSingleRegister(UNIT, 0, 1));
        }
    }

    /** The certificate must be for the name of the builder, whatever address the resolver gives. */
    @Test
    @Tag("security")
    void tlsChecksTheNameAndNotTheAddress() throws Exception {
        try (TlsPeer peer = new TlsPeer()) {
            try (ModbusClient client = ModbusClient.tcp("localhost", peer.port())
                    .tls(TestPki.client("operator", "Operator"))
                    .addressResolver(host -> InetAddress.getByName("127.0.0.1")).build()) {
                get(client.connect());
            }
            try (ModbusClient client = ModbusClient.tcp("other.example.com", peer.port())
                    .tls(TestPki.client("operator", "Operator"))
                    .addressResolver(host -> InetAddress.getByName("127.0.0.1")).build()) {
                assertThat(failure(client.connect())).hasCauseInstanceOf(javax.net.ssl.SSLException.class);
            }
        }
    }

    /** Accepts TLS connections and does nothing with them. */
    private static final class TlsPeer implements AutoCloseable {
        private final ServerSocket server = new ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"));

        TlsPeer() throws Exception {
            var tls = TestPki.server();
            Thread.startVirtualThread(() -> {
                while (!server.isClosed()) {
                    try {
                        var plain = server.accept();
                        var secure = (javax.net.ssl.SSLSocket) tls.context().getSocketFactory()
                                .createSocket(plain, null, plain.getPort(), true);
                        secure.setUseClientMode(false);
                        secure.setSSLParameters(tls.parameters(false));
                        secure.startHandshake();
                    } catch (IOException e) {
                        // The client refused the certificate, or the test ended.
                    }
                }
            });
        }

        int port() {
            return server.getLocalPort();
        }

        @Override
        public void close() throws IOException {
            server.close();
        }
    }

    /** A device that is off when the application starts is a normal case. */
    @Test
    void afterAFailedFirstConnectionTheNextRequestTriesAgain() throws Exception {
        for (boolean reconnect : new boolean[] {true, false}) {
            AtomicReference<IOException> off = new AtomicReference<>(new IOException("off"));
            try (FakeDevice device = new FakeDevice(); ModbusClient client = ModbusClient.tcp("x", device.port())
                    .reconnectDelay(Duration.ZERO).autoReconnect(reconnect).addressResolver(host -> {
                        if (off.get() != null) {
                            throw off.get();
                        }
                        return InetAddress.getByName("127.0.0.1");
                    }).build()) {
                assertThat(failure(client.readHoldingRegisters(UNIT, 0, 1))).hasMessageContaining("connect()");
                failure(client.connect());
                off.set(null);
                if (reconnect) {
                    get(client.readHoldingRegisters(UNIT, 0, 1));
                } else {
                    assertThat(failure(client.readHoldingRegisters(UNIT, 0, 1))).hasMessageContaining("connect()");
                }
            }
        }
    }

    @Test
    void theReconnectDelayHasARandomPart() throws Exception {
        ModbusClient.Builder builder = ModbusClient.tcp("x");
        for (double wrong : new double[] {-0.1, 1.1, Double.NaN}) {
            assertThatIllegalArgumentException().isThrownBy(() -> builder.reconnectJitter(wrong));
        }
        List<Long> waits = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            List<Long> tries = new CopyOnWriteArrayList<>();
            try (ModbusClient client = ModbusClient.tcp("x").reconnectDelay(Duration.ofMillis(100)).reconnectJitter(1)
                    .addressResolver(host -> {
                        tries.add(System.nanoTime());
                        throw new IOException("off");
                    }).build()) {
                failure(client.connect());
                while (tries.size() < 2) {
                    failure(client.readHoldingRegisters(UNIT, 0, 1));
                }
            }
            waits.add(Duration.ofNanos(tries.get(1) - tries.get(0)).toMillis());
        }
        assertThat(waits).allMatch(wait -> wait >= 99);
        assertThat(waits.stream().mapToLong(w -> w).max().orElseThrow()
                - waits.stream().mapToLong(w -> w).min().orElseThrow()).isGreaterThan(5);
    }

    private static long timers() {
        return Thread.getAllStackTraces().keySet().stream()
                .filter(t -> t.getName().equals(SharedTimer.THREAD_NAME)).count();
    }

    @Test
    void allClientsShareOneTimerThread() throws Exception {
        List<ModbusClient> clients = new ArrayList<>();
        try (ScriptedServer server = new ScriptedServer()) {
            for (int i = 0; i < 200; i++) {
                ModbusClient client = ModbusClient.tcp("127.0.0.1", server.port())
                        .requestTimeout(Duration.ofSeconds(i == 0 ? 1 : 30)).build();
                clients.add(client);
                get(client.connect());
                client.readHoldingRegisters(UNIT, 0, 1);
            }
            assertThat(timers()).isOne();
            // The close of the others does not stop the time limit of this one.
            var waiting = clients.get(0).readHoldingRegisters(UNIT, 0, 1);
            clients.subList(1, 200).forEach(ModbusClient::close);
            assertThat(failure(waiting)).isInstanceOf(ModbusTimeoutException.class);
        } finally {
            clients.forEach(ModbusClient::close);
        }
    }

    /** What the end of a request does can block: here, the executor of the application. Other clients do not wait. */
    @Test
    void aClientWhoseTimeOutBlocksDoesNotDelayAnother() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch blocked = new CountDownLatch(1);
        try (ScriptedServer server = new ScriptedServer();
                ModbusClient stuck = ModbusClient.tcp("127.0.0.1", server.port()).requestTimeout(Duration.ofMillis(50))
                        .callbackExecutor(task -> {
                            blocked.countDown();
                            try {
                                release.await();
                            } catch (InterruptedException e) {
                                Thread.currentThread().interrupt();
                            }
                            task.run();
                        }).build();
                ModbusClient good = ModbusClient.tcp("127.0.0.1", server.port()).requestTimeout(Duration.ofMillis(100))
                        .build()) {
            get(stuck.connect());
            get(good.connect());
            var held = stuck.readHoldingRegisters(UNIT, 0, 1);
            blocked.await();
            assertThat(failure(good.readHoldingRegisters(UNIT, 0, 1))).isInstanceOf(ModbusTimeoutException.class);
            assertThat(held.toCompletableFuture()).isNotDone();
            release.countDown();
            failure(held);
        }
    }

    @Test
    void awaitGivesTheResultOrTheFailureItself() throws Exception {
        try (ScriptedServer server = new ScriptedServer(); ModbusClient client = ModbusClient.tcp("127.0.0.1",
                server.port()).requestTimeout(Duration.ofSeconds(20)).build()) {
            assertThatThrownBy(() -> ModbusClient.await(client.readHoldingRegisters(UNIT, 0, 1)))
                    .isInstanceOf(ModbusConnectionException.class);
            ModbusClient.await(client.connect());
            var read = client.readHoldingRegisters(UNIT, 0, 1);
            server.next().reply("03020007");
            assertThat(ModbusClient.await(read).get(0)).isEqualTo(7);

            // An interrupt cancels the request and keeps the flag.
            CompletableFuture<?> running = client.readHoldingRegisters(UNIT, 0, 1).toCompletableFuture();
            AtomicReference<Throwable> thrown = new AtomicReference<>();
            AtomicReference<Boolean> flag = new AtomicReference<>();
            Thread waiter = Thread.ofPlatform().start(() -> {
                thrown.set(catchThrowable(() -> ModbusClient.await(running)));
                flag.set(Thread.currentThread().isInterrupted());
            });
            server.next();
            waiter.interrupt();
            waiter.join();
            assertThat(thrown.get()).isInstanceOf(CancellationException.class)
                    .hasCauseInstanceOf(InterruptedException.class);
            assertThat(flag.get()).isTrue();
            assertThat(running).isCancelled();
        }
        ModbusConnectionException lost = new ModbusConnectionException("x");
        assertThatThrownBy(() -> ModbusClient.await(CompletableFuture.failedFuture(new CompletionException(lost))))
                .isSameAs(lost);
        AssertionError error = new AssertionError("x");
        assertThatThrownBy(() -> ModbusClient.await(CompletableFuture.failedFuture(error)))
                .isInstanceOf(CompletionException.class).hasCause(error);
        IOException checked = new IOException("x");
        assertThatThrownBy(() -> ModbusClient.await(CompletableFuture.failedFuture(checked)))
                .isInstanceOf(CompletionException.class).hasCause(checked);
        assertThatThrownBy(() -> ModbusClient.await(CompletableFuture.failedFuture(new CompletionException(null))))
                .isInstanceOf(CompletionException.class);
    }

    @Test
    void optionsKeepWhatWasSet() {
        UnitOptions options = UnitOptions.builder().responseTimeout(Duration.ofMillis(5)).readRetries(2)
                .tolerate(ClientTolerance.EXTRA_DATA).maskWrite(true)
                .registerWrites(RegisterWrites.SINGLE_ONLY).build();
        assertThat(options.responseTimeout()).contains(Duration.ofMillis(5));
        assertThat(options.readRetries()).hasValue(2);
        assertThat(options.tolerances().orElseThrow()).containsExactly(ClientTolerance.EXTRA_DATA);
        assertThat(options.maskWrite()).contains(true);
        assertThat(options.registerWrites()).contains(RegisterWrites.SINGLE_ONLY);
        assertThat(UnitOptions.DEFAULT.responseTimeout()).isEmpty();
        assertThat(UnitOptions.DEFAULT.readRetries()).isEmpty();
        assertThat(UnitOptions.DEFAULT.tolerances()).isEmpty();
        assertThat(UnitOptions.DEFAULT.maskWrite()).isEmpty();
        assertThat(UnitOptions.DEFAULT.registerWrites()).isEmpty();
        assertThatThrownBy(() -> UnitOptions.builder().registerWrites(null)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> ModbusClient.tcp("x").registerWrites(null)).isInstanceOf(NullPointerException.class);
        assertThatIllegalArgumentException().isThrownBy(() -> UnitOptions.builder().readRetries(6));
        assertThatIllegalArgumentException().isThrownBy(() -> UnitOptions.builder().responseTimeout(Duration.ZERO));
        assertThatIllegalArgumentException().isThrownBy(
                () -> ModbusClient.tcp("x").responseTimeout(Duration.ofHours(2)));
        try (ModbusClient client = ModbusClient.tcp("x").build()) {
            ModbusUnit unit = client.unit(UNIT);
            assertThat(unit.id()).isEqualTo(UNIT);
            assertThat(unit).hasToString("ModbusUnit[1]");
            assertThat(unit.statistics().requests()).isZero();
        }
    }
}
