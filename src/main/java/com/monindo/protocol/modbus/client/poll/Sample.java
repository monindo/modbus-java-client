package com.monindo.protocol.modbus.client.poll;

import com.monindo.protocol.modbus.ModbusException;
import com.monindo.protocol.modbus.RegisterValues;
import com.monindo.protocol.modbus.points.Point;
import com.monindo.protocol.modbus.points.PointValue;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;

/**
 * The result of one read of one point: a value or a failure, never both. Instances are immutable.
 *
 * @param point     the point
 * @param time      when the answer or the failure arrived, from the system clock
 * @param value     the value, if the read succeeded
 * @param failure   why the read failed, if it did; the failures are those of
 *                  {@link com.monindo.protocol.modbus.client.ModbusClient}
 * @param registers the registers of the point as received; empty for a coil or a discrete input, and if no registers
 *                  arrived
 * @param request   the request that read the point, or empty if there was none
 */
public record Sample(Point point, Instant time, Optional<PointValue> value, Optional<ModbusException> failure,
        Optional<RegisterValues> registers, Optional<ReadRequest> request) {

    /**
     * Checks that there is a value or a failure.
     *
     * @throws IllegalArgumentException if there are both, or none
     */
    public Sample {
        Objects.requireNonNull(point, "point");
        Objects.requireNonNull(time, "time");
        Objects.requireNonNull(registers, "registers");
        Objects.requireNonNull(request, "request");
        if (value.isPresent() == failure.isPresent()) {
            throw new IllegalArgumentException("a sample has a value or a failure");
        }
    }

    /**
     * Creates a result without its registers and its request.
     *
     * @param point   the point
     * @param time    when the answer or the failure arrived
     * @param value   the value, if the read succeeded
     * @param failure why the read failed, if it did
     * @throws IllegalArgumentException if there are both a value and a failure, or none
     */
    public Sample(Point point, Instant time, Optional<PointValue> value, Optional<ModbusException> failure) {
        this(point, time, value, failure, Optional.empty(), Optional.empty());
    }

    /**
     * Tells if there was a request for this point. A {@link ReadPlan} does not ask for the other points of a unit that
     * does not answer: their samples have a failure and were not attempted.
     *
     * @return {@code true} if there is a value or a request
     */
    public boolean attempted() {
        return value.isPresent() || request.isPresent();
    }
}
