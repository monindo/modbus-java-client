package com.monindo.protocol.modbus.client;

import com.monindo.protocol.modbus.ModbusException;
import com.monindo.protocol.modbus.RegisterValues;
import com.monindo.protocol.modbus.codec.ModbusRequest;
import com.monindo.protocol.modbus.codec.ModbusResponse;
import com.monindo.protocol.modbus.points.Point;
import com.monindo.protocol.modbus.points.PointValue;
import com.monindo.protocol.modbus.points.PointValueException;
import com.monindo.protocol.modbus.points.Table;
import com.monindo.protocol.modbus.points.ValueType;

/**
 * The write of one point: its request, and how to check it.
 *
 * @param mask the bits of the register that the write changes, or 0 if it writes whole registers or a coil
 */
record PointWrite(Point point, PointValue value, ModbusRequest request, RegisterValues registers, int mask) {

    static PointWrite of(Point point, PointValue value, Limits limits) {
        if (value == null) {
            throw new NullPointerException("value");
        }
        if (!point.table().writable()) {
            throw refused("a client cannot write " + point.table().label());
        }
        if (point.type() == ValueType.BOOL && !(value instanceof PointValue.Bit)) {
            throw new PointValueException(PointValueException.Reason.WRONG_KIND, "a bool takes a bit");
        }
        if (point.table() == Table.COIL) {
            return new PointWrite(point, value, new ModbusRequest.WriteSingleCoil(point.address(), on(value)), null, 0);
        }
        if (point.bit().isPresent()) {
            if (!limits.maskWrite()) {
                throw refused("a bit of a register needs function 22: permit it with maskWrite(true)");
            }
            // The number of the bit is that of the value: the mask goes on the line in the byte order of the point.
            int mask = RegisterValues.builder().putUint16(1 << point.bit().getAsInt(), point.wordOrder()).build().get(0);
            return new PointWrite(point, value, new ModbusRequest.MaskWriteRegister(point.address(), ~mask & 0xFFFF,
                    on(value) ? mask : 0), null, mask);
        }
        RegisterValues registers = point.encode(value);
        RegisterWrites functions = limits.registerWrites();
        if (functions == RegisterWrites.SINGLE_ONLY && registers.size() > 1) {
            // Never several functions 06: in between, the device would hold a part of each value.
            throw refused("a value of " + registers.size() + " registers needs function 16, and "
                    + "registerWrites(SINGLE_ONLY) says that the device does not have it");
        }
        ModbusRequest request = registers.size() == 1 && functions != RegisterWrites.MULTIPLE_ONLY
                ? new ModbusRequest.WriteSingleRegister(point.address(), registers.get(0))
                : new ModbusRequest.WriteMultipleRegisters(point.address(), registers);
        return new PointWrite(point, value, request, registers, 0);
    }

    private static boolean on(PointValue value) {
        return ((PointValue.Bit) value).value();
    }

    private static PointValueException refused(String message) {
        return new PointValueException(PointValueException.Reason.NOT_WRITABLE, message);
    }

    /** The read of the same items, which gives the value of the device or fails. */
    Pending.ReadBack<PointValue> readBack() {
        ModbusRequest read = point.table() == Table.COIL ? new ModbusRequest.ReadCoils(point.address(), 1)
                : new ModbusRequest.ReadHoldingRegisters(point.address(), point.length());
        return new Pending.ReadBack<>(read, this::check, this::notRead);
    }

    private ModbusException notRead(ModbusException cause) {
        return new WriteNotVerifiedException(value, registers, cause);
    }

    private PointValue check(ModbusResponse response) {
        boolean same;
        PointValue held;
        RegisterValues now = null;
        if (response instanceof ModbusResponse.ReadCoils coils) {
            held = point.decode(coils.values().get(0));
            same = held.equals(value);
        } else {
            now = ((ModbusResponse.ReadHoldingRegisters) response).values();
            held = point.decode(now);
            same = mask == 0 ? now.equals(registers) : held.equals(value);
        }
        if (!same) {
            throw new WriteNotVerifiedException("the device confirmed the write, but it holds another value", value,
                    registers, held, now);
        }
        return held;
    }
}
