package com.monindo.protocol.modbus.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import com.monindo.protocol.modbus.CoilValues;
import com.monindo.protocol.modbus.DataBytes;
import com.monindo.protocol.modbus.DeviceIdentification;
import com.monindo.protocol.modbus.ExceptionCode;
import com.monindo.protocol.modbus.FileRecord;
import com.monindo.protocol.modbus.FileReference;
import com.monindo.protocol.modbus.FunctionCode;
import com.monindo.protocol.modbus.ModbusExceptionResponse;
import com.monindo.protocol.modbus.ModbusProtocolException;
import com.monindo.protocol.modbus.RegisterValues;
import com.monindo.protocol.modbus.codec.ModbusRequest;
import com.monindo.protocol.modbus.codec.ModbusResponse;
import com.monindo.protocol.modbus.kb.Requirement;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** Every kind of request with its correct answer, and each way an answer can disagree with it. */
@Tag("security")
@Requirement("SEC-MATCH-001")
class RepliesTest {

    private static final DataBytes TWO = DataBytes.of((byte) 1, (byte) 2);
    private static final FunctionCode CUSTOM = new FunctionCode(65);
    private static final FileReference REFERENCE = new FileReference(1, 0, 2);
    private static final FileRecord RECORD = new FileRecord(1, 0, RegisterValues.of(5, 6));

    private static Map<ModbusRequest, ModbusResponse> correct() {
        Map<ModbusRequest, ModbusResponse> pairs = new LinkedHashMap<>();
        pairs.put(new ModbusRequest.ReadCoils(0, 3), new ModbusResponse.ReadCoils(coils(8)));
        pairs.put(new ModbusRequest.ReadDiscreteInputs(0, 3), new ModbusResponse.ReadDiscreteInputs(coils(8)));
        pairs.put(new ModbusRequest.ReadHoldingRegisters(0, 2), new ModbusResponse.ReadHoldingRegisters(regs(2)));
        pairs.put(new ModbusRequest.ReadInputRegisters(0, 2), new ModbusResponse.ReadInputRegisters(regs(2)));
        pairs.put(new ModbusRequest.WriteSingleCoil(4, true), new ModbusResponse.WriteSingleCoil(4, true));
        pairs.put(new ModbusRequest.WriteSingleRegister(4, 7), new ModbusResponse.WriteSingleRegister(4, 7));
        pairs.put(new ModbusRequest.WriteMultipleCoils(4, coils(3)), new ModbusResponse.WriteMultipleCoils(4, 3));
        pairs.put(new ModbusRequest.WriteMultipleRegisters(4, regs(3)),
                new ModbusResponse.WriteMultipleRegisters(4, 3));
        pairs.put(new ModbusRequest.MaskWriteRegister(4, 1, 2), new ModbusResponse.MaskWriteRegister(4, 1, 2));
        pairs.put(new ModbusRequest.ReadWriteMultipleRegisters(0, 2, 9, regs(1)),
                new ModbusResponse.ReadWriteMultipleRegisters(regs(2)));
        pairs.put(new ModbusRequest.Diagnostics(0, TWO), new ModbusResponse.Diagnostics(0, TWO));
        pairs.put(new ModbusRequest.ReadFileRecord(List.of(REFERENCE)),
                new ModbusResponse.ReadFileRecord(List.of(regs(2))));
        pairs.put(new ModbusRequest.WriteFileRecord(List.of(RECORD)),
                new ModbusResponse.WriteFileRecord(List.of(RECORD)));
        pairs.put(new ModbusRequest.ReadDeviceIdentification(1, 0),
                new ModbusResponse.ReadDeviceIdentification(1, identification()));
        pairs.put(new ModbusRequest.EncapsulatedInterface(13, TWO),
                new ModbusResponse.EncapsulatedInterface(13, TWO));
        pairs.put(new ModbusRequest.ReadExceptionStatus(), new ModbusResponse.ReadExceptionStatus(1));
        pairs.put(new ModbusRequest.GetCommEventCounter(), new ModbusResponse.GetCommEventCounter(0, 1));
        pairs.put(new ModbusRequest.GetCommEventLog(), new ModbusResponse.GetCommEventLog(0, 1, 1, TWO));
        pairs.put(new ModbusRequest.ReportServerId(), new ModbusResponse.ReportServerId(TWO));
        pairs.put(new ModbusRequest.ReadFifoQueue(3), new ModbusResponse.ReadFifoQueue(regs(1)));
        pairs.put(new ModbusRequest.Raw(CUSTOM, TWO), new ModbusResponse.Raw(CUSTOM, TWO));
        return pairs;
    }

