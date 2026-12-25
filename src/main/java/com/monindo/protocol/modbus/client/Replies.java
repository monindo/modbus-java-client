package com.monindo.protocol.modbus.client;

import com.monindo.protocol.modbus.CoilValues;
import com.monindo.protocol.modbus.Delivery;
import com.monindo.protocol.modbus.ModbusExceptionResponse;
import com.monindo.protocol.modbus.ModbusProtocolException;
import com.monindo.protocol.modbus.RegisterValues;
import com.monindo.protocol.modbus.codec.ModbusRequest;
import com.monindo.protocol.modbus.codec.ModbusResponse;
import java.util.Arrays;
import java.util.Set;

/** Checks that a response answers its request. */
final class Replies {

    private Replies() {
    }

    /**
     * The result of a check.
     *
     * @param response  the response to give, or {@code null} if it is refused
     * @param tolerance the tolerance that the response needs, or {@code null} if it is correct
     */
    record Verdict(ModbusResponse response, ClientTolerance tolerance) {
    }

    /**
     * Checks that a response answers its request. The coil answers are cut to the requested number.
     *
     * @throws ModbusExceptionResponse for an exception response
     * @throws ModbusProtocolException if the response does not agree with the request and no tolerance can accept it
     */
    static Verdict check(ModbusRequest request, ModbusResponse response, Set<ClientTolerance> tolerances) {
        if (response instanceof ModbusResponse.Failure failure) {
            throw new ModbusExceptionResponse(failure.functionCode(), failure.exceptionCode());
        }
        ModbusResponse exact = exact(request, response);
        if (exact != null) {
            return new Verdict(exact, null);
        }
        ModbusResponse surplus = withoutSurplus(request, response);
        if (surplus != null) {
            return verdict(surplus, ClientTolerance.EXTRA_DATA, tolerances);
        }
        if (sameAddress(request, response)) {
            return verdict(response, ClientTolerance.WRITE_ECHO_MISMATCH, tolerances);
        }
        throw new ModbusProtocolException("the response does not agree with the request", Delivery.ANSWERED, null);
    }

    private static Verdict verdict(ModbusResponse response, ClientTolerance needed, Set<ClientTolerance> tolerances) {
        return new Verdict(tolerances.contains(needed) ? response : null, needed);
    }

    private static ModbusResponse exact(ModbusRequest request, ModbusResponse response) {
        return switch (request) {
            case ModbusRequest.ReadCoils q when response instanceof ModbusResponse.ReadCoils r ->
                    r.values().size() == bits(q.quantity())
                            ? new ModbusResponse.ReadCoils(cut(r.values(), q.quantity())) : null;
            case ModbusRequest.ReadDiscreteInputs q when response instanceof ModbusResponse.ReadDiscreteInputs r ->
                    r.values().size() == bits(q.quantity())
                            ? new ModbusResponse.ReadDiscreteInputs(cut(r.values(), q.quantity())) : null;
            default -> matches(request, response) ? response : null;
        };
    }

    /** The response cut to the requested number, or {@code null} if it does not hold more than that. */
    private static ModbusResponse withoutSurplus(ModbusRequest request, ModbusResponse response) {
        return switch (request) {
            case ModbusRequest.ReadCoils q when response instanceof ModbusResponse.ReadCoils r
                    && r.values().size() > bits(q.quantity()) ->
                    new ModbusResponse.ReadCoils(cut(r.values(), q.quantity()));
            case ModbusRequest.ReadDiscreteInputs q when response instanceof ModbusResponse.ReadDiscreteInputs r
                    && r.values().size() > bits(q.quantity()) ->
                    new ModbusResponse.ReadDiscreteInputs(cut(r.values(), q.quantity()));
            case ModbusRequest.ReadHoldingRegisters q when response instanceof ModbusResponse.ReadHoldingRegisters r
                    && r.values().size() > q.quantity() ->
                    new ModbusResponse.ReadHoldingRegisters(cut(r.values(), q.quantity()));
            case ModbusRequest.ReadInputRegisters q when response instanceof ModbusResponse.ReadInputRegisters r
                    && r.values().size() > q.quantity() ->
                    new ModbusResponse.ReadInputRegisters(cut(r.values(), q.quantity()));
            case ModbusRequest.ReadWriteMultipleRegisters q
                    when response instanceof ModbusResponse.ReadWriteMultipleRegisters r
                    && r.values().size() > q.readQuantity() ->
                    new ModbusResponse.ReadWriteMultipleRegisters(cut(r.values(), q.readQuantity()));
            default -> null;
        };
    }

