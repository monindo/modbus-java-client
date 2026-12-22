package com.monindo.protocol.modbus.client.poll;

import com.monindo.protocol.modbus.ModbusException;
import com.monindo.protocol.modbus.points.Point;
import com.monindo.protocol.modbus.points.PointValue;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;

/**
 * The result of one read of one point: a value or a failure, never both. Instances are immutable.
 *
 * @param point   the point
 * @param time    when the answer or the failure arrived, from the system clock
 * @param value   the value, if the read succeeded
 * @param failure why the read failed, if it did; the failures are those of
 *                {@link com.monindo.protocol.modbus.client.ModbusClient}
 */
public record Sample(Point point, Instant time, Optional<PointValue> value, Optional<ModbusException> failure) {

    /**
     * Checks that there is a value or a failure.
     *
     * @throws IllegalArgumentException if there are both, or none
     */
    public Sample {
        Objects.requireNonNull(point, "point");
        Objects.requireNonNull(time, "time");
        if (value.isPresent() == failure.isPresent()) {
            throw new IllegalArgumentException("a sample has a value or a failure");
        }
    }
}
