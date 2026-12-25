package com.monindo.protocol.modbus.client;

import java.time.Duration;
import java.util.Set;

/**
 * What applies to one request: the settings of its unit, and those of the client for the rest.
 *
 * @param requestTimeout  the limit of an attempt, the time in the queue included
 * @param responseTimeout the limit from the end of the send to the answer, or {@code null} for none
 * @param readRetries     how many times a read goes again
 * @param tolerances      the faults to accept
 * @param maskWrite       if a bit of a register can be written with function 22
 * @param registerWrites  the functions that write the registers of a point
 */
record Limits(Duration requestTimeout, Duration responseTimeout, int readRetries, Set<ClientTolerance> tolerances,
        boolean maskWrite, RegisterWrites registerWrites) {

    Limits {
        tolerances = Set.copyOf(tolerances);
    }

    /** How long the unit can take to answer, as far as the client knows. */
    Duration answerTime() {
        return responseTimeout == null ? requestTimeout : responseTimeout;
    }
}