    /** Tells if a write confirmation is for the requested address. */
    private static boolean sameAddress(ModbusRequest request, ModbusResponse response) {
        return switch (request) {
            case ModbusRequest.WriteSingleCoil q -> response instanceof ModbusResponse.WriteSingleCoil r
                    && r.address() == q.address();
            case ModbusRequest.WriteSingleRegister q -> response instanceof ModbusResponse.WriteSingleRegister r
                    && r.address() == q.address();
            case ModbusRequest.WriteMultipleCoils q -> response instanceof ModbusResponse.WriteMultipleCoils r
                    && r.address() == q.address();
            case ModbusRequest.WriteMultipleRegisters q ->
                    response instanceof ModbusResponse.WriteMultipleRegisters r && r.address() == q.address();
            case ModbusRequest.MaskWriteRegister q -> response instanceof ModbusResponse.MaskWriteRegister r
                    && r.address() == q.address();
            default -> false;
        };
    }

    private static int bits(int quantity) {
        return (quantity + 7) / 8 * 8;
    }

    private static boolean matches(ModbusRequest request, ModbusResponse response) {
        return switch (request) {
            case ModbusRequest.ReadHoldingRegisters q -> response instanceof ModbusResponse.ReadHoldingRegisters r
                    && r.values().size() == q.quantity();
            case ModbusRequest.ReadInputRegisters q -> response instanceof ModbusResponse.ReadInputRegisters r
                    && r.values().size() == q.quantity();
            case ModbusRequest.WriteSingleCoil q -> response instanceof ModbusResponse.WriteSingleCoil r
                    && r.address() == q.address() && r.on() == q.on();
            case ModbusRequest.WriteSingleRegister q -> response instanceof ModbusResponse.WriteSingleRegister r
                    && r.address() == q.address() && r.value() == q.value();
            case ModbusRequest.WriteMultipleCoils q -> response instanceof ModbusResponse.WriteMultipleCoils r
                    && r.address() == q.address() && r.quantity() == q.values().size();
            case ModbusRequest.WriteMultipleRegisters q -> response instanceof ModbusResponse.WriteMultipleRegisters r
                    && r.address() == q.address() && r.quantity() == q.values().size();
            case ModbusRequest.MaskWriteRegister q -> response instanceof ModbusResponse.MaskWriteRegister r
                    && r.address() == q.address() && r.andMask() == q.andMask() && r.orMask() == q.orMask();
            case ModbusRequest.ReadWriteMultipleRegisters q ->
                    response instanceof ModbusResponse.ReadWriteMultipleRegisters r
                            && r.values().size() == q.readQuantity();
            case ModbusRequest.Diagnostics q -> response instanceof ModbusResponse.Diagnostics r
                    && r.subFunction() == q.subFunction() && (q.subFunction() != 0 || r.data().equals(q.data()));
            case ModbusRequest.ReadFileRecord q -> response instanceof ModbusResponse.ReadFileRecord r
                    && r.records().size() == q.references().size()
                    && Arrays.equals(r.records().stream().mapToInt(v -> v.size()).toArray(),
                            q.references().stream().mapToInt(v -> v.length()).toArray());
            case ModbusRequest.WriteFileRecord q -> response instanceof ModbusResponse.WriteFileRecord r
                    && r.groups().equals(q.groups());
            case ModbusRequest.ReadDeviceIdentification q ->
                    response instanceof ModbusResponse.ReadDeviceIdentification r && r.accessCode() == q.accessCode();
            case ModbusRequest.EncapsulatedInterface q -> response instanceof ModbusResponse.EncapsulatedInterface r
                    && r.meiType() == q.meiType();
            case ModbusRequest.ReadCoils q -> false;
            case ModbusRequest.ReadDiscreteInputs q -> false;
            case ModbusRequest.ReadExceptionStatus q -> response instanceof ModbusResponse.ReadExceptionStatus;
            case ModbusRequest.GetCommEventCounter q -> response instanceof ModbusResponse.GetCommEventCounter;
            case ModbusRequest.GetCommEventLog q -> response instanceof ModbusResponse.GetCommEventLog;
            case ModbusRequest.ReportServerId q -> response instanceof ModbusResponse.ReportServerId;
            case ModbusRequest.ReadFifoQueue q -> response instanceof ModbusResponse.ReadFifoQueue;
            case ModbusRequest.Raw q -> response instanceof ModbusResponse.Raw r
                    && r.functionCode().equals(q.functionCode());
        };
    }

    private static CoilValues cut(CoilValues values, int quantity) {
        return CoilValues.of(Arrays.copyOf(values.toArray(), quantity));
    }

    private static RegisterValues cut(RegisterValues values, int quantity) {
        return RegisterValues.of(Arrays.copyOf(values.toArray(), quantity));
    }
}