    @Test
    void eachCorrectAnswerNeedsNoTolerance() {
        correct().forEach((request, response) -> {
            Replies.Verdict verdict = Replies.check(request, response, Set.of());
            assertThat(verdict.tolerance()).as("%s", request).isNull();
            assertThat(verdict.response()).as("%s", request).isNotNull();
        });
    }

    @Test
    void theAnswerOfAnotherFunctionIsAlwaysRefused() {
        correct().keySet().forEach(request -> {
            ModbusResponse other = request instanceof ModbusRequest.ReportServerId
                    ? new ModbusResponse.ReadExceptionStatus(0) : new ModbusResponse.ReportServerId(TWO);
            assertThatExceptionOfType(ModbusProtocolException.class).as("%s", request)
                    .isThrownBy(() -> Replies.check(request, other, EnumSet.allOf(ClientTolerance.class)));
        });
    }

    @Test
    void anExceptionResponseIsAFailureOfItsOwn() {
        assertThatExceptionOfType(ModbusExceptionResponse.class).isThrownBy(() -> Replies.check(
                new ModbusRequest.ReadFifoQueue(0),
                new ModbusResponse.Failure(new FunctionCode(24), new ExceptionCode(2)), Set.of()));
    }

    @Test
    void whatNoToleranceAccepts() {
        refused(new ModbusRequest.ReadCoils(0, 9), new ModbusResponse.ReadCoils(coils(8)));
        refused(new ModbusRequest.ReadDiscreteInputs(0, 9), new ModbusResponse.ReadDiscreteInputs(coils(8)));
        refused(new ModbusRequest.ReadHoldingRegisters(0, 2), new ModbusResponse.ReadHoldingRegisters(regs(1)));
        refused(new ModbusRequest.ReadInputRegisters(0, 2), new ModbusResponse.ReadInputRegisters(regs(1)));
        refused(new ModbusRequest.ReadWriteMultipleRegisters(0, 2, 9, regs(1)),
                new ModbusResponse.ReadWriteMultipleRegisters(regs(1)));
        refused(new ModbusRequest.WriteSingleCoil(4, true), new ModbusResponse.WriteSingleCoil(5, true));
        refused(new ModbusRequest.WriteSingleRegister(4, 7), new ModbusResponse.WriteSingleRegister(5, 7));
        refused(new ModbusRequest.WriteMultipleCoils(4, coils(3)), new ModbusResponse.WriteMultipleCoils(5, 3));
        refused(new ModbusRequest.WriteMultipleRegisters(4, regs(3)),
                new ModbusResponse.WriteMultipleRegisters(5, 3));
        refused(new ModbusRequest.MaskWriteRegister(4, 1, 2), new ModbusResponse.MaskWriteRegister(5, 1, 2));
        refused(new ModbusRequest.Diagnostics(0, TWO), new ModbusResponse.Diagnostics(1, TWO));
        refused(new ModbusRequest.Diagnostics(0, TWO),
                new ModbusResponse.Diagnostics(0, DataBytes.of((byte) 9, (byte) 9)));
        refused(new ModbusRequest.ReadFileRecord(List.of(REFERENCE)),
                new ModbusResponse.ReadFileRecord(List.of(regs(1))));
        refused(new ModbusRequest.ReadFileRecord(List.of(REFERENCE)),
                new ModbusResponse.ReadFileRecord(List.of(regs(2), regs(2))));
        refused(new ModbusRequest.WriteFileRecord(List.of(RECORD)),
                new ModbusResponse.WriteFileRecord(List.of(new FileRecord(2, 0, regs(2)))));
        refused(new ModbusRequest.ReadDeviceIdentification(2, 0),
                new ModbusResponse.ReadDeviceIdentification(1, identification()));
        refused(new ModbusRequest.EncapsulatedInterface(13, TWO),
                new ModbusResponse.EncapsulatedInterface(15, TWO));
        refused(new ModbusRequest.Raw(CUSTOM, TWO), new ModbusResponse.Raw(new FunctionCode(66), TWO));
    }

