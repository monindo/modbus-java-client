package com.monindo.protocol.modbus.client;

import com.monindo.protocol.modbus.CoilValues;
import com.monindo.protocol.modbus.CommEventCounter;
import com.monindo.protocol.modbus.CommEventLog;
import com.monindo.protocol.modbus.DataBytes;
import com.monindo.protocol.modbus.DeviceIdentification;
import com.monindo.protocol.modbus.DiagnosticListener;
import com.monindo.protocol.modbus.FileRecord;
import com.monindo.protocol.modbus.FileReference;
import com.monindo.protocol.modbus.FunctionCode;
import com.monindo.protocol.modbus.ModbusConnectionException;
import com.monindo.protocol.modbus.RegisterValues;
import com.monindo.protocol.modbus.Statistics;
import com.monindo.protocol.modbus.UnitId;
import com.monindo.protocol.modbus.codec.ModbusRequest;
import com.monindo.protocol.modbus.codec.ModbusResponse;
import com.monindo.protocol.modbus.serial.SerialChannel;
import com.monindo.protocol.modbus.serial.SerialMode;
import com.monindo.protocol.modbus.serial.SerialSettings;
import com.monindo.protocol.modbus.tls.ModbusTls;
import com.monindo.protocol.modbus.transport.Events;
import java.io.IOException;
import java.time.Duration;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * A Modbus client (master). All operations are asynchronous: each returns a stage that completes exactly once, within
 * the request time limit, also after {@link #close()}. To cancel, cancel {@code stage.toCompletableFuture()}.
 *
 * <p>Addresses are PDU addresses, which start at 0. A write is sent once. Only reads are sent again, and only if the
 * builder asks for it. A stage fails with a subclass of {@link com.monindo.protocol.modbus.ModbusException}.
 *
 * <p>The class is thread-safe.
 */
public final class ModbusClient implements AutoCloseable {

    private final Core core;
    private final Link link;
    private final boolean serial;
    private final ScheduledExecutorService ownScheduler;
    private final ExecutorService ownCallbacks;
    private volatile boolean started;

    private ModbusClient(Builder b) {
        ownScheduler = b.scheduler == null ? newScheduler() : null;
        ownCallbacks = b.callbacks == null ? Executors.newThreadPerTaskExecutor(
                Thread.ofVirtual().name("modbus-client-callback-", 0).factory()) : null;
        ScheduledExecutorService scheduler = b.scheduler == null ? ownScheduler : b.scheduler;
        Executor callbacks = b.callbacks == null ? ownCallbacks : b.callbacks;
        Events events = new Events(b.listener);
        core = new Core(events, b.maxPending, b.requestTimeout, b.readRetries, scheduler, callbacks,
                Set.copyOf(b.tolerances));
        serial = b.channels != null;
        link = serial
                ? new SerialClientLink(core, b.channels, b.mode, b.settings, b.frameSilence, b.asciiGap, b.turnaround,
                        b.autoReconnect)
                : new TcpLink(core, b.host, b.port, b.tls, b.connectTimeout, b.requestTimeout, b.reconnectDelay,
                        b.autoReconnect, b.maxInFlight, scheduler);
        core.link(link);
    }

    private static ScheduledExecutorService newScheduler() {
        ScheduledThreadPoolExecutor executor = new ScheduledThreadPoolExecutor(1,
                Thread.ofPlatform().daemon().name("modbus-client-timer").factory());
        executor.setRemoveOnCancelPolicy(true);
        return executor;
    }

    /**
     * Starts a client of a Modbus TCP server. Plain Modbus TCP has no authentication and no encryption.
     *
     * @param host the server
     * @param port the port, usually 502, or 802 with TLS
     * @return a builder
     */
    public static Builder tcp(String host, int port) {
        Builder b = new Builder();
        b.host = Objects.requireNonNull(host, "host");
        if (port < 1 || port > 0xFFFF) {
            throw new IllegalArgumentException("port out of range 1-65535: " + port);
        }
        b.port = port;
        return b;
    }

    /**
     * Starts a client of a Modbus TCP server on the usual port: 502, or 802 once {@link Builder#tls} is set.
     *
     * @param host the server
     * @return a builder
     */
    public static Builder tcp(String host) {
        Builder b = tcp(host, 502);
        b.usualPort = true;
        return b;
    }

    /**
     * Starts a master on a serial line, or on a gateway that carries serial frames. The client takes a new channel
     * from the supplier each time it opens the line.
     *
     * @param channels the source of channels
     * @param mode     RTU or ASCII
     * @param settings the line settings
     * @return a builder
     */
    public static Builder serial(Supplier<? extends SerialChannel> channels, SerialMode mode,
            SerialSettings settings) {
        Builder b = new Builder();
        b.channels = Objects.requireNonNull(channels, "channels");
        b.mode = Objects.requireNonNull(mode, "mode");
        b.settings = Objects.requireNonNull(settings, "settings");
        return b;
    }

    /**
     * Opens the connection or the line. No socket or port is opened before.
     *
     * @return a stage that completes when the connection is open
     */
    public CompletionStage<Void> connect() {
        CompletableFuture<Void> result = new CompletableFuture<>();
        if (core.isClosed()) {
            result.completeExceptionally(new ModbusConnectionException("the client is closed"));
            return result;
        }
        Thread.startVirtualThread(() -> {
            try {
                link.connect();
                started = true;
                result.complete(null);
            } catch (IOException | RuntimeException e) {
                result.completeExceptionally(new ModbusConnectionException("cannot connect"));
            }
        });
        return result;
    }

    /**
     * Tells if the connection or the line is open now.
     *
     * @return {@code true} if it is open
     */
    public boolean isConnected() {
        return link.isConnected();
    }

    /**
     * Gives the counters.
     *
     * @return a copy
     */
    public Statistics statistics() {
        return core.events.statistics();
    }

    /**
     * Read Coils (01).
     *
     * @param unit     the unit
     * @param address  the first coil
     * @param quantity 1 to 2000
     * @return the coils
     */
    public CompletionStage<CoilValues> readCoils(UnitId unit, int address, int quantity) {
        return read(unit, new ModbusRequest.ReadCoils(address, quantity),
                r -> ((ModbusResponse.ReadCoils) r).values());
    }

    /**
     * Read Discrete Inputs (02).
     *
     * @param unit     the unit
     * @param address  the first input
     * @param quantity 1 to 2000
     * @return the inputs
     */
    public CompletionStage<CoilValues> readDiscreteInputs(UnitId unit, int address, int quantity) {
        return read(unit, new ModbusRequest.ReadDiscreteInputs(address, quantity),
                r -> ((ModbusResponse.ReadDiscreteInputs) r).values());
    }

    /**
     * Read Holding Registers (03).
     *
     * @param unit     the unit
     * @param address  the first register
     * @param quantity 1 to 125
     * @return the registers
     */
    public CompletionStage<RegisterValues> readHoldingRegisters(UnitId unit, int address, int quantity) {
        return read(unit, new ModbusRequest.ReadHoldingRegisters(address, quantity),
                r -> ((ModbusResponse.ReadHoldingRegisters) r).values());
    }

    /**
     * Read Input Registers (04).
     *
     * @param unit     the unit
     * @param address  the first register
     * @param quantity 1 to 125
     * @return the registers
     */
    public CompletionStage<RegisterValues> readInputRegisters(UnitId unit, int address, int quantity) {
        return read(unit, new ModbusRequest.ReadInputRegisters(address, quantity),
                r -> ((ModbusResponse.ReadInputRegisters) r).values());
    }

    /**
     * Write Single Coil (05).
     *
     * @param unit    the unit
     * @param address the coil
     * @param on      the new state
     * @return a stage that completes when the server confirms
     */
    public CompletionStage<Void> writeSingleCoil(UnitId unit, int address, boolean on) {
        return write(unit, new ModbusRequest.WriteSingleCoil(address, on));
    }

    /**
     * Write Single Register (06).
     *
     * @param unit    the unit
     * @param address the register
     * @param value   0 to 65535
     * @return a stage that completes when the server confirms
     */
    public CompletionStage<Void> writeSingleRegister(UnitId unit, int address, int value) {
        return write(unit, new ModbusRequest.WriteSingleRegister(address, value));
    }

    /**
     * Write Multiple Coils (15).
     *
     * @param unit    the unit
     * @param address the first coil
     * @param values  1 to 1968 coils
     * @return a stage that completes when the server confirms
     */
    public CompletionStage<Void> writeMultipleCoils(UnitId unit, int address, CoilValues values) {
        return write(unit, new ModbusRequest.WriteMultipleCoils(address, values));
    }

    /**
     * Write Multiple Registers (16).
     *
     * @param unit    the unit
     * @param address the first register
     * @param values  1 to 123 registers
     * @return a stage that completes when the server confirms
     */
    public CompletionStage<Void> writeMultipleRegisters(UnitId unit, int address, RegisterValues values) {
        return write(unit, new ModbusRequest.WriteMultipleRegisters(address, values));
    }

    /**
     * Mask Write Register (22).
     *
     * @param unit    the unit
     * @param address the register
     * @param andMask 0 to 65535
     * @param orMask  0 to 65535
     * @return a stage that completes when the server confirms
     */
    public CompletionStage<Void> maskWriteRegister(UnitId unit, int address, int andMask, int orMask) {
        return write(unit, new ModbusRequest.MaskWriteRegister(address, andMask, orMask));
    }

    /**
     * Read/Write Multiple Registers (23). The server writes first. It is a write: it is never sent again.
     *
     * @param unit         the unit
     * @param readAddress  the first register to read
     * @param readQuantity 1 to 125
     * @param writeAddress the first register to write
     * @param values       1 to 121 registers
     * @return the registers that the server read
     */
    public CompletionStage<RegisterValues> readWriteMultipleRegisters(UnitId unit, int readAddress, int readQuantity,
            int writeAddress, RegisterValues values) {
        return read(unit, new ModbusRequest.ReadWriteMultipleRegisters(readAddress, readQuantity, writeAddress,
                values), r -> ((ModbusResponse.ReadWriteMultipleRegisters) r).values());
    }

    /**
     * Read FIFO Queue (24).
     *
     * @param unit    the unit
     * @param address the FIFO pointer address
     * @return 0 to 31 registers
     */
    public CompletionStage<RegisterValues> readFifoQueue(UnitId unit, int address) {
        return read(unit, new ModbusRequest.ReadFifoQueue(address),
                r -> ((ModbusResponse.ReadFifoQueue) r).values());
    }

    /**
     * Read File Record (20).
     *
     * @param unit       the unit
     * @param references the ranges
     * @return the content of each range
     */
    public CompletionStage<List<RegisterValues>> readFileRecord(UnitId unit, List<FileReference> references) {
        return read(unit, new ModbusRequest.ReadFileRecord(references),
                r -> ((ModbusResponse.ReadFileRecord) r).records());
    }

    /**
     * Write File Record (21).
     *
     * @param unit    the unit
     * @param records the ranges with their content
     * @return a stage that completes when the server confirms
     */
    public CompletionStage<Void> writeFileRecord(UnitId unit, List<FileRecord> records) {
        return write(unit, new ModbusRequest.WriteFileRecord(records));
    }

    /**
     * Read Device Identification (43/14), one answer. If {@code moreFollows} is set, ask again from
     * {@code nextObjectId}.
     *
     * @param unit       the unit
     * @param accessCode 1 basic, 2 regular, 3 extended, 4 one object
     * @param objectId   the first object, or the object to read
     * @return the objects
     */
    public CompletionStage<DeviceIdentification> readDeviceIdentification(UnitId unit, int accessCode, int objectId) {
        return read(unit, new ModbusRequest.ReadDeviceIdentification(accessCode, objectId),
                r -> ((ModbusResponse.ReadDeviceIdentification) r).identification());
    }

    /**
     * Function 43 with another MEI type than 14.
     *
     * @param unit    the unit
     * @param meiType the MEI type
     * @param data    the request data
     * @return the response data
     */
    public CompletionStage<DataBytes> encapsulatedInterface(UnitId unit, int meiType, DataBytes data) {
        return read(unit, new ModbusRequest.EncapsulatedInterface(meiType, data),
                r -> ((ModbusResponse.EncapsulatedInterface) r).data());
    }

    /**
     * Read Exception Status (07), for serial line devices.
     *
     * @param unit the unit
     * @return the 8 status bits
     */
    public CompletionStage<Integer> readExceptionStatus(UnitId unit) {
        return read(unit, new ModbusRequest.ReadExceptionStatus(),
                r -> ((ModbusResponse.ReadExceptionStatus) r).status());
    }

    /**
     * Diagnostics (08), for serial line devices. It is never sent again, because some sub-functions change the
     * device. Sub-function 04 (listen only) gets no answer: its stage ends with a time-out.
     *
     * @param unit        the unit
     * @param subFunction the sub-function
     * @param data        the data
     * @return the response data
     */
    public CompletionStage<DataBytes> diagnostics(UnitId unit, int subFunction, DataBytes data) {
        return read(unit, new ModbusRequest.Diagnostics(subFunction, data),
                r -> ((ModbusResponse.Diagnostics) r).data());
    }

    /**
     * Get Comm Event Counter (11), for serial line devices.
     *
     * @param unit the unit
     * @return the counter
     */
    public CompletionStage<CommEventCounter> getCommEventCounter(UnitId unit) {
        return read(unit, new ModbusRequest.GetCommEventCounter(), r -> {
            var c = (ModbusResponse.GetCommEventCounter) r;
            return new CommEventCounter(c.status(), c.eventCount());
        });
    }

    /**
     * Get Comm Event Log (12), for serial line devices.
     *
     * @param unit the unit
     * @return the log
     */
    public CompletionStage<CommEventLog> getCommEventLog(UnitId unit) {
        return read(unit, new ModbusRequest.GetCommEventLog(), r -> {
            var c = (ModbusResponse.GetCommEventLog) r;
            return new CommEventLog(c.status(), c.eventCount(), c.messageCount(), c.events());
        });
    }

    /**
     * Report Server ID (17), for serial line devices.
     *
     * @param unit the unit
     * @return the device-specific bytes
     */
    public CompletionStage<DataBytes> reportServerId(UnitId unit) {
        return read(unit, new ModbusRequest.ReportServerId(), r -> ((ModbusResponse.ReportServerId) r).data());
    }

    /**
     * Sends a function code that the standard does not define. It is never sent again.
     *
     * @param unit     the unit
     * @param function the function code, not one of the defined codes
     * @param data     the request data
     * @return the response data
     */
    public CompletionStage<DataBytes> custom(UnitId unit, FunctionCode function, DataBytes data) {
        return read(unit, new ModbusRequest.Raw(function, data), r -> ((ModbusResponse.Raw) r).data());
    }

    private CompletionStage<Void> write(UnitId unit, ModbusRequest request) {
        return submit(unit, request, r -> null);
    }

    private <T> CompletionStage<T> read(UnitId unit, ModbusRequest request, Function<ModbusResponse, T> map) {
        if (serial && unit.equals(UnitId.BROADCAST)) {
            throw new IllegalArgumentException("a broadcast gets no answer: unit 0 is only for writes");
        }
        return submit(unit, request, map);
    }

    private <T> CompletionStage<T> submit(UnitId unit, ModbusRequest request, Function<ModbusResponse, T> map) {
        Objects.requireNonNull(unit, "unit");
        if (serial && unit.value() > 247) {
            throw new IllegalArgumentException("serial address 248-255 is reserved: " + unit.value());
        }
        if (!started && !core.isClosed()) {
            return CompletableFuture.failedFuture(new ModbusConnectionException("connect() did not complete yet"));
        }
        return core.submit(unit, request, map);
    }

    /** Closes the connection and fails every pending request. It never shuts down an executor of the application. */
    @Override
    public void close() {
        core.close();
        link.close();
        core.events.close();
        if (ownScheduler != null) {
            ownScheduler.shutdownNow();
        }
        if (ownCallbacks != null) {
            ownCallbacks.shutdown();
        }
    }

    /** The settings of a client. Each bound has a default. */
    public static final class Builder {

        private String host;
        private int port;
        private boolean usualPort;
        private ModbusTls tls;
        private Supplier<? extends SerialChannel> channels;
        private SerialMode mode;
        private SerialSettings settings;
        private Duration requestTimeout = Duration.ofSeconds(3);
        private Duration connectTimeout = Duration.ofSeconds(3);
        private Duration reconnectDelay = Duration.ofSeconds(1);
        private Duration frameSilence = Duration.ofMillis(50);
        private Duration asciiGap = Duration.ofSeconds(1);
        private Duration turnaround = Duration.ofMillis(100);
        private int maxInFlight = 1;
        private int maxPending = 64;
        private int readRetries;
        private boolean autoReconnect = true;
        private final Set<ClientTolerance> tolerances = EnumSet.noneOf(ClientTolerance.class);
        private DiagnosticListener listener;
        private Executor callbacks;
        private ScheduledExecutorService scheduler;

        private Builder() {
        }

        /**
         * Uses Modbus/TCP Security. There is no fallback to plain Modbus.
         *
         * @param settings the TLS settings
         * @return this
         */
        public Builder tls(ModbusTls settings) {
            if (channels != null) {
                throw new IllegalStateException("TLS applies to TCP only");
            }
            this.tls = Objects.requireNonNull(settings, "settings");
            if (usualPort) {
                this.port = 802;
            }
            return this;
        }

        /**
         * Sets the time limit of a request, waiting included. Default 3 s.
         *
         * @param timeout 1 ms to 1 h
         * @return this
         */
        public Builder requestTimeout(Duration timeout) {
            this.requestTimeout = duration(timeout, 1);
            return this;
        }

        /**
         * Sets the time limit to open a connection. Default 3 s.
         *
         * @param timeout 1 ms to 1 h
         * @return this
         */
        public Builder connectTimeout(Duration timeout) {
            this.connectTimeout = duration(timeout, 1);
            return this;
        }

        /**
         * Sets the shortest time between a failed connection attempt and the next one. Default 1 s.
         *
         * @param delay 0 to 1 h
         * @return this
         */
        public Builder reconnectDelay(Duration delay) {
            this.reconnectDelay = duration(delay, 0);
            return this;
        }

        /**
         * Sets if a lost connection opens again for the next request. Default on.
         *
         * @param reconnect {@code false} to open a connection only in {@link ModbusClient#connect()}
         * @return this
         */
        public Builder autoReconnect(boolean reconnect) {
            this.autoReconnect = reconnect;
            return this;
        }

        /**
         * Sets how many requests can wait for their answer on the connection. Default 1. A serial line always has 1.
         *
         * @param requests 1 to 16
         * @return this
         */
        public Builder maxInFlight(int requests) {
            this.maxInFlight = range(requests, 1, 16);
            return this;
        }

        /**
         * Sets how many requests can be pending, waiting and in flight together. One more fails at once. Default 64.
         *
         * @param requests 1 to 10000
         * @return this
         */
        public Builder maxPendingRequests(int requests) {
            this.maxPending = range(requests, 1, 10_000);
            return this;
        }

        /**
         * Sends a read again after a time-out or a lost connection. Writes are never sent again. Default 0.
         *
         * @param retries 0 to 5
         * @return this
         */
        public Builder readRetries(int retries) {
            this.readRetries = range(retries, 0, 5);
            return this;
        }

        /**
         * Sets the silence that ends an incomplete RTU frame. Set it above the delays of the adapter. Default 50 ms.
         *
         * @param silence 1 ms to 1 h
         * @return this
         */
        public Builder frameSilence(Duration silence) {
            this.frameSilence = duration(silence, 1);
            return this;
        }

        /**
         * Sets the longest time between two ASCII characters. Default 1 s.
         *
         * @param gap 1 ms to 1 h
         * @return this
         */
        public Builder asciiCharacterTimeout(Duration gap) {
            this.asciiGap = duration(gap, 1);
            return this;
        }

        /**
         * Sets the wait after a broadcast. Default 100 ms.
         *
         * @param delay 0 to 1 h
         * @return this
         */
        public Builder turnaroundDelay(Duration delay) {
            this.turnaround = duration(delay, 0);
            return this;
        }

        /**
         * Accepts faults of a device. Default: none, the client is strict. Each call replaces the previous one.
         * {@link ClientTolerance#UNIT_ID_MISMATCH} and {@link ClientTolerance#PROTOCOL_ID} apply to TCP only.
         *
         * @param faults the faults to accept
         * @return this
         */
        public Builder tolerate(ClientTolerance... faults) {
            Set<ClientTolerance> chosen = EnumSet.noneOf(ClientTolerance.class);
            Collections.addAll(chosen, faults);
            if (channels != null && (chosen.contains(ClientTolerance.UNIT_ID_MISMATCH)
                    || chosen.contains(ClientTolerance.PROTOCOL_ID))) {
                throw new IllegalStateException("UNIT_ID_MISMATCH and PROTOCOL_ID apply to TCP only");
            }
            tolerances.clear();
            tolerances.addAll(chosen);
            return this;
        }

        /**
         * Sets the receiver of diagnostic events.
         *
         * @param listener the listener
         * @return this
         */
        public Builder listener(DiagnosticListener listener) {
            this.listener = Objects.requireNonNull(listener, "listener");
            return this;
        }

        /**
         * Sets the executor that completes the stages. The client does not shut it down.
         *
         * @param executor the executor
         * @return this
         */
        public Builder callbackExecutor(Executor executor) {
            this.callbacks = Objects.requireNonNull(executor, "executor");
            return this;
        }

        /**
         * Sets the executor of the time limits. The client does not shut it down.
         *
         * @param executor the executor
         * @return this
         */
        public Builder scheduler(ScheduledExecutorService executor) {
            this.scheduler = Objects.requireNonNull(executor, "executor");
            return this;
        }

        /**
         * Creates the client. It opens nothing.
         *
         * @return the client
         */
        public ModbusClient build() {
            return new ModbusClient(this);
        }

        int port() {
            return port;
        }

        private static Duration duration(Duration value, long minimumMillis) {
            if (value.toMillis() < minimumMillis || value.compareTo(Duration.ofHours(1)) > 0) {
                throw new IllegalArgumentException("duration out of range: " + value);
            }
            return value;
        }

        private static int range(int value, int min, int max) {
            if (value < min || value > max) {
                throw new IllegalArgumentException("setting out of range " + min + "-" + max + ": " + value);
            }
            return value;
        }
    }
}
