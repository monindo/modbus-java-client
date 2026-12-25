package com.monindo.protocol.modbus.client;

import com.monindo.protocol.modbus.ModbusException;
import java.util.Optional;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;

/**
 * A fault of a server that the client can accept. The client is strict by default: it accepts none of them. Set a
 * tolerance with {@link ModbusClient.Builder#tolerate} only for a device that has that fault.
 *
 * <p>You do not need to guess the flag. When the client refuses a fault that a tolerance accepts, the log line of the
 * logger {@code com.monindo.protocol.modbus} says {@code refused by strict mode} and gives the flag to add. The
 * exception of the failed request says the same, and {@link #accepting(Throwable)} gives the flag from it.
 *
 * {@snippet class=JavadocSnippetsTest region=tolerate}
 *
 * <p>Each use is logged and counted as {@code FAULT_TOLERATED}. No tolerance invents data, and none accepts another
 * function code, another address or too little data.
 *
 * @see ModbusClient.Builder#tolerate(ClientTolerance...)
 */
public enum ClientTolerance {

    /** Accepts a Modbus TCP response with another unit id than the request. Some gateways do not copy it. */
    UNIT_ID_MISMATCH,

    /** Accepts a Modbus TCP response whose protocol id is not 0. */
    PROTOCOL_ID,

    /**
     * Accepts a write confirmation with the requested address and another value, mask or quantity. The stage then
     * completes normally, although the device may hold another value. Read the value back if it matters.
     */
    WRITE_ECHO_MISMATCH,

    /** Accepts more coils or registers than requested. The client gives the requested number, from the start. */
    EXTRA_DATA,

    /** Accepts bytes after the end of the response PDU, and ignores them. */
    TRAILING_BYTES;

    /**
     * Gives the tolerance that would accept the fault of a request that failed. Use it to propose the setting to a
     * person. Do not set a tolerance without a person who knows the device.
     *
     * @param failure the failure of an operation; a {@link CompletionException} or an {@link ExecutionException}
     *                around it is removed
     * @return the tolerance, or empty if no tolerance accepts the fault
     */
    public static Optional<ClientTolerance> accepting(Throwable failure) {
        Throwable cause = failure;
        while ((cause instanceof CompletionException || cause instanceof ExecutionException)
                && cause.getCause() != null) {
            cause = cause.getCause();
        }
        if (cause instanceof ModbusException refused) {
            for (ClientTolerance tolerance : values()) {
                if (refused.tolerance().filter(tolerance.name()::equals).isPresent()) {
                    return Optional.of(tolerance);
                }
            }
        }
        return Optional.empty();
    }
}
