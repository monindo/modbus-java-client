package com.monindo.protocol.modbus.client;

import com.monindo.protocol.modbus.CoilValues;
import com.monindo.protocol.modbus.DataBytes;
import com.monindo.protocol.modbus.DeviceIdentification;
import com.monindo.protocol.modbus.FileReference;
import com.monindo.protocol.modbus.ModbusException;
import com.monindo.protocol.modbus.RegisterValues;
import com.monindo.protocol.modbus.UnitId;
import com.monindo.protocol.modbus.codec.Mbap;
import com.monindo.protocol.modbus.codec.ModbusRequest;
import com.monindo.protocol.modbus.codec.ModbusResponse;
import com.monindo.protocol.modbus.codec.PduCodec;
import com.monindo.protocol.modbus.support.Campaign;
import com.monindo.protocol.modbus.support.TestPki;
import com.monindo.protocol.modbus.tls.ModbusTls;
import com.monindo.protocol.modbus.transport.MbapStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.logging.Level;
import java.util.logging.Logger;
import javax.net.ssl.SSLSocket;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Long fuzz run of a real client against a hostile server, over TCP and over TLS. The TLS server also writes mutated
 * bytes under its session. Every stage must complete, with a value or a {@link ModbusException}. It is not part of the
 * build: run it with {@code -Dtest=FuzzCampaign}.
 */
@Tag("campaign")
class FuzzCampaign {

    private static final Duration REQUEST_TIMEOUT = Duration.ofMillis(200);
    private static final UnitId UNIT = new UnitId(1);
    /** A client is replaced after this many requests, so connect and close are exercised too. */
    private static final int LIFE = 500;

    @Test
    void hostileServer() throws Exception {
        Logger.getLogger("com.monindo.protocol.modbus").setLevel(Level.OFF);
        Campaign campaign = new Campaign("client");
        ModbusTls serverTls = TestPki.server();
        ModbusTls clientTls = TestPki.client("operator", "Operator");
        campaign.run((worker, random) -> {
            // Every second worker talks TLS.
            boolean secure = worker % 2 == 1;
            try (Hostile server = new Hostile(new Random(random.nextLong()), secure ? serverTls : null)) {
                for (int life = 0; campaign.next(); life++) {
                    ClientTolerance[] flags = life % 2 == 0 ? new ClientTolerance[0] : ClientTolerance.values();
                    ModbusClient.Builder builder = ModbusClient.tcp("127.0.0.1", server.port());
                    if (secure) {
                        builder.tls(clientTls);
                    }
                    try (ModbusClient client = builder
                            .requestTimeout(REQUEST_TIMEOUT).reconnectDelay(Duration.ZERO)
                            .maxInFlight(1 + random.nextInt(4)).readRetries(random.nextInt(2))
                            .tolerate(flags).build()) {
                        try {
                            client.connect().toCompletableFuture().get(30, TimeUnit.SECONDS);
                        } catch (ExecutionException e) {
                            campaign.fail("no connection: " + e.getCause(), new byte[0]);
                            continue;
                        }
                        for (int i = 0; i < LIFE && campaign.next(); i++) {
                            await(campaign, call(client, random));
                        }
                    }
                }
            }
        });
        campaign.finish();
    }

    private static void await(Campaign campaign, CompletionStage<?> stage) throws InterruptedException {
        try {
            stage.toCompletableFuture().get(30, TimeUnit.SECONDS);
            campaign.outcome("answered");
        } catch (ExecutionException e) {
            if (e.getCause() instanceof ModbusException) {
                campaign.outcome(e.getCause().getClass().getSimpleName());
            } else {
                campaign.fail("unexpected failure: " + e.getCause(), new byte[0]);
            }
        } catch (TimeoutException e) {
            campaign.fail("a stage did not complete", new byte[0]);
        } catch (CancellationException e) {
            campaign.fail("cancelled", new byte[0]);
        }
    }

    private static CompletionStage<?> call(ModbusClient client, Random random) {
        return switch (random.nextInt(10)) {
            case 0 -> client.readCoils(UNIT, 0, 1 + random.nextInt(2000));
            case 1 -> client.readHoldingRegisters(UNIT, 0, 1 + random.nextInt(125));
            case 2 -> client.readInputRegisters(UNIT, 0, 1 + random.nextInt(125));
            case 3 -> client.writeSingleCoil(UNIT, 1, random.nextBoolean());
            case 4 -> client.writeMultipleRegisters(UNIT, 0, RegisterValues.of(1, 2, 3));
            case 5 -> client.maskWriteRegister(UNIT, 1, 2, 3);
            case 6 -> client.readFifoQueue(UNIT, 0);
            case 7 -> client.readDeviceIdentification(UNIT, 1, 0);
            case 8 -> client.readFileRecord(UNIT, List.of(new FileReference(1, 0, 2)));
            default -> client.writeMultipleCoils(UNIT, 0, CoilValues.of(true, false, true));
        };
    }

