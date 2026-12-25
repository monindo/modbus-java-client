package com.monindo.protocol.modbus.client;

import com.monindo.protocol.modbus.Delivery;
import com.monindo.protocol.modbus.ModbusException;
import com.monindo.protocol.modbus.RegisterValues;
import com.monindo.protocol.modbus.points.PointValue;
import java.util.Objects;
import java.util.Optional;

/**
 * The device confirmed a write, but the read-back did not give the written value. {@link #readBack()} tells the two cases
 * apart:
 *
 * <ul>
 *   <li>It has a value: the device holds another value. It can have limited the value, or another client or the device
 *       itself changed it.</li>
 *   <li>It is empty: the read-back failed, and {@link #getCause()} tells why. The value of the device is not known.</li>
 * </ul>
 *
 * <p>In both cases, the write was sent once and confirmed: {@link #delivery()} is {@link Delivery#ANSWERED}.
 *
 * @see ModbusUnit#writeVerified
 */
public final class WriteNotVerifiedException extends ModbusException {

    private static final long serialVersionUID = 1L;

    /** The value of the application. Not serialized. */
    private final transient PointValue written;
    /** The value of the device, or {@code null}. Not serialized. */
    private final transient PointValue readBack;
    /** The registers that were sent, or {@code null}. Not serialized. */
    private final transient RegisterValues writtenRegisters;
    /** The registers that came back, or {@code null}. Not serialized. */
    private final transient RegisterValues readBackRegisters;

    WriteNotVerifiedException(String message, PointValue written, RegisterValues writtenRegisters, PointValue readBack,
            RegisterValues readBackRegisters) {
        super(message, Delivery.ANSWERED, null);
        this.written = written;
        this.writtenRegisters = writtenRegisters;
        this.readBack = readBack;
        this.readBackRegisters = readBackRegisters;
    }

    WriteNotVerifiedException(PointValue written, RegisterValues writtenRegisters, ModbusException cause) {
        super("the device confirmed the write, but the read-back failed: " + cause.getMessage(), Delivery.ANSWERED,
                cause.tolerance().orElse(null));
        this.written = written;
        this.writtenRegisters = writtenRegisters;
        this.readBack = null;
        this.readBackRegisters = null;
        initCause(cause);
    }

    /**
     * Gives the value that the application asked to write.
     *
     * @return the value
     */
    public PointValue written() {
        return Objects.requireNonNull(written, "not kept when the exception was serialized");
    }

    /**
     * Gives the value that the device holds.
     *
     * @return the value that was read back, or empty if the read-back failed
     */
    public Optional<PointValue> readBack() {
        return Optional.ofNullable(readBack);
    }

    /**
     * Gives the registers that were written.
     *
     * @return the registers as sent, or empty for a coil and for one bit of a register
     */
    public Optional<RegisterValues> writtenRegisters() {
        return Optional.ofNullable(writtenRegisters);
    }

    /**
     * Gives the registers that were read back.
     *
     * @return the registers as received, or empty for a coil and if the read-back failed
     */
    public Optional<RegisterValues> readBackRegisters() {
        return Optional.ofNullable(readBackRegisters);
    }
}