    /** A diagnostics answer with another sub-function than 00 can carry other data: a counter, for example. */
    @Test
    void aCounterAnswerCarriesItsOwnData() {
        assertThat(Replies.check(new ModbusRequest.Diagnostics(11, DataBytes.of((byte) 0, (byte) 0)),
                new ModbusResponse.Diagnostics(11, TWO), Set.of()).response()).isNotNull();
    }

    @Test
    void anotherValueAtTheRequestedAddressNeedsTheEchoTolerance() {
        needs(ClientTolerance.WRITE_ECHO_MISMATCH, new ModbusRequest.WriteSingleCoil(4, true),
                new ModbusResponse.WriteSingleCoil(4, false));
        needs(ClientTolerance.WRITE_ECHO_MISMATCH, new ModbusRequest.WriteSingleRegister(4, 7),
                new ModbusResponse.WriteSingleRegister(4, 8));
        needs(ClientTolerance.WRITE_ECHO_MISMATCH, new ModbusRequest.WriteMultipleCoils(4, coils(3)),
                new ModbusResponse.WriteMultipleCoils(4, 2));
        needs(ClientTolerance.WRITE_ECHO_MISMATCH, new ModbusRequest.WriteMultipleRegisters(4, regs(3)),
                new ModbusResponse.WriteMultipleRegisters(4, 2));
        needs(ClientTolerance.WRITE_ECHO_MISMATCH, new ModbusRequest.MaskWriteRegister(4, 1, 2),
                new ModbusResponse.MaskWriteRegister(4, 3, 2));
        needs(ClientTolerance.WRITE_ECHO_MISMATCH, new ModbusRequest.MaskWriteRegister(4, 1, 2),
                new ModbusResponse.MaskWriteRegister(4, 1, 3));
    }

    @Test
    void moreDataThanRequestedNeedsTheSurplusTolerance() {
        needs(ClientTolerance.EXTRA_DATA, new ModbusRequest.ReadCoils(0, 3),
                new ModbusResponse.ReadCoils(coils(16)));
        needs(ClientTolerance.EXTRA_DATA, new ModbusRequest.ReadDiscreteInputs(0, 3),
                new ModbusResponse.ReadDiscreteInputs(coils(16)));
        needs(ClientTolerance.EXTRA_DATA, new ModbusRequest.ReadHoldingRegisters(0, 1),
                new ModbusResponse.ReadHoldingRegisters(regs(2)));
        needs(ClientTolerance.EXTRA_DATA, new ModbusRequest.ReadInputRegisters(0, 1),
                new ModbusResponse.ReadInputRegisters(regs(2)));
        needs(ClientTolerance.EXTRA_DATA, new ModbusRequest.ReadWriteMultipleRegisters(0, 1, 9, regs(1)),
                new ModbusResponse.ReadWriteMultipleRegisters(regs(2)));
    }

    private static void refused(ModbusRequest request, ModbusResponse response) {
        assertThatExceptionOfType(ModbusProtocolException.class).as("%s %s", request, response)
                .isThrownBy(() -> Replies.check(request, response, EnumSet.allOf(ClientTolerance.class)));
    }

    private static void needs(ClientTolerance tolerance, ModbusRequest request, ModbusResponse response) {
        Replies.Verdict strict = Replies.check(request, response, Set.of());
        assertThat(strict.response()).as("%s", response).isNull();
        assertThat(strict.tolerance()).isEqualTo(tolerance);
        Replies.Verdict tolerant = Replies.check(request, response, Set.of(tolerance));
        assertThat(tolerant.response()).as("%s", response).isNotNull();
        assertThat(tolerant.tolerance()).isEqualTo(tolerance);
    }

    private static CoilValues coils(int count) {
        return CoilValues.of(new boolean[count]);
    }

    private static RegisterValues regs(int count) {
        return RegisterValues.of(new int[count]);
    }

    private static DeviceIdentification identification() {
        return new DeviceIdentification(0x81, false, 0,
                List.of(new DeviceIdentification.DeviceObject(0, TWO)));
    }
}