    /** A response that answers the request correctly, as a start for the mutations. */
    private static byte[] correct(ModbusRequest request) {
        return PduCodec.encode(switch (request) {
            case ModbusRequest.ReadCoils q ->
                    new ModbusResponse.ReadCoils(CoilValues.of(new boolean[(q.quantity() + 7) / 8 * 8]));
            case ModbusRequest.ReadHoldingRegisters q ->
                    new ModbusResponse.ReadHoldingRegisters(RegisterValues.of(new int[q.quantity()]));
            case ModbusRequest.ReadInputRegisters q ->
                    new ModbusResponse.ReadInputRegisters(RegisterValues.of(new int[q.quantity()]));
            case ModbusRequest.WriteSingleCoil q -> new ModbusResponse.WriteSingleCoil(q.address(), q.on());
            case ModbusRequest.WriteMultipleRegisters q ->
                    new ModbusResponse.WriteMultipleRegisters(q.address(), q.values().size());
            case ModbusRequest.WriteMultipleCoils q ->
                    new ModbusResponse.WriteMultipleCoils(q.address(), q.values().size());
            case ModbusRequest.MaskWriteRegister q ->
                    new ModbusResponse.MaskWriteRegister(q.address(), q.andMask(), q.orMask());
            case ModbusRequest.ReadFileRecord q ->
                    new ModbusResponse.ReadFileRecord(List.of(RegisterValues.of(0, 0)));
            case ModbusRequest.ReadDeviceIdentification q -> new ModbusResponse.ReadDeviceIdentification(
                    q.accessCode(), new DeviceIdentification(0x81, false, 0, List.of(
                            new DeviceIdentification.DeviceObject(0, DataBytes.of((byte) 'a')))));
            default -> new ModbusResponse.ReadFifoQueue(RegisterValues.of(1));
        });
    }

    /** A server that answers with a correct, mutated, split, late, repeated or missing response, or hangs up. */
    private static final class Hostile implements AutoCloseable {

        private final ServerSocket server = new ServerSocket(0, 16, InetAddress.getLoopbackAddress());
        private final Random random;

        private final ModbusTls tls;

        Hostile(Random random, ModbusTls tls) throws IOException {
            this.random = random;
            this.tls = tls;
            Thread.ofVirtual().start(() -> {
                try {
                    while (true) {
                        Socket socket = server.accept();
                        Thread.ofVirtual().start(() -> serve(socket));
                    }
                } catch (IOException closed) {
                    // The campaign ended.
                }
            });
        }

        int port() {
            return server.getLocalPort();
        }

        private void serve(Socket raw) {
            try (raw; Socket socket = secured(raw)) {
                MbapStream stream = new MbapStream(socket, Duration.ofSeconds(30), Duration.ofSeconds(10));
                OutputStream out = socket.getOutputStream();
                for (Mbap.Frame frame = stream.next(); frame != null; frame = stream.next()) {
                    answer(frame, out, tls == null ? null : raw);
                }
            } catch (IOException | RuntimeException closed) {
                // The client closed, or a mutation made the request impossible to answer.
            }
        }

        private Socket secured(Socket raw) throws IOException {
            if (tls == null) {
                return raw;
            }
            SSLSocket socket = (SSLSocket) tls.context().getSocketFactory()
                    .createSocket(raw, null, raw.getPort(), true);
            socket.setUseClientMode(false);
            socket.setSSLParameters(tls.parameters(false));
            return socket;
        }

        /** Answers on the session; {@code under} is the socket below TLS, or null without TLS. */
        private synchronized void answer(Mbap.Frame frame, OutputStream out, Socket under) throws IOException {
            byte[] pdu = correct(PduCodec.decodeRequest(frame.pdu().toByteArray()));
            int choice = random.nextInt(100);
            if (choice < 2) {
                throw new IOException("hang up");
            }
            if (choice < 4) {
                return;
            }
            if (choice < 30) {
                pdu = Campaign.mutate(random, pdu);
            }
            pdu = Arrays.copyOf(pdu, Math.max(1, Math.min(pdu.length, 253)));
            byte[] bytes = Mbap.encode(frame.header().transactionId(), frame.header().unitId(), pdu);
            if (choice >= 30 && choice < 50) {
                bytes = Campaign.mutate(random, bytes);
            }
            if (under != null && choice >= 90 && choice < 92) {
                under.getOutputStream().write(Campaign.mutate(random, bytes));
                under.getOutputStream().flush();
            }
            if (choice >= 50 && choice < 55) {
                int half = random.nextInt(bytes.length);
                out.write(bytes, 0, half);
                out.flush();
                Thread.yield();
                out.write(bytes, half, bytes.length - half);
            } else {
                out.write(bytes);
                if (choice == 55) {
                    out.write(bytes);
                }
            }
            out.flush();
        }

        @Override
        public void close() throws IOException {
            server.close();
        }
    }
}
