package com.monindo.protocol.modbus.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import com.monindo.protocol.modbus.DiagnosticEvent;
import com.monindo.protocol.modbus.UnitId;
import com.monindo.protocol.modbus.codec.Mbap;
import com.monindo.protocol.modbus.kb.Requirement;
import com.monindo.protocol.modbus.support.TestPki;
import com.monindo.protocol.modbus.tls.ModbusTls;
import com.monindo.protocol.modbus.transport.MbapStream;
import java.net.InetAddress;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.SSLSocket;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(60)
@Tag("security")
class TlsClientTest {

    private static final UnitId UNIT = new UnitId(1);

    /** A TLS server that answers one register read on each connection. */
    private static SSLServerSocket server(ModbusTls tls) throws Exception {
        SSLServerSocket server = (SSLServerSocket) tls.context().getServerSocketFactory()
                .createServerSocket(0, 4, InetAddress.getByName("127.0.0.1"));
        server.setSSLParameters(tls.parameters(false));
        Thread.ofVirtual().start(() -> {
            try {
                while (true) {
                    SSLSocket socket = (SSLSocket) server.accept();
                    Thread.ofVirtual().start(() -> {
                        try (socket) {
                            MbapStream stream = new MbapStream(socket, Duration.ZERO, Duration.ofSeconds(5));
                            Mbap.Frame frame = stream.next();
                            socket.getOutputStream().write(Mbap.encode(frame.header().transactionId(),
                                    frame.header().unitId(), HexFormat.of().parseHex("0302002a")));
                            socket.getOutputStream().flush();
                            stream.next();
                        } catch (java.io.IOException | RuntimeException ignored) {
                            // A refused handshake is what some tests want.
                        }
                    });
                }
            } catch (java.io.IOException closed) {
                // The test ended.
            }
        });
        return server;
    }

    @Test
    @Requirement({"SEC-TLS-001", "REQ-SEC-001", "REQ-SEC-006"})
    void aMutuallyAuthenticatedExchange() throws Exception {
        try (SSLServerSocket server = server(TestPki.server());
                ModbusClient client = ModbusClient.tcp("127.0.0.1", server.getLocalPort())
                        .tls(TestPki.client("operator", "Operator")).build()) {
            client.connect().toCompletableFuture().get(20, TimeUnit.SECONDS);
            assertThat(client.readHoldingRegisters(UNIT, 0, 1).toCompletableFuture().get(20, TimeUnit.SECONDS).get(0))
                    .isEqualTo(42);
        }
    }

    @Test
    @Requirement({"SEC-TLS-001", "REQ-SEC-004"})
    void anUntrustedServerIsRefusedAndThereIsNoFallback() throws Exception {
        List<DiagnosticEvent> events = new CopyOnWriteArrayList<>();
        ModbusTls wrongTrust = TestPki.tls("plant", "operator", "Operator", "stranger").build();
        try (SSLServerSocket server = server(TestPki.server());
                ModbusClient client = ModbusClient.tcp("127.0.0.1", server.getLocalPort()).tls(wrongTrust)
                        .listener(events::add).build()) {
            assertThatExceptionOfType(ExecutionException.class)
                    .isThrownBy(() -> client.connect().toCompletableFuture().get(20, TimeUnit.SECONDS));
            assertThat(client.isConnected()).isFalse();
            for (int i = 0; i < 200 && events.isEmpty(); i++) {
                Thread.sleep(10);
            }
            assertThat(events).extracting(DiagnosticEvent::type)
                    .containsExactly(DiagnosticEvent.Type.TLS_HANDSHAKE_FAILED);
        }
    }
}
