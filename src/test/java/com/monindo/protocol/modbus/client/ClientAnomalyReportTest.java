package com.monindo.protocol.modbus.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import com.monindo.protocol.modbus.DecodeException;
import com.monindo.protocol.modbus.DiagnosticEvent;
import com.monindo.protocol.modbus.ModbusProtocolException;
import com.monindo.protocol.modbus.ModbusTimeoutException;
import com.monindo.protocol.modbus.UnitId;
import com.monindo.protocol.modbus.anomaly.AnomalyLog;
import com.monindo.protocol.modbus.anomaly.AnomalyReplay;
import com.monindo.protocol.modbus.anomaly.AnomalyReport;
import com.monindo.protocol.modbus.codec.Mbap;
import com.monindo.protocol.modbus.codec.RtuFramer;
import com.monindo.protocol.modbus.kb.Requirement;
import com.monindo.protocol.modbus.serial.SerialMode;
import com.monindo.protocol.modbus.serial.SerialSettings;
import com.monindo.protocol.modbus.support.PipeChannel;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/** With {@code anomalyReports(true)}, each refused answer gives one report line that replays to the same refusal. */
@Timeout(60)
@Tag("security")
@Requirement("SEC-LOG-002")
class ClientAnomalyReportTest {

    private static final UnitId UNIT = new UnitId(1);

    private final List<DiagnosticEvent> events = new CopyOnWriteArrayList<>();

    private ModbusClient client(ScriptedServer server, boolean reports, ClientTolerance... flags) throws Exception {
        ModbusClient client = ModbusClient.tcp("127.0.0.1", server.port()).requestTimeout(Duration.ofSeconds(2))
                .tolerate(flags).listener(events::add).anomalyReports(reports).build();
        get(client.connect());
        return client;
    }

    private static <T> T get(CompletionStage<T> stage) throws Exception {
        return stage.toCompletableFuture().get(20, TimeUnit.SECONDS);
    }

    private static Throwable failure(CompletionStage<?> stage) {
        return catchThrowableOfType(ExecutionException.class, () -> get(stage)).getCause();
    }

    private static byte[] hex(String text) {
        return HexFormat.of().parseHex(text.replace(" ", ""));
    }

    /** Replays the report as the regression fixtures of this repository do. */
    private static AnomalyReplay.Outcome replay(AnomalyReport report) {
        return AnomalyReplay.replay(report, AnomalyRegressionTest::refusal);
    }

    private String eventDetail(DiagnosticEvent.Type type) throws InterruptedException {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (System.nanoTime() < end) {
            for (DiagnosticEvent e : events) {
                if (e.type() == type) {
                    return e.detail();
                }
            }
            Thread.sleep(10);
        }
        throw new AssertionError("no " + type + " event in " + events);
    }

    @Test
    void aResponseThatDoesNotDecodeIsReportedWithItsRequest() throws Exception {
        try (ScriptedServer server = new ScriptedServer(); AnomalyLog log = AnomalyLog.capture();
                ModbusClient client = client(server, true)) {
            var read = client.readHoldingRegisters(UNIT, 0, 2);
            server.next().reply("03 03 000100".replace(" ", ""));
            Throwable failure = failure(read);
            AnomalyReport report = log.report(0);
            assertThat(failure).isInstanceOf(DecodeException.class)
                    .hasMessageContaining("(report " + report.id() + ")");
            assertThat(((DecodeException) failure).reason()).isEqualTo(DecodeException.Reason.LENGTH_MISMATCH);
            assertThat(eventDetail(DiagnosticEvent.Type.MALFORMED_FRAME)).endsWith("(report " + report.id() + ")");
            assertThat(log.line(0)).contains("https://github.com/monindo/modbus-java-client/issues/new?",
                    "\"peer\":{\"address\":\"192.0.2.10:" + server.port() + "\"}").doesNotContain("127.0.0.1");
            assertThat(report.role()).isEqualTo("client");
            assertThat(report.transport()).isEqualTo("tcp");
            assertThat(report.event().stage()).isEqualTo("pdu");
            assertThat(report.event().unit()).hasValue(1);
            assertThat(report.request().orElseThrow().octets()).isEqualTo(hex("03 0000 0002"));
            assertThat(report.frameAtFault().octets()).isEqualTo(hex("03 03 000100"));
            assertThat(AnomalyReplay.describe(replay(report))).startsWith("refused at stage pdu, reason LENGTH_MISMATCH");
        }
    }

    @Test
    void aResponseThatDoesNotAnswerItsRequestIsReportedAtTheExchange() throws Exception {
        try (ScriptedServer server = new ScriptedServer(); AnomalyLog log = AnomalyLog.capture();
                ModbusClient client = client(server, true)) {
            var surplus = client.readHoldingRegisters(UNIT, 0, 1);
            server.next().reply("030400070008");
            AnomalyReport first = log.report(0);
            assertThat(failure(surplus)).isInstanceOf(ModbusProtocolException.class)
                    .hasMessageContaining("(report " + first.id() + ") [refused by strict mode");
            assertThat(first.event().stage()).isEqualTo("exchange");
            assertThat(replay(first)).isInstanceOf(AnomalyReplay.Outcome.Refused.class)
                    .extracting(AnomalyReplay.Outcome::stage).isEqualTo("exchange");
            var echo = client.writeSingleRegister(UNIT, 5, 7);
            server.next().reply("0600060007");
            AnomalyReport second = log.report(1);
            assertThat(failure(echo)).isInstanceOf(ModbusProtocolException.class)
                    .hasMessage("the response does not agree with the request (report " + second.id() + ")");
            assertThat(replay(second).stage()).isEqualTo("exchange");
            var padded = client.readHoldingRegisters(UNIT, 0, 1);
            server.next().reply("0302000700");
            AnomalyReport third = log.report(2);
            assertThat(failure(padded)).hasMessageContaining("(report " + third.id() + ") [refused by strict mode");
            assertThat(third.event().reason()).contains("TRAILING_BYTES");
            assertThat(replay(third)).isInstanceOf(AnomalyReplay.Outcome.Refused.class);
        }
    }

