package com.monindo.protocol.modbus.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.monindo.protocol.modbus.DiagnosticEvent;
import com.monindo.protocol.modbus.ModbusException;
import com.monindo.protocol.modbus.RegisterValues;
import com.monindo.protocol.modbus.UnitId;
import com.monindo.protocol.modbus.codec.Mbap;
import com.monindo.protocol.modbus.kb.Requirement;
import com.monindo.protocol.modbus.serial.SerialMode;
import com.monindo.protocol.modbus.serial.SerialSettings;
import com.monindo.protocol.modbus.support.LogCapture;
import java.io.IOException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;
import java.util.function.Function;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/** Each fault is refused by default, with the name of its flag in the log, and accepted with that flag. */
@Timeout(60)
@Tag("security")
class ToleranceTest {

    private static final UnitId UNIT = new UnitId(1);
    private static final BiConsumer<ScriptedServer.Received, String> PLAIN = ScriptedServer.Received::reply;

    private static <T> T get(CompletableFuture<T> stage) throws Exception {
        return stage.get(10, TimeUnit.SECONDS);
    }

    private <T> void check(ClientTolerance flag, Function<ModbusClient, CompletableFuture<T>> call,
            BiConsumer<ScriptedServer.Received, String> answer, String pdu, T expected) throws Exception {
        for (boolean tolerated : new boolean[] {false, true}) {
            try (ScriptedServer server = new ScriptedServer(); LogCapture log = new LogCapture();
                    ModbusClient client = client(server, tolerated ? new ClientTolerance[] {flag}
                            : new ClientTolerance[0])) {
                CompletableFuture<T> stage = call.apply(client);
                answer.accept(server.next(), pdu);
                String name = "ClientTolerance." + flag.name();
                if (tolerated) {
                    assertThat(get(stage)).isEqualTo(expected);
                    assertThat(client.statistics().count(DiagnosticEvent.Type.FAULT_TOLERATED)).isPositive();
                    assertThat(log.lines()).anyMatch(line -> line.contains("accepted by " + name));
                } else {
                    // The developer reads the flag in the log and in the failure of the call.
                    String hint = "[refused by strict mode. To accept it, add .tolerate(" + name + ") to the builder]";
                    assertThatThrownBy(() -> get(stage)).hasCauseInstanceOf(ModbusException.class)
                            .cause().hasMessageContaining(hint);
                    assertThat(log.lines()).anyMatch(line -> line.contains(hint));
                }
            }
        }
    }

    private static ModbusClient client(ScriptedServer server, ClientTolerance... flags) throws Exception {
        ModbusClient client = ModbusClient.tcp("127.0.0.1", server.port()).requestTimeout(Duration.ofSeconds(1))
                .tolerate(flags).build();
        client.connect().toCompletableFuture().get(10, TimeUnit.SECONDS);
        return client;
    }

    private static CompletableFuture<RegisterValues> readOne(ModbusClient client) {
        return client.readHoldingRegisters(UNIT, 0, 1).toCompletableFuture();
    }

    @Test
    @Requirement("SEC-MATCH-001")
    void anotherUnitId() throws Exception {
        check(ClientTolerance.UNIT_ID_MISMATCH, ToleranceTest::readOne,
                (request, pdu) -> request.send(Mbap.encode(request.id(), new UnitId(9),
                        HexFormat.of().parseHex(pdu))), "03020007", RegisterValues.of(7));
    }

    @Test
    void anotherProtocolId() throws Exception {
        check(ClientTolerance.PROTOCOL_ID, ToleranceTest::readOne, (request, pdu) -> {
            byte[] bytes = Mbap.encode(request.id(), UNIT, HexFormat.of().parseHex(pdu));
            bytes[3] = 1;
            request.send(bytes);
        }, "03020007", RegisterValues.of(7));
    }

    @Test
    void anotherValueInAWriteConfirmation() throws Exception {
        check(ClientTolerance.WRITE_ECHO_MISMATCH,
                c -> c.writeSingleRegister(UNIT, 3, 100).toCompletableFuture(), PLAIN, "0600030063", null);
    }

    @Test
    void moreRegistersThanRequested() throws Exception {
        check(ClientTolerance.EXTRA_DATA, ToleranceTest::readOne, PLAIN, "030400070008", RegisterValues.of(7));
    }

    @Test
    void bytesAfterTheResponse() throws Exception {
        check(ClientTolerance.TRAILING_BYTES, ToleranceTest::readOne, PLAIN, "030200070000", RegisterValues.of(7));
    }

    @Test
    void anotherAddressAndTooLittleDataStayRefused() throws Exception {
        try (ScriptedServer server = new ScriptedServer();
                ModbusClient client = client(server, ClientTolerance.values())) {
            CompletableFuture<Void> write = client.writeSingleRegister(UNIT, 3, 100).toCompletableFuture();
            server.next().reply("0600040064");
            assertThatThrownBy(() -> get(write)).hasCauseInstanceOf(ModbusException.class);
            CompletableFuture<RegisterValues> read = client.readHoldingRegisters(UNIT, 0, 2).toCompletableFuture();
            server.next().reply("03020007");
            assertThatThrownBy(() -> get(read)).hasCauseInstanceOf(ModbusException.class);
        }
    }

    @Test
    void theTcpFlagsDoNotApplyToASerialLine() {
        assertThatIllegalStateException().isThrownBy(() -> ModbusClient
                .serial(() -> null, SerialMode.RTU, SerialSettings.DEFAULT)
                .tolerate(ClientTolerance.UNIT_ID_MISMATCH));
    }
}
