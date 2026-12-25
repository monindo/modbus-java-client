package com.monindo.protocol.modbus.client;

import java.time.Duration;
import java.util.Optional;

/**
 * The settings of one serial line of {@link SerialLines}. Each port can have an adapter that needs other times or that
 * has an echo. A setting that is not set comes from the {@code setup} of the {@link SerialLines}, or else from the
 * defaults of the {@link ModbusClient.Builder}.
 *
 * {@snippet class=JavadocSnippetsTest region=line-options}
 *
 * <p>These settings apply to all the devices of the line, so all users of a port need the same values. What differs from
 * one device to the next goes in the {@link UnitOptions}.
 *
 * <p>An instance is immutable and thread-safe.
 *
 * @see SerialLines#join(String, com.monindo.protocol.modbus.serial.SerialMode,
 *      com.monindo.protocol.modbus.serial.SerialSettings, LineOptions)
 */
public final class LineOptions {

    /** No setting of its own: all settings come from the {@code setup} of the {@link SerialLines}. */
    public static final LineOptions DEFAULT = builder().build();

    private final Duration frameSilence;
    private final Duration asciiCharacterTimeout;
    private final Duration turnaroundDelay;
    private final Duration silenceBeforeRequest;
    private final Boolean localEcho;

    private LineOptions(Builder b) {
        this.frameSilence = b.frameSilence;
        this.asciiCharacterTimeout = b.asciiCharacterTimeout;
        this.turnaroundDelay = b.turnaroundDelay;
        this.silenceBeforeRequest = b.silenceBeforeRequest;
        this.localEcho = b.localEcho;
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
     * Gives the silence that ends an incomplete RTU frame.
     *
     * @return 1 ms to 1 h, or empty if it is not set
     */
    public Optional<Duration> frameSilence() {
        return Optional.ofNullable(frameSilence);
    }

    /**
     * Gives the longest time between two characters of an ASCII frame.
     *
     * @return 1 ms to 1 h, or empty if it is not set
     */
    public Optional<Duration> asciiCharacterTimeout() {
        return Optional.ofNullable(asciiCharacterTimeout);
    }

    /**
     * Gives the wait after a broadcast.
     *
     * @return 0 to 1 h, or empty if it is not set
     */
    public Optional<Duration> turnaroundDelay() {
        return Optional.ofNullable(turnaroundDelay);
    }

    /**
     * Gives the shortest silence before a request.
     *
     * @return 0 to 1 h, or empty if it is not set
     */
    public Optional<Duration> silenceBeforeRequest() {
        return Optional.ofNullable(silenceBeforeRequest);
    }

    /**
     * Tells if the serial adapter gives back what the client sends.
     *
     * @return {@code true} for an adapter with an echo, or empty if it is not set
     */
    public Optional<Boolean> localEcho() {
        return Optional.ofNullable(localEcho);
    }

    /** These settings, and those of the setup for the rest. */
    LineSettings over(LineSettings setup) {
        return new LineSettings(frameSilence().orElse(setup.frameSilence()),
                asciiCharacterTimeout().orElse(setup.asciiCharacterTimeout()),
                turnaroundDelay().orElse(setup.turnaroundDelay()),
                silenceBeforeRequest().orElse(setup.silenceBeforeRequest()), localEcho().orElse(setup.localEcho()));
    }

    /**
     * Collects the settings of a line. A value out of range causes an {@link IllegalArgumentException} at once. A
     * builder is not thread-safe.
     */
    public static final class Builder {

        private Duration frameSilence;
        private Duration asciiCharacterTimeout;
        private Duration turnaroundDelay;
        private Duration silenceBeforeRequest;
        private Boolean localEcho;

        private Builder() {
        }

        /**
         * Sets the silence that ends an incomplete RTU frame. Set it above the delays of the USB adapter. It has no
         * effect on an ASCII line. See {@link ModbusClient.Builder#frameSilence(Duration)}.
         *
         * @param silence 1 ms to 1 h
         * @return this builder
         * @throws IllegalArgumentException if the time is out of range
         */
        public Builder frameSilence(Duration silence) {
            this.frameSilence = ModbusClient.Builder.duration(silence, 1);
            return this;
        }

        /**
         * Sets the longest time between two characters of an ASCII frame. It has no effect on an RTU line. See
         * {@link ModbusClient.Builder#asciiCharacterTimeout(Duration)}.
         *
         * @param gap 1 ms to 1 h
         * @return this builder
         * @throws IllegalArgumentException if the time is out of range
         */
        public Builder asciiCharacterTimeout(Duration gap) {
            this.asciiCharacterTimeout = ModbusClient.Builder.duration(gap, 1);
            return this;
        }

        /**
         * Sets the wait after a broadcast, for the slowest slave of the line. See
         * {@link ModbusClient.Builder#turnaroundDelay(Duration)}.
         *
         * @param delay 0 to 1 h
         * @return this builder
         * @throws IllegalArgumentException if the time is out of range
         */
        public Builder turnaroundDelay(Duration delay) {
            this.turnaroundDelay = ModbusClient.Builder.duration(delay, 0);
            return this;
        }

        /**
         * Sets the shortest silence before a request, for a slow transceiver or a noisy line. On an RTU line, the client
         * never uses less than the standard asks for. See
         * {@link ModbusClient.Builder#silenceBeforeRequest(Duration)}.
         *
         * @param silence 0 to 1 h
         * @return this builder
         * @throws IllegalArgumentException if the time is out of range
         */
        public Builder silenceBeforeRequest(Duration silence) {
            this.silenceBeforeRequest = ModbusClient.Builder.duration(silence, 0);
            return this;
        }

        /**
         * Says that the serial adapter gives back what the client sends. With a wrong value, a write to a slave that is
         * absent can look successful, or a good write ends with a time-out: see
         * {@link ModbusClient.Builder#localEcho(boolean)}.
         *
         * @param echo {@code true} if the adapter has an echo
         * @return this builder
         */
        public Builder localEcho(boolean echo) {
            this.localEcho = echo;
            return this;
        }

        /**
         * Creates the options.
         *
         * @return the options
         */
        public LineOptions build() {
            return new LineOptions(this);
        }
    }
}