    @Test
    void mbapFaultsAreReportedWithTheWholeUnit() throws Exception {
        try (ScriptedServer server = new ScriptedServer(); AnomalyLog log = AnomalyLog.capture();
                ModbusClient client = client(server, true)) {
            var otherUnit = client.readHoldingRegisters(UNIT, 0, 1);
            ScriptedServer.Received request = server.next();
            request.send(Mbap.encode(request.id(), new UnitId(9), hex("03020007")));
            AnomalyReport unit = log.report(0);
            assertThat(failure(otherUnit)).hasMessageContaining("(report " + unit.id() + ")");
            assertThat(unit.frameAtFault().layer()).isEqualTo("mbap");
            assertThat(AnomalyReplay.describe(replay(unit)))
                    .isEqualTo("refused at stage exchange: the reply is from unit 9, not 1");
            var otherProtocol = client.readHoldingRegisters(UNIT, 0, 1);
            request = server.next();
            byte[] adu = Mbap.encode(request.id(), UNIT, hex("03020007"));
            adu[3] = 7;
            request.send(adu);
            AnomalyReport protocol = log.report(1);
            assertThat(failure(otherProtocol)).isInstanceOf(ModbusTimeoutException.class)
                    .hasMessageContaining("protocol id is not 0 (report " + protocol.id() + ")");
            assertThat(protocol.signature()).startsWith("mbap/UNEXPECTED_REPLY/read-holding-registers/");
            assertThat(replay(protocol).stage()).isEqualTo("mbap");
            var lost = client.readHoldingRegisters(UNIT, 0, 1);
            server.next().send(hex("0001 0000 ffff 01"));
            AnomalyReport header = log.report(2);
            assertThat(header.frames()).hasSize(1);
            assertThat(header.frameAtFault().octets()).isEqualTo(hex("0001 0000 ffff 01"));
            assertThat(header.event().unit()).isEmpty();
            assertThat(failure(lost)).isNotNull();
        }
    }

    @Test
    void theDeviceIdentificationThatTheApplicationReadNamesTheDevice() throws Exception {
        try (ScriptedServer server = new ScriptedServer(); AnomalyLog log = AnomalyLog.capture();
                ModbusClient client = client(server, true)) {
            var identification = client.readDeviceIdentification(UNIT, 1, 0);
            server.next().reply("2b0e0101000003" + "0004" + "41434d45" + "01025831" + "0203312e30");
            get(identification);
            var model = client.readDeviceIdentification(UNIT, 4, 1);
            server.next().reply("2b0e0401000001" + "01025832");
            get(model);
            var read = client.readHoldingRegisters(UNIT, 0, 2);
            server.next().reply("03030001");
            failure(read);
            assertThat(log.line(0)).contains("\"vendorName\":\"ACME\"", "\"productCode\":\"X2\"",
                    "\"revision\":\"1.0\"");
            AnomalyLog.parse(log.line(0));
        }
    }

    @Test
    void reportsAreOffByDefault() throws Exception {
        try (ScriptedServer server = new ScriptedServer(); AnomalyLog log = AnomalyLog.capture();
                ModbusClient client = client(server, false)) {
            var read = client.readHoldingRegisters(UNIT, 0, 2);
            server.next().reply("0303000100");
            assertThat(failure(read)).isInstanceOf(DecodeException.class).message().doesNotContain("(report");
            assertThat(eventDetail(DiagnosticEvent.Type.MALFORMED_FRAME)).doesNotContain("(report");
            Thread.sleep(100);
            assertThat(log.lines()).isEmpty();
        }
    }

    @Test
    void aSerialLineIsReportedWithoutAnAddress() throws Exception {
        PipeChannel[] line = PipeChannel.pair();
        try (AnomalyLog log = AnomalyLog.capture();
                ModbusClient client = ModbusClient.serial(() -> line[0], SerialMode.RTU, SerialSettings.DEFAULT)
                        .requestTimeout(Duration.ofSeconds(5)).anomalyReports(true).build()) {
            get(client.connect());
            var read = client.readHoldingRegisters(UNIT, 0, 2);
            line[1].read(new byte[64], 0, 64, Duration.ofSeconds(5));
            line[1].write(RtuFramer.encode(UNIT, hex("03 03 000100")));
            failure(read);
            AnomalyReport report = log.report(0);
            assertThat(report.transport()).isEqualTo("rtu");
            assertThat(log.line(0)).contains("\"address\":\"serial\"");
            assertThat(replay(report).stage()).isEqualTo("pdu");
        }
    }
}
