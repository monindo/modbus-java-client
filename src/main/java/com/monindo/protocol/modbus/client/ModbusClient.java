package com.monindo.protocol.modbus.client;

import com.monindo.protocol.modbus.Address;
import com.monindo.protocol.modbus.CoilValues;
import com.monindo.protocol.modbus.CommEventCounter;
import com.monindo.protocol.modbus.CommEventLog;
import com.monindo.protocol.modbus.DataBytes;
import com.monindo.protocol.modbus.DecodeException;
import com.monindo.protocol.modbus.Delivery;
import com.monindo.protocol.modbus.DeviceIdentification;
import com.monindo.protocol.modbus.DiagnosticListener;
import com.monindo.protocol.modbus.FileRecord;
import com.monindo.protocol.modbus.FileReference;
import com.monindo.protocol.modbus.FunctionCode;
import com.monindo.protocol.modbus.ModbusConnectionException;
import com.monindo.protocol.modbus.ModbusException;
import com.monindo.protocol.modbus.ModbusExceptionResponse;
import com.monindo.protocol.modbus.ModbusOverloadException;
import com.monindo.protocol.modbus.ModbusProtocolException;
import com.monindo.protocol.modbus.ModbusTimeoutException;
import com.monindo.protocol.modbus.RegisterValues;
import com.monindo.protocol.modbus.Statistics;
import com.monindo.protocol.modbus.UnitId;
import com.monindo.protocol.modbus.UnitStatistics;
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
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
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
 *       {@link ModbusConnectionException}. If the connection cannot be opened, the next request tries again.</li>
 *   <li>Send requests. When the connection is lost, the next request opens it again, unless
 *       {@link Builder#autoReconnect(boolean)} turned this off. On TCP, after three requests in a row without an
 *       answer, the client also opens the connection again.
 *       A cancelled request counts when its time limit is over and the server sent nothing after the cancel.</li>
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
 * <p>{@link ModbusException#delivery()} tells if the request can have reached the device.
 * {@link ModbusTimeoutException#received()} tells what arrived in place of the answer, and
 * {@link ClientTolerance#accepting(Throwable)} which tolerance accepts the fault.
 *
 * <p>In code that is not asynchronous, {@link #await(CompletionStage) await} waits for a stage and throws the exception
 * itself. {@code join()} wraps the failure in a {@link java.util.concurrent.CompletionException}, and so does a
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
 * <h2 id="units">Units</h2>
 * {@link #unit(UnitId, UnitOptions)} gives a view of one unit with its own time limit, retries, tolerances and
 * {@linkplain RegisterWrites write functions}. The view has the operations of the client without the unit argument. It also reads and writes
 * {@linkplain com.monindo.protocol.modbus.points.Point points}, and can check a write with a read-back:
 * {@link ModbusUnit#writeVerified}. When several parts of an application share a serial port, use {@link SerialLines}.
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
 * <p>A TCP client uses virtual threads only. A client of a serial line has one platform thread, because a serial channel
 * can block in native code. All clients of the process share one daemon timer thread for the time limits. It ends when no
 * client had a time limit for 10 seconds, so it does not keep the class loader of a stopped application.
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
    private final boolean autoReconnect;
    private final ExecutorService ownCallbacks;
    private volatile boolean started;

    private ModbusClient(Builder b) {
        ownCallbacks = b.callbacks == null ? Executors.newThreadPerTaskExecutor(
                Thread.ofVirtual().name("modbus-client-callback-", 0).factory()) : null;
        ScheduledExecutorService scheduler = b.scheduler == null ? SharedTimer.INSTANCE : b.scheduler;
        Executor callbacks = b.callbacks == null ? ownCallbacks : b.callbacks;
        Events events = new Events(b.listener);
        if (b.anomalyReports) {
            events.anomalyReports("client", b.tolerances, ModbusClient.class);
        }
        serial = b.channels != null;
        String transport = serial ? b.mode.name().toLowerCase(Locale.ROOT) : b.tls == null ? "tcp" : "tls";
        Limits limits = new Limits(b.requestTimeout, b.responseTimeout, b.readRetries, b.tolerances, b.maskWrite,
                b.registerWrites);
        autoReconnect = b.autoReconnect;
        core = new Core(events, b.maxPending, limits, scheduler, callbacks, transport, AnomalyReports.address(serial ? null : b.host, b.port));
        link = serial
                ? new SerialClientLink(core, b.channels, new SerialClientLink.Settings(b.mode, b.settings,
                        b.frameSilence, b.asciiGap, b.turnaround, b.beforeRequest, b.localEcho, b.autoReconnect))
                : new TcpLink(core, b.host, b.port, b.tls, b.connectTimeout, b.requestTimeout, b.reconnectDelay,
                        b.jitter, b.resolver, b.autoReconnect, b.maxInFlight, scheduler);
        core.link(link);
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
     * @throws IllegalArgumentException if the mode is RTU and the settings have 7 data bits: an RTU frame uses all 8
     *                                  bits of a byte
     */
    public static Builder serial(Supplier<? extends SerialChannel> channels, SerialMode mode,
            SerialSettings settings) {
        Builder b = new Builder();
        b.channels = Objects.requireNonNull(channels, "channels");
        b.mode = Objects.requireNonNull(mode, "mode");
        b.settings = Objects.requireNonNull(settings, "settings");
        if (mode == SerialMode.RTU && settings.dataBits() != 8) {
            throw new IllegalArgumentException("RTU needs 8 data bits, not " + settings.dataBits()
                    + ": a frame uses all the bits of a byte");
        }
        return b;
    }

    /**
     * Opens the connection or the line. The client opens no socket and no port before this call. Call it once,
     * before the first request.
     *
     * <p>A device that is off when the application starts is a normal case: if the connection cannot be opened, the next
     * request tries again, as after a loss. {@link Builder#autoReconnect(boolean)} turns this off.
     *
     * @return a stage that completes when the connection is open, or fails with a
     *         {@link ModbusConnectionException} if it cannot be opened or if the client is closed; its cause, if there
     *         is one, says why it cannot be opened
     */
    public CompletionStage<Void> connect() {
        CompletableFuture<Void> result = new CompletableFuture<>();
        if (core.isClosed()) {
            result.completeExceptionally(new ModbusConnectionException("the client is closed",
                    Delivery.NOT_SENT));
            return result;
        }
        Thread.startVirtualThread(() -> {
            try {
                link.connect();
                started = true;
                result.complete(null);
            } catch (IOException | RuntimeException e) {
                started |= autoReconnect;
                ModbusConnectionException failure = new ModbusConnectionException("cannot connect", Delivery.NOT_SENT);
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
        return unit(unit).readCoils(address, quantity);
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
        return unit(unit).readDiscreteInputs(address, quantity);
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
        return unit(unit).readHoldingRegisters(address, quantity);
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
        return unit(unit).readInputRegisters(address, quantity);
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
        return unit(unit).writeSingleCoil(address, on);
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
        return unit(unit).writeSingleRegister(address, value);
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
        return unit(unit).writeMultipleCoils(address, values);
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
        return unit(unit).writeMultipleRegisters(address, values);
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
        return unit(unit).maskWriteRegister(address, andMask, orMask);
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
        return unit(unit).readWriteMultipleRegisters(readAddress, readQuantity, writeAddress, values);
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
        return unit(unit).readFifoQueue(address);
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
        return unit(unit).readFileRecord(references);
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
        return unit(unit).writeFileRecord(records);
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
        return unit(unit).readDeviceIdentification(accessCode, objectId);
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
        return unit(unit).encapsulatedInterface(meiType, data);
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
        return unit(unit).readExceptionStatus();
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
        return unit(unit).diagnostics(subFunction, data);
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
        return unit(unit).getCommEventCounter();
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
        return unit(unit).getCommEventLog();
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
        return unit(unit).reportServerId();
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
        return unit(unit).custom(function, data);
    }

    /**
     * Gives a view of one unit, with the settings of this client.
     *
     * @param unit the unit; on a serial line, the slave address 1 to 247, or {@link UnitId#BROADCAST} to write to all
     *             slaves
     * @return the view
     */
    public ModbusUnit unit(UnitId unit) {
        return new ModbusUnit(this, unit, core.limits, null);
    }

    /**
     * Gives a view of one unit with its own settings. On a serial line, one slave can then be slow or have a fault, and
     * the others keep their settings.
     *
     * {@snippet class=JavadocSnippetsTest region=unit-options}
     *
     * @param unit    the unit; on a serial line, the slave address 1 to 247, or {@link UnitId#BROADCAST} to write to all
     *                slaves
     * @param options the settings of the unit; a setting that is not set comes from this client
     * @return the view
     * @throws IllegalArgumentException if this client is for a serial line and a tolerance applies to TCP only:
     *                                  {@link ClientTolerance#UNIT_ID_MISMATCH} or {@link ClientTolerance#PROTOCOL_ID}
     */
    public ModbusUnit unit(UnitId unit, UnitOptions options) {
        return unit(unit, options, null);
    }

    ModbusUnit unit(UnitId unit, UnitOptions options, Owner owner) {
        if (serial && options.tolerances().filter(Builder::tcpOnly).isPresent()) {
            throw new IllegalArgumentException(Builder.TCP_ONLY);
        }
        return new ModbusUnit(this, unit, options.over(core.limits), owner);
    }

    /**
     * Waits for an operation and gives its result, or throws its failure. Use it in code that is not asynchronous.
     *
     * {@snippet class=JavadocSnippetsTest region=await}
     *
     * <p>If the thread is interrupted while it waits, this method cancels the request, keeps the interrupt flag and
     * throws a {@link CancellationException}. A write that was sent before can still be done. Give the stage of the
     * operation itself: the cancel of a stage that depends on it, for example from {@code thenApply}, does not reach the
     * request.
     *
     * @param <T>   the type of the result
     * @param stage the stage of an operation
     * @return the result
     * @throws ModbusException if the operation failed: the exception itself, not in another
     *                               one
     * @throws CancellationException if the request was cancelled or the thread was interrupted
     * @throws CompletionException if the stage has another failure, for example from a receiver of the application; the
     *                               cause is that failure
     */
    public static <T> T await(CompletionStage<T> stage) {
        CompletableFuture<T> future = stage.toCompletableFuture();
        try {
            return future.get();
        } catch (InterruptedException e) {
            future.cancel(false);
            Thread.currentThread().interrupt();
            CancellationException interrupted = new CancellationException("interrupted while it waited");
            interrupted.initCause(e);
            throw interrupted;
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            while (cause instanceof CompletionException && cause.getCause() != null) {
                cause = cause.getCause();
            }
            if (cause instanceof ModbusException failure) {
                throw failure;
            }
            throw new CompletionException(cause);
        }
    }

    boolean isSerial() {
        return serial;
    }

    UnitStatistics unitStatistics(UnitId unit) {
        return core.events.statistics(unit);
    }

    <T> CompletionStage<T> submit(Pending<T> pending) {
        if (serial && pending.unit.value() > 247) {
            throw new IllegalArgumentException("serial address 248-255 is reserved: " + pending.unit.value());
        }
        if (!started && !core.isClosed()) {
            return CompletableFuture.failedFuture(new ModbusConnectionException("connect() did not complete yet",
                    Delivery.NOT_SENT));
        }
        return core.submit(pending);
    }

    /** Fails the requests of one user of this client. */
    void close(Owner owner) {
        core.close(owner);
    }

    /**
     * Completes after {@link #close()}, when nothing uses the channel of the serial line any more.
     */
    CompletableFuture<Void> lineEnded() {
        return link instanceof SerialClientLink line ? line.ended() : CompletableFuture.completedFuture(null);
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

        private static final String TCP_ONLY = "UNIT_ID_MISMATCH and PROTOCOL_ID apply to TCP only";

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
        private Duration responseTimeout;
        private Duration beforeRequest = Duration.ZERO;
        private boolean localEcho;
        private boolean maskWrite;
        private RegisterWrites registerWrites = RegisterWrites.BOTH;
        private double jitter = 0.2;
        private AddressResolver resolver;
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
         * of the next request. When several units share a line or a gateway, also set
         * {@link #responseTimeout(Duration)}: the wait behind a slow unit then does not use the time of the others.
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
         * Sets how long a unit has to answer, from the end of the send. The time in the queue does not count.
         * {@link #requestTimeout(Duration)} still limits the whole request, so each stage completes in time: the limit
         * that ends first applies. {@link UnitOptions} can give another value for one unit. Default: no such limit.
         *
         * <p>On a serial line, set it above the slowest reply of the unit: a later reply can look like the answer of the
         * next request. A silent unit then holds the line for this time only.
         *
         * @param timeout 1 ms to 1 h
         * @return this builder
         * @throws IllegalArgumentException if the time is out of range
         */
        public Builder responseTimeout(Duration timeout) {
            this.responseTimeout = duration(timeout, 1);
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
         * Sets the random part of the {@linkplain #reconnectDelay(Duration) reconnect delay}. The client adds between
         * nothing and this part of the delay, another value each time. So the clients of many devices do not come back at
         * the same moment after a network failure. Default 0.2.
         *
         * @param part 0 for no random part, to 1 for a delay up to two times longer
         * @return this builder
         * @throws IllegalArgumentException if the number is out of range
         */
        public Builder reconnectJitter(double part) {
            if (!(part >= 0 && part <= 1)) {
                throw new IllegalArgumentException("jitter out of range 0-1: " + part);
            }
            this.jitter = part;
            return this;
        }

        /**
         * Sets what chooses the address of each TCP connection, or refuses it. Default: the client resolves the host
         * name itself.
         *
         * {@snippet class=JavadocSnippetsTest region=address-resolver}
         *
         * @param addresses the resolver
         * @return this builder
         * @throws IllegalStateException if the builder is for a serial line
         */
        public Builder addressResolver(AddressResolver addresses) {
            if (channels != null) {
                throw new IllegalStateException("an address resolver applies to TCP only");
            }
            this.resolver = Objects.requireNonNull(addresses, "addresses");
            return this;
        }

        /**
         * Sets if a connection or line that is not open opens for the next request: after a loss, and after a
         * {@link ModbusClient#connect()} that failed. Default on. When it is off, such a request fails with a
         * {@link ModbusConnectionException}.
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
         * Sets the shortest silence on a serial line before a request, whatever the unit. Some slaves and RS-485 adapters
         * need more than the standard asks for. The client uses the longer one of this time and, for RTU, the
         * inter-frame delay of the line settings. Default 0: the standard delay only. With {@link SerialLines},
         * {@link LineOptions} can give another value for one port.
         *
         * @param silence 0 to 1 h
         * @return this builder
         * @throws IllegalArgumentException if the time is out of range
         * @throws IllegalStateException    if the builder is for TCP
         */
        public Builder silenceBeforeRequest(Duration silence) {
            requireSerial("silenceBeforeRequest");
            this.beforeRequest = duration(silence, 0);
            return this;
        }

        /**
         * Says that the serial adapter gives back what the client sends. Some two-wire adapters do. The client then
         * removes the echo before it reads the answer. Default {@code false}.
         *
         * <p>Set it for an adapter with an echo: the confirmation of functions 05, 06 and 22 is equal to the request.
         * Without this setting, the client takes the echo for the confirmation, and a write to a slave that is absent
         * looks successful. If you set it for an adapter without an echo, these writes end with a time-out. With
         * {@link SerialLines}, {@link LineOptions} can give another value for one port.
         *
         * @param echo {@code true} if the adapter has an echo
         * @return this builder
         * @throws IllegalStateException if the builder is for TCP
         */
        public Builder localEcho(boolean echo) {
            requireSerial("localEcho");
            this.localEcho = echo;
            return this;
        }

        private void requireSerial(String setting) {
            if (channels == null) {
                throw new IllegalStateException(setting + " applies to a serial line only");
            }
        }

        /**
         * Permits to write {@linkplain com.monindo.protocol.modbus.points.Point#bit() one bit of a register} with
         * function 22 (mask write register). Default {@code false}: such a write is refused before it is sent, because
         * many devices do not have this function. {@link UnitOptions} can give another value for one unit. It has no
         * effect on {@link ModbusClient#maskWriteRegister maskWriteRegister}, which always sends its request.
         *
         * @param permitted {@code true} if the devices have function 22
         * @return this builder
         */
        public Builder maskWrite(boolean permitted) {
            this.maskWrite = permitted;
            return this;
        }

        /**
         * Sets the functions that the devices have to write holding registers. Default {@link RegisterWrites#BOTH}: a
         * {@linkplain com.monindo.protocol.modbus.points.Point point} of one register is written with function 06, and
         * a longer one with function 16. {@link UnitOptions} can give another value for one unit. It has no effect on
         * {@link ModbusClient#writeSingleRegister writeSingleRegister},
         * {@link ModbusClient#writeMultipleRegisters writeMultipleRegisters} and
         * {@link ModbusClient#readWriteMultipleRegisters readWriteMultipleRegisters}, which always send their function.
         *
         * @param functions the functions that the devices have
         * @return this builder
         * @throws NullPointerException if the argument is {@code null}
         */
        public Builder registerWrites(RegisterWrites functions) {
            this.registerWrites = Objects.requireNonNull(functions, "functions");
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
            if (channels != null && tcpOnly(chosen)) {
                throw new IllegalStateException(TCP_ONLY);
            }
            tolerances.clear();
            tolerances.addAll(chosen);
            return this;
        }

        private static boolean tcpOnly(Set<ClientTolerance> faults) {
            return faults.contains(ClientTolerance.UNIT_ID_MISMATCH) || faults.contains(ClientTolerance.PROTOCOL_ID);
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
         * Sets the executor that runs the time limits. Default: one daemon thread that all the clients of the
         * process share. A task only starts a virtual thread, so it does not hold the executor. The client does not shut
         * this executor down.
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

        /** The settings that {@link LineOptions} can replace. */
        LineSettings line() {
            return new LineSettings(frameSilence, asciiGap, turnaround, beforeRequest, localEcho);
        }

        Builder line(LineSettings line) {
            this.frameSilence = line.frameSilence();
            this.asciiGap = line.asciiCharacterTimeout();
            this.turnaround = line.turnaroundDelay();
            this.beforeRequest = line.silenceBeforeRequest();
            this.localEcho = line.localEcho();
            return this;
        }

        static Duration duration(Duration value, long minimumMillis) {
            if (value.toMillis() < minimumMillis || value.compareTo(Duration.ofHours(1)) > 0) {
                throw new IllegalArgumentException("duration out of range: " + value);
            }
            return value;
        }

        static int range(int value, int min, int max) {
            if (value < min || value > max) {
                throw new IllegalArgumentException("setting out of range " + min + "-" + max + ": " + value);
            }
            return value;
        }
    }
}
