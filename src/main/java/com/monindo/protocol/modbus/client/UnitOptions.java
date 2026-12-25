package com.monindo.protocol.modbus.client;

import java.time.Duration;
import java.util.Collections;
import java.util.EnumSet;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;

/**
 * The settings of one unit of a client. On a line with several slaves, each slave can have its own time limit, retries,
 * tolerances and write functions. A setting that is not set comes from the {@link ModbusClient.Builder}.
 *
 * {@snippet class=JavadocSnippetsTest region=unit-options}
 *
 * <p>An instance is immutable and thread-safe.
 *
 * @see ModbusClient#unit(com.monindo.protocol.modbus.UnitId, UnitOptions)
 */
public final class UnitOptions {

    /** No setting of its own: all settings come from the client. */
    public static final UnitOptions DEFAULT = builder().build();

    private final Duration responseTimeout;
    private final Integer readRetries;
    private final Set<ClientTolerance> tolerances;
    private final Boolean maskWrite;
    private final RegisterWrites registerWrites;

    private UnitOptions(Builder b) {
        this.responseTimeout = b.responseTimeout;
        this.readRetries = b.readRetries;
        this.tolerances = b.tolerances;
        this.maskWrite = b.maskWrite;
        this.registerWrites = b.registerWrites;
    }

    /**
     * Starts options without any setting.
     *
     * @return a new builder
     */
    public static Builder builder() {
        return new Builder();
    }

    /**
     * Gives the response time limit.
     *
     * @return the limit, or empty if it comes from the client
     */
    public Optional<Duration> responseTimeout() {
        return Optional.ofNullable(responseTimeout);
    }

    /**
     * Gives the number of read retries.
     *
     * @return 0 to 5, or empty if it comes from the client
     */
    public OptionalInt readRetries() {
        return readRetries == null ? OptionalInt.empty() : OptionalInt.of(readRetries);
    }

    /**
     * Gives the faults to accept.
     *
     * @return an unmodifiable set, or empty if it comes from the client
     */
    public Optional<Set<ClientTolerance>> tolerances() {
        return Optional.ofNullable(tolerances);
    }

    /**
     * Tells if a bit of a register can be written with function 22.
     *
     * @return the permission, or empty if it comes from the client
     */
    public Optional<Boolean> maskWrite() {
        return Optional.ofNullable(maskWrite);
    }

    /**
     * Gives the functions that write the registers of a point.
     *
     * @return the functions that the device has, or empty if they come from the client
     */
    public Optional<RegisterWrites> registerWrites() {
        return Optional.ofNullable(registerWrites);
    }

    /** These settings, and those of the client for the rest. */
    Limits over(Limits client) {
        return new Limits(client.requestTimeout(), responseTimeout().orElse(client.responseTimeout()),
                readRetries().orElse(client.readRetries()), tolerances().orElse(client.tolerances()),
                maskWrite().orElse(client.maskWrite()), registerWrites().orElse(client.registerWrites()));
    }

    /**
     * Collects the settings of a unit. A value out of range causes an {@link IllegalArgumentException} at once. A
     * builder is not thread-safe.
     */
    public static final class Builder {

        private Duration responseTimeout;
        private Integer readRetries;
        private Set<ClientTolerance> tolerances;
        private Boolean maskWrite;
        private RegisterWrites registerWrites;

        private Builder() {
        }

        /**
         * Sets how long the unit has to answer, from the end of the send. See
         * {@link ModbusClient.Builder#responseTimeout(Duration)}.
         *
         * @param timeout 1 ms to 1 h
         * @return this builder
         * @throws IllegalArgumentException if the time is out of range
         */
        public Builder responseTimeout(Duration timeout) {
            this.responseTimeout = ModbusClient.Builder.duration(timeout, 1);
            return this;
        }

        /**
         * Sets how many times a read of this unit goes again after a time-out or a lost connection. See
         * {@link ModbusClient.Builder#readRetries(int)}.
         *
         * @param retries 0 to 5
         * @return this builder
         * @throws IllegalArgumentException if the number is out of range
         */
        public Builder readRetries(int retries) {
            this.readRetries = ModbusClient.Builder.range(retries, 0, 5);
            return this;
        }

        /**
         * Accepts faults of this unit. They replace those of the client. See
         * {@link ModbusClient.Builder#tolerate(ClientTolerance...)}.
         *
         * @param faults the faults to accept; none to accept no fault
         * @return this builder
         */
        public Builder tolerate(ClientTolerance... faults) {
            Set<ClientTolerance> chosen = EnumSet.noneOf(ClientTolerance.class);
            Collections.addAll(chosen, faults);
            this.tolerances = Collections.unmodifiableSet(chosen);
            return this;
        }

        /**
         * Permits to write one bit of a register of this unit with function 22. See
         * {@link ModbusClient.Builder#maskWrite(boolean)}.
         *
         * @param permitted {@code true} if the device has function 22
         * @return this builder
         */
        public Builder maskWrite(boolean permitted) {
            this.maskWrite = permitted;
            return this;
        }

        /**
         * Sets the functions that this unit has to write holding registers. See
         * {@link ModbusClient.Builder#registerWrites(RegisterWrites)}.
         *
         * @param functions the functions that the device has
         * @return this builder
         * @throws NullPointerException if the argument is {@code null}
         */
        public Builder registerWrites(RegisterWrites functions) {
            this.registerWrites = Objects.requireNonNull(functions, "functions");
            return this;
        }

        /**
         * Creates the options.
         *
         * @return the options
         */
        public UnitOptions build() {
            return new UnitOptions(this);
        }
    }
}
