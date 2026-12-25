package com.monindo.protocol.modbus.client.poll;

import com.monindo.protocol.modbus.FunctionCode;
import com.monindo.protocol.modbus.UnitId;
import java.util.Objects;

/**
 * The request that read a point, for a diagnosis: several points can share it. An instance is immutable.
 *
 * @param unit     the unit that was asked
 * @param function function 01, 02, 03 or 04
 * @param address  the first address, 0 to 65535
 * @param quantity the number of coils, inputs or registers, 1 to 2000
 */
public record ReadRequest(UnitId unit, FunctionCode function, int address, int quantity) {

    /**
     * Creates the description of a request.
     *
     * @param unit     the unit
     * @param function the function
     * @param address  the first address
     * @param quantity the number of items
     * @throws NullPointerException if the unit or the function is {@code null}
     */
    public ReadRequest {
        Objects.requireNonNull(unit, "unit");
        Objects.requireNonNull(function, "function");
    }
}
