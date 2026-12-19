package com.monindo.protocol.modbus.client;

import com.monindo.protocol.modbus.ModbusProtocolException;
import com.monindo.protocol.modbus.anomaly.AnomalyFixtures;
import com.monindo.protocol.modbus.codec.ModbusRequest;
import com.monindo.protocol.modbus.codec.ModbusResponse;
import com.monindo.protocol.modbus.codec.PduCodec;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

/**
 * Every anomaly fixture of this repository ({@code src/test/anomalies}) keeps the outcome that the standard requires.
 * The replay checks each response against its request as the client does. A fixture without an {@code expected}
 * outcome fails and prints what the client does now.
 */
class AnomalyRegressionTest {

    @TestFactory
    Stream<DynamicTest> everyFixtureKeepsItsExpectedOutcome() {
        return AnomalyFixtures.tests(AnomalyRegressionTest::refusal);
    }

    /** The client's check of a response against its request, with the tolerances that a report names. */
    static Optional<String> refusal(byte[] requestPdu, byte[] responsePdu, Set<String> names) {
        ModbusRequest request = PduCodec.decodeRequest(requestPdu);
        ModbusResponse response = PduCodec.decodeResponse(responsePdu, request.functionCode());
        Set<ClientTolerance> tolerances = EnumSet.noneOf(ClientTolerance.class);
        Arrays.stream(ClientTolerance.values()).filter(t -> names.contains(t.name())).forEach(tolerances::add);
        try {
            Replies.Verdict verdict = Replies.check(request, response, tolerances);
            return verdict.response() == null
                    ? Optional.of("refused: needs ClientTolerance." + verdict.tolerance().name()) : Optional.empty();
        } catch (ModbusProtocolException e) {
            return Optional.of(e.getMessage());
        }
    }
}
