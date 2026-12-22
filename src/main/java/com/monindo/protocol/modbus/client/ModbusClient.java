package com.monindo.protocol.modbus.client;

import com.monindo.protocol.modbus.Address;
import com.monindo.protocol.modbus.CoilValues;
import com.monindo.protocol.modbus.CommEventCounter;
import com.monindo.protocol.modbus.CommEventLog;
import com.monindo.protocol.modbus.DataBytes;
import com.monindo.protocol.modbus.DecodeException;
import com.monindo.protocol.modbus.DeviceIdentification;
import com.monindo.protocol.modbus.DiagnosticListener;
import com.monindo.protocol.modbus.FileRecord;
import com.monindo.protocol.modbus.FileReference;
import com.monindo.protocol.modbus.FunctionCode;
import com.monindo.protocol.modbus.ModbusConnectionException;
import com.monindo.protocol.modbus.ModbusExceptionResponse;
import com.monindo.protocol.modbus.ModbusOverloadException;
import com.monindo.protocol.modbus.ModbusProtocolException;
import com.monindo.protocol.modbus.ModbusTimeoutException;
import com.monindo.protocol.modbus.RegisterValues;
import com.monindo.protocol.modbus.Statistics;
import com.monindo.protocol.modbus.UnitId;
import com.monindo.protocol.modbus.codec.ModbusRequest;
import com.monindo.protocol.modbus.codec.ModbusResponse;
import com.monindo.protocol.modbus.serial.SerialChannel;
import com.monindo.protocol.modbus.serial.SerialMode;
import com.monindo.protocol.modbus.serial.SerialSettings;
import com.monindo.protocol.modbus.tls.ModbusTls;
import com.monindo.protocol.modbus.transport.AnomalyReports;
import com.monindo.protocol.modbus.transport.Events;
import java.io.IOException;
import java.time.Duration;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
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
 * A Modbus client (master): it sends requests to a Modbus server over TCP, Modbus/TCP Security (TLS) or a serial
 * line, and gives the answers.
 *
 * {@snippet class=JavadocSnippetsTest region=quick-start}
 *
 * <h2 id="lifecycle">Lifecycle</h2>
 * <ol>
 *   <li>Choose the line with {@link #tcp(String)}, {@link #tcp(String, int)} or
 *       {@link #serial(Supplier, SerialMode, SerialSettings) serial}. Set the {@link Builder}, then call
 *       {@link Builder#build()}. The client opens nothing yet.</li>
 *   <li>Call {@link #connect()} and wait for its stage. A request before that fails at once with a
 *       {@link ModbusConnectionException}.</li>
 *   <li>Send requests. When the connection is lost, the next request opens it again, unless
 *       {@link Builder#autoReconnect(boolean)} turned this off. On TCP, after three requests in a row without an
 *       answer, the client also opens the connection again.</li>
 *   <li>Call {@link #close()}. The pending requests fail, and the client cannot be used again.</li>
 * </ol>
 *
 * <h2 id="operations">Operations</h2>
 * Each operation sends one request. An address is a zero-based PDU address: see {@link Address}. The section is the
 * section of the application protocol specification that defines the function.
 *
 * <table class="striped">
 *   <caption>Operations by function code</caption>
 *   <thead>
 *     <tr><th scope="col">Function</th><th scope="col">Operation</th><th scope="col">Section</th></tr>
 *   </thead>
 *   <tbody>
 *     <tr><th scope="row">01</th><td>{@link #readCoils readCoils}</td><td>6.1</td></tr>
 *     <tr><th scope="row">02</th><td>{@link #readDiscreteInputs readDiscreteInputs}</td><td>6.2</td></tr>
 *     <tr><th scope="row">03</th><td>{@link #readHoldingRegisters readHoldingRegisters}</td><td>6.3</td></tr>
 *     <tr><th scope="row">04</th><td>{@link #readInputRegisters readInputRegisters}</td><td>6.4</td></tr>
 *     <tr><th scope="row">05</th><td>{@link #writeSingleCoil writeSingleCoil}</td><td>6.5</td></tr>
 *     <tr><th scope="row">06</th><td>{@link #writeSingleRegister writeSingleRegister}</td><td>6.6</td></tr>
 *     <tr><th scope="row">07</th><td>{@link #readExceptionStatus readExceptionStatus}</td><td>6.7</td></tr>
 *     <tr><th scope="row">08</th><td>{@link #diagnostics diagnostics}</td><td>6.8</td></tr>
 *     <tr><th scope="row">11</th><td>{@link #getCommEventCounter getCommEventCounter}</td><td>6.9</td></tr>
 *     <tr><th scope="row">12</th><td>{@link #getCommEventLog getCommEventLog}</td><td>6.10</td></tr>
 *     <tr><th scope="row">15</th><td>{@link #writeMultipleCoils writeMultipleCoils}</td><td>6.11</td></tr>
 *     <tr><th scope="row">16</th><td>{@link #writeMultipleRegisters writeMultipleRegisters}</td><td>6.12</td></tr>
 *     <tr><th scope="row">17</th><td>{@link #reportServerId reportServerId}</td><td>6.13</td></tr>
 *     <tr><th scope="row">20</th><td>{@link #readFileRecord readFileRecord}</td><td>6.14</td></tr>
 *     <tr><th scope="row">21</th><td>{@link #writeFileRecord writeFileRecord}</td><td>6.15</td></tr>
 *     <tr><th scope="row">22</th><td>{@link #maskWriteRegister maskWriteRegister}</td><td>6.16</td></tr>
 *     <tr><th scope="row">23</th>
 *         <td>{@link #readWriteMultipleRegisters readWriteMultipleRegisters}</td><td>6.17</td></tr>
 *     <tr><th scope="row">24</th><td>{@link #readFifoQueue readFifoQueue}</td><td>6.18</td></tr>
 *     <tr><th scope="row">43</th><td>{@link #encapsulatedInterface encapsulatedInterface}</td><td>6.19</td></tr>
 *     <tr><th scope="row">43 / 14</th>
 *         <td>{@link #readDeviceIdentification readDeviceIdentification}</td><td>6.21</td></tr>
 *     <tr><th scope="row">other codes</th><td>{@link #custom custom}</td><td></td></tr>
 *   </tbody>
 * </table>
 *
 * <h2 id="failures">Failures</h2>
 * An operation checks its arguments before it sends anything. An argument out of range causes an
 * {@link IllegalArgumentException}, and a {@code null} argument causes a {@link NullPointerException}. On a serial
 * line, the unit must be a slave address 1 to 247, or {@link UnitId#BROADCAST} for a write.
 *
 * <p>Then the operation returns a {@link CompletionStage}. The stage completes exactly once, also after
 * {@link #close()}: at the latest when the {@linkplain Builder#requestTimeout(Duration) request time limit} ends, or
 * for a read that is sent again, when the limit of its last attempt ends. It fails with one of these exceptions:
 *
 * <table class="striped">
 *   <caption>Failures of a stage</caption>
 *   <thead>
 *     <tr><th scope="col">Exception</th><th scope="col">Cause</th></tr>
 *   </thead>
 *   <tbody>
 *     <tr><th scope="row">{@link ModbusExceptionResponse}</th><td>The server answered with an exception
 *         code.</td></tr>
 *     <tr><th scope="row">{@link ModbusTimeoutException}</th><td>No answer arrived within the request time
 *         limit.</td></tr>
 *     <tr><th scope="row">{@link ModbusConnectionException}</th><td>{@link #connect()} did not complete, the
 *         connection or the line failed, or the client is closed.</td></tr>
 *     <tr><th scope="row">{@link ModbusOverloadException}</th><td>Too many requests are pending, or too many
 *         callbacks did not return. The client sent nothing.</td></tr>
 *     <tr><th scope="row">{@link ModbusProtocolException}</th><td>The answer does not agree with the request: for
 *         example, it comes from another unit.</td></tr>
 *     <tr><th scope="row">{@link DecodeException}</th><td>The answer is not valid Modbus.</td></tr>
 *   </tbody>
 * </table>
 *
 * <p>{@code join()} wraps the failure in a {@link java.util.concurrent.CompletionException}, and so does a
 * dependent stage such as {@code thenApply}: take the cause. To cancel a request, cancel
 * {@code stage.toCompletableFuture()}.
 * {@snippet class=JavadocSnippetsTest region=asynchronous}
 *
 * <h2 id="writes">A write is sent once</h2>
 * The client never sends a write again by itself. After a time-out, a lost connection or a cancel, a write can have
 * been done or not: read the value to know.
 * {@snippet class=JavadocSnippetsTest region=write-failure}
 *
 * <p>The client sends a read again after a time-out or a lost connection only if
 * {@link Builder#readRetries(int)} asks for it. These functions are reads: 01 to 04, 07, 17, 20, 24 and 43 / 14.
 * The client sends all other functions once, as writes: also 08, 11, 12, 23, other MEI types of 43, and the custom
 * functions.
 *
 * <h2 id="threads">Threads</h2>
 * The class is thread-safe: several threads can send requests at the same time. On TCP, at most
 * {@link Builder#maxInFlight(int)} requests wait for their answer on the connection; on a serial line, one. The other
 * requests wait in a queue of at most {@link Builder#maxPendingRequests(int)} requests.
 *
 * <p>The stages complete on the {@linkplain Builder#callbackExecutor(Executor) callback executor}: by default, one
 * new virtual thread for each completion. Dependent actions, such as {@code thenApply}, run on these threads, so a
 * slow action does not delay the client. Callbacks that do not return hold resources: when the pending limit plus
 * 16 did not return, new requests fail with a {@link ModbusOverloadException}.
 *
 * @spec https://www.modbus.org/file/secure/modbusprotocolspecification.pdf
 *       MODBUS Application Protocol Specification V1.1b3
 * @spec https://www.modbus.org/file/secure/messagingimplementationguide.pdf
 *       MODBUS Messaging on TCP/IP Implementation Guide V1.0b
 * @spec https://www.modbus.org/file/secure/modbusoverserial.pdf
 *       MODBUS over Serial Line Specification and Implementation Guide V1.02
 * @spec https://www.modbus.org/file/secure/modbussecurityprotocol.pdf
 *       MODBUS/TCP Security Protocol Specification v36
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
        if (b.anomalyReports) {
            events.anomalyReports("client", b.tolerances, ModbusClient.class);
        }
        serial = b.channels != null;
        String transport = serial ? b.mode.name().toLowerCase(Locale.ROOT) : b.tls == null ? "tcp" : "tls";
        core = new Core(events, b.maxPending, b.requestTimeout, b.readRetries, scheduler, callbacks,
                Set.copyOf(b.tolerances), transport, AnomalyReports.address(serial ? null : b.host, b.port));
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
     * Starts a client of a Modbus TCP server on a chosen port. Plain Modbus TCP has no authentication and no
     * encryption: set {@link Builder#tls(ModbusTls)} for Modbus/TCP Security.
     *
     * @param host the host name or IP address of the server; the client resolves it each time it connects
     * @param port the port, 1 to 65535; the usual port is 502, or 802 with TLS
     * @return a new builder
     * @throws IllegalArgumentException if the port is out of range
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
     * Starts a client of a Modbus TCP server on the usual port: 502, or 802 once {@link Builder#tls(ModbusTls)} is
     * set.
     *
     * @param host the host name or IP address of the server; the client resolves it each time it connects
     * @return a new builder
     */
    public static Builder tcp(String host) {
        Builder b = tcp(host, 502);
        b.usualPort = true;
        return b;
    }

    /**
     * Starts a master on a serial line, or on a gateway that carries serial frames.
     *
     * {@snippet class=JavadocSnippetsTest region=serial-gateway}
     *
     * <p>The client sends one request at a time. A serial frame has no transaction identifier, so a reply that comes
     * after the request time limit can look like the answer of the next request. Set
     * {@link Builder#requestTimeout(Duration)} above the slowest reply of the devices.
     *
     * @param channels the source of channels; the client asks it for a new channel each time it opens the line
     * @param mode     RTU or ASCII, as the devices use
     * @param settings the line settings of the devices
     * @return a new builder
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
     * Opens the connection or the line. The client opens no socket and no port before this call. Call it once,
     * before the first request.
     *
     * @return a stage that completes when the connection is open, or fails with a
     *         {@link ModbusConnectionException} if it cannot be opened or if the client is closed; its cause, if there
     *         is one, says why it cannot be opened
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
                ModbusConnectionException failure = new ModbusConnectionException("cannot connect");
                failure.initCause(e);
                result.completeExceptionally(failure);
            }
        });
        return result;
    }

    /**
     * Tells if the connection or the line is open now. The answer can change at once: do not use it to decide if a
     * request will succeed.
     *
     * @return {@code true} if it is open
     */
    public boolean isConnected() {
        return link.isConnected();
    }

    /**
     * Gives the counters of this client: requests, answers, exception codes and events.
     *
     * @return a copy of the counters now
     */
    public Statistics statistics() {
        return core.events.statistics();
    }

    /**
     * Reads coils (function 01).
     *
     * @param unit     the unit; on a serial line, the slave address 1 to 247
     * @param address  the address of the first coil, 0 to 65535
     * @param quantity the number of coils, 1 to 2000; the range ends at address 65535 at the latest
     * @return a stage that completes with exactly {@code quantity} coil states, or fails as described in
     *         {@linkplain ##failures Failures}
     * @throws IllegalArgumentException if an argument is out of range, or if the unit is not a slave address on a
     *                                  serial line
     */
    public CompletionStage<CoilValues> readCoils(UnitId unit, int address, int quantity) {
        return read(unit, new ModbusRequest.ReadCoils(address, quantity),
                r -> ((ModbusResponse.ReadCoils) r).values());
    }

    /**
     * Reads discrete inputs (function 02).
     *
     * @param unit     the unit; on a serial line, the slave address 1 to 247
     * @param address  the address of the first input, 0 to 65535
     * @param quantity the number of inputs, 1 to 2000; the range ends at address 65535 at the latest
     * @return a stage that completes with exactly {@code quantity} input states, or fails as described in
     *         {@linkplain ##failures Failures}
     * @throws IllegalArgumentException if an argument is out of range, or if the unit is not a slave address on a
     *                                  serial line
     */
    public CompletionStage<CoilValues> readDiscreteInputs(UnitId unit, int address, int quantity) {
        return read(unit, new ModbusRequest.ReadDiscreteInputs(address, quantity),
                r -> ((ModbusResponse.ReadDiscreteInputs) r).values());
    }

    /**
     * Reads holding registers (function 03). {@link RegisterValues} gives typed values from the registers.
     *
     * @param unit     the unit; on a serial line, the slave address 1 to 247
     * @param address  the address of the first register, 0 to 65535
     * @param quantity the number of registers, 1 to 125; the range ends at address 65535 at the latest
     * @return a stage that completes with exactly {@code quantity} registers, or fails as described in
     *         {@linkplain ##failures Failures}
     * @throws IllegalArgumentException if an argument is out of range, or if the unit is not a slave address on a
     *                                  serial line
     */
    public CompletionStage<RegisterValues> readHoldingRegisters(UnitId unit, int address, int quantity) {
        return read(unit, new ModbusRequest.ReadHoldingRegisters(address, quantity),
                r -> ((ModbusResponse.ReadHoldingRegisters) r).values());
    }

    /**
     * Reads input registers (function 04). {@link RegisterValues} gives typed values from the registers.
     *
     * @param unit     the unit; on a serial line, the slave address 1 to 247
     * @param address  the address of the first register, 0 to 65535
     * @param quantity the number of registers, 1 to 125; the range ends at address 65535 at the latest
     * @return a stage that completes with exactly {@code quantity} registers, or fails as described in
     *         {@linkplain ##failures Failures}
     * @throws IllegalArgumentException if an argument is out of range, or if the unit is not a slave address on a
     *                                  serial line
     */
    public CompletionStage<RegisterValues> readInputRegisters(UnitId unit, int address, int quantity) {
        return read(unit, new ModbusRequest.ReadInputRegisters(address, quantity),
                r -> ((ModbusResponse.ReadInputRegisters) r).values());
    }

    /**
     * Writes one coil (function 05). The client sends it once: see {@linkplain ##writes A write is sent once}.
     *
     * @param unit    the unit; on a serial line, the slave address 1 to 247 or {@link UnitId#BROADCAST}
     * @param address the address of the coil, 0 to 65535
     * @param on      the new state, {@code true} for on
     * @return a stage that completes when the server confirms the write, or after the turnaround delay for a broadcast,
     *         or fails as described in {@linkplain ##failures Failures}
     * @throws IllegalArgumentException if an argument is out of range, or if the unit is 248 to 255 on a serial
     *                                  line
     */
    public CompletionStage<Void> writeSingleCoil(UnitId unit, int address, boolean on) {
        return write(unit, new ModbusRequest.WriteSingleCoil(address, on));
    }

    /**
     * Writes one holding register (function 06). The client sends it once: see
     * {@linkplain ##writes A write is sent once}.
     *
     * {@snippet class=JavadocSnippetsTest region=write-failure}
     *
     * @param unit    the unit; on a serial line, the slave address 1 to 247 or {@link UnitId#BROADCAST}
     * @param address the address of the register, 0 to 65535
     * @param value   the new value, 0 to 65535; for a signed or typed value, use
     *                {@link #writeMultipleRegisters(UnitId, int, RegisterValues)} with a {@link RegisterValues.Builder}
     * @return a stage that completes when the server confirms the write, or after the turnaround delay for a broadcast,
     *         or fails as described in {@linkplain ##failures Failures}
     * @throws IllegalArgumentException if an argument is out of range, or if the unit is 248 to 255 on a serial
     *                                  line
     */
    public CompletionStage<Void> writeSingleRegister(UnitId unit, int address, int value) {
        return write(unit, new ModbusRequest.WriteSingleRegister(address, value));
    }

    /**
     * Writes consecutive coils (function 15). The client sends it once: see
     * {@linkplain ##writes A write is sent once}.
     *
     * @param unit    the unit; on a serial line, the slave address 1 to 247 or {@link UnitId#BROADCAST}
     * @param address the address of the first coil, 0 to 65535
     * @param values  the states, 1 to 1968; the range ends at address 65535 at the latest
     * @return a stage that completes when the server confirms the write, or after the turnaround delay for a broadcast,
     *         or fails as described in {@linkplain ##failures Failures}
     * @throws IllegalArgumentException if an argument is out of range, or if the unit is 248 to 255 on a serial
     *                                  line
     */
    public CompletionStage<Void> writeMultipleCoils(UnitId unit, int address, CoilValues values) {
        return write(unit, new ModbusRequest.WriteMultipleCoils(address, values));
    }

    /**
     * Writes consecutive holding registers (function 16). The client sends it once: see
     * {@linkplain ##writes A write is sent once}.
     *
     * {@snippet :
     * RegisterValues setpoint = RegisterValues.builder().putFloat(21.5f, WordOrder.CDAB).build();
     * client.writeMultipleRegisters(unit, 100, setpoint);   // registers 100 and 101
     * }
     *
     * @param unit    the unit; on a serial line, the slave address 1 to 247 or {@link UnitId#BROADCAST}
     * @param address the address of the first register, 0 to 65535
     * @param values  the values, 1 to 123 registers; the range ends at address 65535 at the latest
     * @return a stage that completes when the server confirms the write, or after the turnaround delay for a broadcast,
     *         or fails as described in {@linkplain ##failures Failures}
     * @throws IllegalArgumentException if an argument is out of range, or if the unit is 248 to 255 on a serial
     *                                  line
     */
    public CompletionStage<Void> writeMultipleRegisters(UnitId unit, int address, RegisterValues values) {
        return write(unit, new ModbusRequest.WriteMultipleRegisters(address, values));
    }

    /**
     * Changes bits of one holding register (function 22). The server computes
     * {@code (current AND andMask) OR (orMask AND NOT andMask)}: a bit set in {@code andMask} keeps its value, and
     * the other bits take the bit of {@code orMask}. The client sends it once: see
     * {@linkplain ##writes A write is sent once}.
     *
     * {@snippet :
     * client.maskWriteRegister(unit, 7, 0xFFFE, 0x0001);   // set bit 0 of register 7, keep the other bits
     * }
     *
     * @param unit    the unit; on a serial line, the slave address 1 to 247 or {@link UnitId#BROADCAST}
     * @param address the address of the register, 0 to 65535
     * @param andMask the bits to keep, 0 to 65535
     * @param orMask  the bits to set where {@code andMask} is 0, 0 to 65535
     * @return a stage that completes when the server confirms the write, or after the turnaround delay for a broadcast,
     *         or fails as described in {@linkplain ##failures Failures}
     * @throws IllegalArgumentException if an argument is out of range, or if the unit is 248 to 255 on a serial
     *                                  line
     */
    public CompletionStage<Void> maskWriteRegister(UnitId unit, int address, int andMask, int orMask) {
        return write(unit, new ModbusRequest.MaskWriteRegister(address, andMask, orMask));
    }

    /**
     * Writes holding registers, then reads holding registers, in one request (function 23). The server writes
     * first. The client sends it once, as for a write: see {@linkplain ##writes A write is sent once}.
     *
     * @param unit         the unit; on a serial line, the slave address 1 to 247
     * @param readAddress  the address of the first register to read, 0 to 65535
     * @param readQuantity the number of registers to read, 1 to 125; the range ends at address 65535 at the latest
     * @param writeAddress the address of the first register to write, 0 to 65535
     * @param values       the values to write, 1 to 121 registers; the range ends at address 65535 at the latest
     * @return a stage that completes with exactly {@code readQuantity} registers, read after the write, or fails as
     *         described in {@linkplain ##failures Failures}
     * @throws IllegalArgumentException if an argument is out of range, or if the unit is not a slave address on a
     *                                  serial line
     */
    public CompletionStage<RegisterValues> readWriteMultipleRegisters(UnitId unit, int readAddress, int readQuantity,
            int writeAddress, RegisterValues values) {
        return read(unit, new ModbusRequest.ReadWriteMultipleRegisters(readAddress, readQuantity, writeAddress,
                values), r -> ((ModbusResponse.ReadWriteMultipleRegisters) r).values());
    }

    /**
     * Reads the content of a first-in-first-out queue of registers (function 24). The server does not remove the
     * items from the queue.
     *
     * @param unit    the unit; on a serial line, the slave address 1 to 247
     * @param address the address of the FIFO pointer register, 0 to 65535
     * @return a stage that completes with the queued registers, 0 to 31, in the order of the queue, or fails as
     *         described in {@linkplain ##failures Failures}
     * @throws IllegalArgumentException if an argument is out of range, or if the unit is not a slave address on a
     *                                  serial line
     */
    public CompletionStage<RegisterValues> readFifoQueue(UnitId unit, int address) {
        return read(unit, new ModbusRequest.ReadFifoQueue(address),
                r -> ((ModbusResponse.ReadFifoQueue) r).values());
    }

    /**
     * Reads ranges of file records (function 20).
     *
     * @param unit       the unit; on a serial line, the slave address 1 to 247
     * @param references the ranges, 1 to 35; the answer must fit in one PDU, which is 253 bytes
     * @return a stage that completes with the content of each range, in the order of {@code references}, or fails as
     *         described in {@linkplain ##failures Failures}
     * @throws IllegalArgumentException if an argument is out of range, or if the unit is not a slave address on a
     *                                  serial line
     */
    public CompletionStage<List<RegisterValues>> readFileRecord(UnitId unit, List<FileReference> references) {
        return read(unit, new ModbusRequest.ReadFileRecord(references),
                r -> ((ModbusResponse.ReadFileRecord) r).records());
    }

    /**
     * Writes ranges of file records (function 21). The client sends it once: see
     * {@linkplain ##writes A write is sent once}.
     *
     * @param unit    the unit; on a serial line, the slave address 1 to 247 or {@link UnitId#BROADCAST}
     * @param records the ranges with their content, at least one; each range takes 7 bytes plus 2 bytes for each
     *                register, and all ranges together take at most 251 bytes
     * @return a stage that completes when the server confirms the write, or after the turnaround delay for a broadcast,
     *         or fails as described in {@linkplain ##failures Failures}
     * @throws IllegalArgumentException if an argument is out of range, or if the unit is 248 to 255 on a serial
     *                                  line
     */
    public CompletionStage<Void> writeFileRecord(UnitId unit, List<FileRecord> records) {
        return write(unit, new ModbusRequest.WriteFileRecord(records));
    }

    /**
     * Reads identification objects of the device (function 43, MEI type 14), with one request. One answer can hold
     * only a part of the objects: if {@link DeviceIdentification#moreFollows()} is {@code true}, ask again from
     * {@link DeviceIdentification#nextObjectId()}.
     *
     * {@snippet class=JavadocSnippetsTest region=device-identification}
     *
     * @param unit       the unit; on a serial line, the slave address 1 to 247
     * @param accessCode 1 for the basic objects, 2 for the regular objects, 3 for the extended objects, or 4 for
     *                   the one object {@code objectId}
     * @param objectId   the first object to read, or with access code 4 the object to read, 0 to 255
     * @return a stage that completes with the objects of this answer, or fails as described in
     *         {@linkplain ##failures Failures}
     * @throws IllegalArgumentException if an argument is out of range, or if the unit is not a slave address on a
     *                                  serial line
     */
    public CompletionStage<DeviceIdentification> readDeviceIdentification(UnitId unit, int accessCode, int objectId) {
        return read(unit, new ModbusRequest.ReadDeviceIdentification(accessCode, objectId),
                r -> ((ModbusResponse.ReadDeviceIdentification) r).identification());
    }

    /**
     * Sends a request of function 43 (Encapsulated Interface Transport) with another MEI type than 14. The client
     * sends it once, as for a write.
     *
     * @param unit    the unit; on a serial line, the slave address 1 to 247
     * @param meiType the MEI type, 0 to 255, not 14
     * @param data    the request data after the MEI type, at most 251 bytes
     * @return a stage that completes with the response data after the MEI type, or fails as described in
     *         {@linkplain ##failures Failures}
     * @throws IllegalArgumentException if an argument is out of range, or if the unit is not a slave address on a
     *                                  serial line
     */
    public CompletionStage<DataBytes> encapsulatedInterface(UnitId unit, int meiType, DataBytes data) {
        return read(unit, new ModbusRequest.EncapsulatedInterface(meiType, data),
                r -> ((ModbusResponse.EncapsulatedInterface) r).data());
    }

    /**
     * Reads the eight exception status outputs of a serial line device (function 07). The meaning of each bit
     * depends on the device.
     *
     * @param unit the unit; on a serial line, the slave address 1 to 247
     * @return a stage that completes with the 8 status bits, 0 to 255, or fails as described in
     *         {@linkplain ##failures Failures}
     * @throws IllegalArgumentException if an argument is out of range, or if the unit is not a slave address on a
     *                                  serial line
     */
    public CompletionStage<Integer> readExceptionStatus(UnitId unit) {
        return read(unit, new ModbusRequest.ReadExceptionStatus(),
                r -> ((ModbusResponse.ReadExceptionStatus) r).status());
    }

    /**
     * Sends a diagnostics request to a serial line device (function 08). The client sends it once, as for a write,
     * because some sub-functions change the device. Sub-function 04 (force listen only mode) gets no answer:
     * its stage fails with a {@link ModbusTimeoutException}.
     *
     * {@snippet :
     * DataBytes echo = client.diagnostics(unit, 0, DataBytes.of((byte) 0xA5, (byte) 0x37))   // 0: return query data
     *         .toCompletableFuture().join();                                                // the same two bytes
     * }
     *
     * @param unit        the unit; on a serial line, the slave address 1 to 247
     * @param subFunction the sub-function, 0 to 65535
     * @param data        the data of the sub-function: two bytes, or up to 250 bytes for sub-function 0
     * @return a stage that completes with the data of the answer, or fails as described in
     *         {@linkplain ##failures Failures}
     * @throws IllegalArgumentException if an argument is out of range, or if the unit is not a slave address on a
     *                                  serial line
     */
    public CompletionStage<DataBytes> diagnostics(UnitId unit, int subFunction, DataBytes data) {
        return read(unit, new ModbusRequest.Diagnostics(subFunction, data),
                r -> ((ModbusResponse.Diagnostics) r).data());
    }

    /**
     * Reads the communication event counter of a serial line device (function 11). The client sends it once, as for
     * a write.
     *
     * @param unit the unit; on a serial line, the slave address 1 to 247
     * @return a stage that completes with the status and the counter, or fails as described in
     *         {@linkplain ##failures Failures}
     * @throws IllegalArgumentException if an argument is out of range, or if the unit is not a slave address on a
     *                                  serial line
     */
    public CompletionStage<CommEventCounter> getCommEventCounter(UnitId unit) {
        return read(unit, new ModbusRequest.GetCommEventCounter(), r -> {
            var c = (ModbusResponse.GetCommEventCounter) r;
            return new CommEventCounter(c.status(), c.eventCount());
        });
    }

    /**
     * Reads the communication event log of a serial line device (function 12). The client sends it once, as for a
     * write.
     *
     * @param unit the unit; on a serial line, the slave address 1 to 247
     * @return a stage that completes with the counters and the last events, or fails as described in
     *         {@linkplain ##failures Failures}
     * @throws IllegalArgumentException if an argument is out of range, or if the unit is not a slave address on a
     *                                  serial line
     */
    public CompletionStage<CommEventLog> getCommEventLog(UnitId unit) {
        return read(unit, new ModbusRequest.GetCommEventLog(), r -> {
            var c = (ModbusResponse.GetCommEventLog) r;
            return new CommEventLog(c.status(), c.eventCount(), c.messageCount(), c.events());
        });
    }

    /**
     * Reads the description of a serial line device (function 17): its type, its run status and other data that
     * depend on the device.
     *
     * @param unit the unit; on a serial line, the slave address 1 to 247
     * @return a stage that completes with the bytes of the answer after the byte count, or fails as described in
     *         {@linkplain ##failures Failures}
     * @throws IllegalArgumentException if an argument is out of range, or if the unit is not a slave address on a
     *                                  serial line
     */
    public CompletionStage<DataBytes> reportServerId(UnitId unit) {
        return read(unit, new ModbusRequest.ReportServerId(), r -> ((ModbusResponse.ReportServerId) r).data());
    }

    /**
     * Sends a request with a function code that the specification does not define, for example a code in a
     * {@linkplain FunctionCode#isUserDefined() user-defined range}. The client sends it once, as for a write.
     *
     * @param unit     the unit; on a serial line, the slave address 1 to 247
     * @param function the function code; not a code that {@link FunctionCode#defined()} lists
     * @param data     the request data after the function code, at most 252 bytes
     * @return a stage that completes with the response data after the function code, or fails as described in
     *         {@linkplain ##failures Failures}
     * @throws IllegalArgumentException if the function code is defined, if the data is too long, or if the unit is
     *                                  not a slave address on a serial line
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

    /**
     * Closes the connection or the line, and fails each pending request with a {@link ModbusConnectionException}.
     * The client cannot be used again. It shuts down its own threads, but never an executor of the application. A
     * second call does nothing.
     */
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

    /**
     * The settings of a client. Each setting has a default. A value out of range causes an
     * {@link IllegalArgumentException} at once. A builder is not thread-safe.
     *
     * {@snippet class=JavadocSnippetsTest region=builder}
     */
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
        private boolean anomalyReports;
        private final Set<ClientTolerance> tolerances = EnumSet.noneOf(ClientTolerance.class);
        private DiagnosticListener listener;
        private Executor callbacks;
        private ScheduledExecutorService scheduler;

        private Builder() {
        }

        /**
         * Uses Modbus/TCP Security: TLS with mutual authentication. There is no fallback to plain Modbus. With
         * {@link ModbusClient#tcp(String)}, the port becomes 802.
         *
         * {@snippet class=JavadocSnippetsTest region=tls}
         *
         * @param settings the TLS settings
         * @return this builder
         * @throws IllegalStateException if the builder is for a serial line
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
         * Sets the time limit of one request, from the call of the operation to the answer: the time in the queue
         * counts. A read that is sent again gets the full limit for each attempt. Default 3 s.
         *
         * <p>On a serial line, set it above the slowest reply of the devices: a later reply can look like the answer
         * of the next request.
         *
         * @param timeout 1 ms to 1 h
         * @return this builder
         * @throws IllegalArgumentException if the time is out of range
         */
        public Builder requestTimeout(Duration timeout) {
            this.requestTimeout = duration(timeout, 1);
            return this;
        }

        /**
         * Sets the time limit to open a TCP connection, the TLS handshake included. Default 3 s.
         *
         * @param timeout 1 ms to 1 h
         * @return this builder
         * @throws IllegalArgumentException if the time is out of range
         */
        public Builder connectTimeout(Duration timeout) {
            this.connectTimeout = duration(timeout, 1);
            return this;
        }

        /**
         * Sets the shortest time between a failed connection attempt and the next one. Default 1 s.
         *
         * @param delay 0 to 1 h
         * @return this builder
         * @throws IllegalArgumentException if the time is out of range
         */
        public Builder reconnectDelay(Duration delay) {
            this.reconnectDelay = duration(delay, 0);
            return this;
        }

        /**
         * Sets if a lost connection or line opens again for the next request. Default on. When it is off, a request
         * after a loss fails with a {@link ModbusConnectionException}.
         *
         * @param reconnect {@code false} to open a connection only in {@link ModbusClient#connect()}
         * @return this builder
         */
        public Builder autoReconnect(boolean reconnect) {
            this.autoReconnect = reconnect;
            return this;
        }

        /**
         * Sets how many requests can wait for their answer on a TCP connection at the same time. Default 1. Raise it
         * only if the manual of the device permits several requests at the same time. A serial line always has 1.
         *
         * @param requests 1 to 16
         * @return this builder
         * @throws IllegalArgumentException if the number is out of range
         */
        public Builder maxInFlight(int requests) {
            this.maxInFlight = range(requests, 1, 16);
            return this;
        }

        /**
         * Sets how many requests can be pending: in the queue and in flight together. One more request fails at
         * once with a {@link ModbusOverloadException}. Default 64.
         *
         * @param requests 1 to 10000
         * @return this builder
         * @throws IllegalArgumentException if the number is out of range
         */
        public Builder maxPendingRequests(int requests) {
            this.maxPending = range(requests, 1, 10_000);
            return this;
        }

        /**
         * Sets how many times the client sends a read again after a time-out or a lost connection. Each attempt gets
         * the full request time limit. A write is never sent again. Default 0.
         *
         * @param retries 0 to 5
         * @return this builder
         * @throws IllegalArgumentException if the number is out of range
         */
        public Builder readRetries(int retries) {
            this.readRetries = range(retries, 0, 5);
            return this;
        }

        /**
         * Sets the silence that ends an incomplete RTU frame on a serial line. The client never uses less than the
         * inter-frame delay of the line settings. Set it above the delays of a USB adapter or a gateway. Default
         * 50 ms.
         *
         * @param silence 1 ms to 1 h
         * @return this builder
         * @throws IllegalArgumentException if the time is out of range
         */
        public Builder frameSilence(Duration silence) {
            this.frameSilence = duration(silence, 1);
            return this;
        }

        /**
         * Sets the longest time between two characters of an ASCII frame on a serial line. Default 1 s.
         *
         * @param gap 1 ms to 1 h
         * @return this builder
         * @throws IllegalArgumentException if the time is out of range
         */
        public Builder asciiCharacterTimeout(Duration gap) {
            this.asciiGap = duration(gap, 1);
            return this;
        }

        /**
         * Sets the wait after a broadcast on a serial line. It gives the slaves time to do the write before the next
         * request. Default 100 ms.
         *
         * {@snippet class=JavadocSnippetsTest region=broadcast}
         *
         * @param delay 0 to 1 h
         * @return this builder
         * @throws IllegalArgumentException if the time is out of range
         */
        public Builder turnaroundDelay(Duration delay) {
            this.turnaround = duration(delay, 0);
            return this;
        }

        /**
         * Accepts faults of a device. Default: none, the client is strict. Each call replaces the previous one. When
         * the client refuses a fault that a tolerance accepts, the log and the failure name the flag to add.
         *
         * {@snippet class=JavadocSnippetsTest region=tolerate}
         *
         * @param faults the faults to accept; none to accept no fault
         * @return this builder
         * @throws IllegalStateException if the builder is for a serial line and a fault applies to TCP only:
         *                               {@link ClientTolerance#UNIT_ID_MISMATCH} or
         *                               {@link ClientTolerance#PROTOCOL_ID}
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
         * Whether to log a report of each protocol anomaly: a response that the client refuses because it does not
         * decode or does not answer its request, or an MBAP header that it cannot read. Each report is one line on the
         * {@link System.Logger} {@code com.monindo.protocol.modbus.anomaly}, at level WARNING: a sentence that asks
         * you to open an issue, then the report as JSON. The report holds the request and the response, without the
         * texts of the device identification, the contents of file records and the data of device-specific functions,
         * and with another address in place of the real one. The client sends nothing anywhere. A report is logged
         * once for the same anomaly of the same device, then at most once an hour; at most ten reports are logged in
         * a minute. Default: {@code false}.
         *
         * @param enabled whether to log the reports
         * @return this builder
         */
        public Builder anomalyReports(boolean enabled) {
            this.anomalyReports = enabled;
            return this;
        }

        /**
         * Sets the receiver of diagnostic events. Default: none. Without a listener, the events still go to the log
         * and to the counters of {@link ModbusClient#statistics()}.
         *
         * @param listener the listener
         * @return this builder
         */
        public Builder listener(DiagnosticListener listener) {
            this.listener = Objects.requireNonNull(listener, "listener");
            return this;
        }

        /**
         * Sets the executor that completes the stages, and so runs their dependent actions. Default: a new virtual
         * thread for each completion. The client does not shut this executor down.
         *
         * @param executor the executor
         * @return this builder
         */
        public Builder callbackExecutor(Executor executor) {
            this.callbacks = Objects.requireNonNull(executor, "executor");
            return this;
        }

        /**
         * Sets the executor that runs the time limits. Default: one daemon thread of the client. The client does not
         * shut this executor down.
         *
         * @param executor the executor
         * @return this builder
         */
        public Builder scheduler(ScheduledExecutorService executor) {
            this.scheduler = Objects.requireNonNull(executor, "executor");
            return this;
        }

        /**
         * Creates the client. It opens nothing: call {@link ModbusClient#connect()}.
         *
         * @return a new client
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
