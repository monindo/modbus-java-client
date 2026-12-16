package com.monindo.protocol.modbus.client;

import static org.assertj.core.api.Assertions.assertThat;

import com.monindo.protocol.modbus.FileReference;
import com.monindo.protocol.modbus.ModbusException;
import com.monindo.protocol.modbus.RegisterValues;
import com.monindo.protocol.modbus.codec.ModbusRequest;
import com.monindo.protocol.modbus.codec.PduCodec;
import com.monindo.protocol.modbus.kb.Requirement;
import java.util.List;
import java.util.Set;
import net.jqwik.api.Arbitraries;
import net.jqwik.api.Arbitrary;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.Provide;
import net.jqwik.api.Tag;

/** Random replies to each kind of request. */
@Tag("security")
class ReplyFuzzProperties {

    @Provide
    Arbitrary<ModbusRequest> requests() {
        return Arbitraries.of(
                new ModbusRequest.ReadCoils(0, 9),
                new ModbusRequest.ReadDiscreteInputs(0, 8),
                new ModbusRequest.ReadHoldingRegisters(0, 2),
                new ModbusRequest.ReadInputRegisters(0, 1),
                new ModbusRequest.WriteSingleCoil(1, true),
                new ModbusRequest.WriteSingleRegister(1, 2),
                new ModbusRequest.MaskWriteRegister(1, 2, 3),
                new ModbusRequest.ReadWriteMultipleRegisters(0, 1, 0, RegisterValues.of(1)),
                new ModbusRequest.ReadFifoQueue(0),
                new ModbusRequest.ReadFileRecord(List.of(new FileReference(1, 0, 1))),
                new ModbusRequest.ReadDeviceIdentification(1, 0),
                new ModbusRequest.GetCommEventLog(),
                new ModbusRequest.ReportServerId());
    }

    @Provide
    Arbitrary<byte[]> bodies() {
        return Arbitraries.oneOf(
                Arbitraries.bytes().array(byte[].class).ofMaxSize(252),
                Arbitraries.of((byte) 0, (byte) 1, (byte) 2, (byte) 3, (byte) 4, (byte) 6, (byte) 14)
                        .array(byte[].class).ofMaxSize(10));
    }

    @Property(seed = "20261213", tries = 20_000)
    @Requirement({"SEC-MATCH-001", "SEC-DEC-003"})
    void aReplyIsTakenOrRefusedWithAModbusFailure(@ForAll("requests") ModbusRequest request,
            @ForAll("bodies") byte[] body, @ForAll boolean exception) {
        byte[] pdu = new byte[body.length + 1];
        pdu[0] = (byte) (request.functionCode().value() | (exception ? 0x80 : 0));
        System.arraycopy(body, 0, pdu, 1, body.length);
        try {
            Replies.Verdict verdict = Replies.check(request, PduCodec.decodeResponse(pdu, request.functionCode()),
                    Set.of());
            // Strict: a response is given only when it needs no tolerance.
            assertThat(verdict.response() == null).isEqualTo(verdict.tolerance() != null);
        } catch (ModbusException refused) {
            assertThat(refused.getMessage()).isNotBlank();
        }
    }
}
