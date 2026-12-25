package com.monindo.protocol.modbus.client;

import com.monindo.protocol.modbus.CoilValues;
import com.monindo.protocol.modbus.CommEventCounter;
import com.monindo.protocol.modbus.CommEventLog;
import com.monindo.protocol.modbus.DataBytes;
import com.monindo.protocol.modbus.DeviceIdentification;
import com.monindo.protocol.modbus.FileRecord;
import com.monindo.protocol.modbus.FileReference;
import com.monindo.protocol.modbus.FunctionCode;
import com.monindo.protocol.modbus.ModbusTimeoutException;
import com.monindo.protocol.modbus.RegisterValues;
import com.monindo.protocol.modbus.UnitId;
import com.monindo.protocol.modbus.UnitStatistics;
import com.monindo.protocol.modbus.client.internal.Plans;
import com.monindo.protocol.modbus.client.poll.ReadPlan;
import com.monindo.protocol.modbus.client.poll.Sample;
import com.monindo.protocol.modbus.codec.ModbusRequest;
import com.monindo.protocol.modbus.codec.ModbusResponse;
import com.monindo.protocol.modbus.points.Point;
import com.monindo.protocol.modbus.points.PointValue;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletionStage;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * One unit of a {@link ModbusClient}, with its own settings: a slave of a serial line, a device behind a gateway, or the
 * only device of a TCP connection. It has the operations of the client without the unit argument, and operations on
 * {@linkplain Point points}.
 *
 * {@snippet class=JavadocSnippetsTest region=unit-view}
 *
 * <p>{@link ModbusClient#unit(UnitId, UnitOptions)} makes a view. A view opens nothing and needs no close. Make one for
 * each unit, or make it again for each use. An instance is immutable and thread-safe.
 *
 * <p>The operations fail as those of the client: see {@linkplain ModbusClient##failures Failures}. An operation sends its
 * request once, except a read with {@linkplain UnitOptions.Builder#readRetries(int) read retries}.
 *
 * <h2 id="points">Points</h2>
 * <table class="striped">
 *   <caption>Operations on points</caption>
 *   <thead>
 *     <tr><th scope="col">Operation</th><th scope="col">What it does</th></tr>
 *   </thead>
 *   <tbody>
 *     <tr><th scope="row">{@link #read(ReadPlan) read}</th><td>reads the points of a {@link ReadPlan} once, with as few
 *         requests as possible</td></tr>
 *     <tr><th scope="row">{@link #write(Point, PointValue) write}</th><td>writes one point</td></tr>
 *     <tr><th scope="row">{@link #writeVerified(Point, PointValue) writeVerified}</th><td>writes one point, then reads
 *         it back</td></tr>
 *   </tbody>
 * </table>
 *
 * <p>A point that {@linkplain Point#unit() names another unit} is read or written there, with the settings of this view.
 */
public final class ModbusUnit {

    private final ModbusClient client;
    private final UnitId id;
    private final Limits limits;
    /** Who sends, on a line that several users share, or {@code null}. */
    private final Owner owner;

    ModbusUnit(ModbusClient client, UnitId id, Limits limits, Owner owner) {
        this.client = client;
        this.id = Objects.requireNonNull(id, "unit");
        this.limits = limits;
        this.owner = owner;
    }

    /**
     * Gives the unit that this view uses.
     *
     * @return the unit identifier, or the slave address on a serial line
     */
    public UnitId id() {
        return id;
    }

    /**
     * Gives the counters of this unit, for all the views of the client on it.
     *
     * @return a copy of the counters now
     */
    public UnitStatistics statistics() {
        return client.unitStatistics(id);
    }

    /**
     * Reads the points of a plan once.
     *
     * {@snippet class=JavadocSnippetsTest region=read-plan}
     *
     * @param plan the plan; use the same one for each cycle, because it remembers the requests that the device refused
     * @return a stage that completes with one result for each point, in the order of the points of the plan. A read that
     *         fails is a {@link Sample} with a failure, not a failed stage. A cancel of the stage stops the plan
     */
    public CompletionStage<List<Sample>> read(ReadPlan plan) {
        return read(plan, sample -> { });
    }

    /**
     * Reads the points of a plan once, and gives each result as soon as it is there.
     *
     * @param plan the plan; use the same one for each cycle, because it remembers the requests that the device refused
     * @param each gets each result, one at a time and in the order of the requests, on the
     *             {@linkplain ModbusClient.Builder#callbackExecutor callback executor} or on the calling thread; a slow
     *             receiver delays the next request of the plan. If it throws, the stage fails with its exception
     * @return a stage that completes with one result for each point, in the order of the points of the plan. A read that
     *         fails is a {@link Sample} with a failure, not a failed stage. A cancel of the stage stops the plan
     */
    public CompletionStage<List<Sample>> read(ReadPlan plan, Consumer<Sample> each) {
        Objects.requireNonNull(plan, "plan");
        Objects.requireNonNull(each, "each");
        return Plans.get().run(plan, this::sibling, id, each);
    }

    /**
     * Writes a point with one request. The client sends it once: see
     * {@linkplain ModbusClient##writes A write is sent once}.
     *
     * <table class="striped">
     *   <caption>Function of the request</caption>
     *   <thead>
     *     <tr><th scope="col">Point</th><th scope="col">Function</th></tr>
     *   </thead>
     *   <tbody>
     *     <tr><th scope="row">coil</th><td>05</td></tr>
     *     <tr><th scope="row">one holding register</th><td>06, or 16 with
     *         {@link RegisterWrites#MULTIPLE_ONLY}</td></tr>
     *     <tr><th scope="row">several holding registers</th><td>16; refused with
     *         {@link RegisterWrites#SINGLE_ONLY}</td></tr>
     *     <tr><th scope="row">{@linkplain Point#bit() one bit} of a holding register</th><td>22, only if
     *         {@link UnitOptions.Builder#maskWrite(boolean) maskWrite} permits it</td></tr>
     *   </tbody>
     * </table>
     *
     * <p>A device can have only one of the functions 06 and 16: tell the client with
     * {@link UnitOptions.Builder#registerWrites(RegisterWrites) registerWrites}. After exception 01 the client does not
     * try the other function.
     *
     * <p>The client never reads a register to change one bit of it and write it back: this could undo a change that the
     * device makes in between.
     *
     * @param point a coil or a holding register point
     * @param value the value in the units of the point
     * @return a stage that completes when the device confirms the write, or after the turnaround delay for a broadcast,
     *         or fails as described in {@linkplain ModbusClient##failures Failures}
     * @throws com.monindo.protocol.modbus.points.PointValueException if the point cannot be written or does not take the
     *                                  value; its reason tells which, and nothing is sent
     * @throws IllegalArgumentException if the point has more than 123 registers, or if the unit is 248 to 255 on a
     *                                  serial line
     */
    public CompletionStage<Void> write(Point point, PointValue value) {
        return at(point).send(PointWrite.of(point, value, limits).request());
    }

    /**
     * Writes a point, then reads it back to check that the device holds the value. The client sends no other request
     * between the two. Plain Modbus has no protection against a change on the network: a careful application checks an
     * important write in this way.
     *
     * {@snippet class=JavadocSnippetsTest region=write-verified}
     *
     * <p>The write is the one of {@link #write(Point, PointValue)}, with the same function: 05, 06, 16 or 22. It is sent once, and so is the read. The read gets a
     * new time limit. The client compares the registers as they are on the line, and for one bit of a register, that bit
     * only. The two requests count as one pending request.
     *
     * @param point a coil or a holding register point
     * @param value the value in the units of the point
     * @return a stage that completes with the value that was read back. If the write fails, the stage fails as described
     *         in {@linkplain ModbusClient##failures Failures}, and nothing is read. If the device confirmed the write
     *         and the read-back gives another value or fails, the stage fails with a {@link WriteNotVerifiedException}
     * @throws com.monindo.protocol.modbus.points.PointValueException if the point cannot be written or does not take the
     *                                  value; its reason tells which, and nothing is sent
     * @throws IllegalArgumentException if the point has more than 123 registers, or if the unit is not a slave address
     *                                  on a serial line
     */
    public CompletionStage<PointValue> writeVerified(Point point, PointValue value) {
        PointWrite write = PointWrite.of(point, value, limits);
        ModbusUnit unit = at(point);
        unit.checkOneSlave();
        return client.submit(new Pending<>(unit.id, write.request(), null, limits, owner, write.readBack()));
    }

    /**
     * Reads coils (function 01).
     *
     * @param address  the address of the first coil, 0 to 65535
     * @param quantity the number of coils, 1 to 2000; the range ends at address 65535 at the latest
     * @return a stage that completes with exactly {@code quantity} coil states, or fails as described in
     *         {@linkplain ModbusClient##failures Failures}
     * @throws IllegalArgumentException if an argument is out of range, or if the unit of this view is not a slave
     *                                  address on a serial line
     */
    public CompletionStage<CoilValues> readCoils(int address, int quantity) {
        return read(new ModbusRequest.ReadCoils(address, quantity),
                r -> ((ModbusResponse.ReadCoils) r).values());
    }

    /**
     * Reads discrete inputs (function 02).
     *
     * @param address  the address of the first input, 0 to 65535
     * @param quantity the number of inputs, 1 to 2000; the range ends at address 65535 at the latest
     * @return a stage that completes with exactly {@code quantity} input states, or fails as described in
     *         {@linkplain ModbusClient##failures Failures}
     * @throws IllegalArgumentException if an argument is out of range, or if the unit of this view is not a slave
     *                                  address on a serial line
     */
    public CompletionStage<CoilValues> readDiscreteInputs(int address, int quantity) {
        return read(new ModbusRequest.ReadDiscreteInputs(address, quantity),
                r -> ((ModbusResponse.ReadDiscreteInputs) r).values());
    }

    /**
     * Reads holding registers (function 03). {@link RegisterValues} gives typed values from the registers.
     *
     * @param address  the address of the first register, 0 to 65535
     * @param quantity the number of registers, 1 to 125; the range ends at address 65535 at the latest
     * @return a stage that completes with exactly {@code quantity} registers, or fails as described in
     *         {@linkplain ModbusClient##failures Failures}
     * @throws IllegalArgumentException if an argument is out of range, or if the unit of this view is not a slave
     *                                  address on a serial line
     */
    public CompletionStage<RegisterValues> readHoldingRegisters(int address, int quantity) {
        return read(new ModbusRequest.ReadHoldingRegisters(address, quantity),
                r -> ((ModbusResponse.ReadHoldingRegisters) r).values());
    }

    /**
     * Reads input registers (function 04). {@link RegisterValues} gives typed values from the registers.
     *
     * @param address  the address of the first register, 0 to 65535
     * @param quantity the number of registers, 1 to 125; the range ends at address 65535 at the latest
     * @return a stage that completes with exactly {@code quantity} registers, or fails as described in
     *         {@linkplain ModbusClient##failures Failures}
     * @throws IllegalArgumentException if an argument is out of range, or if the unit of this view is not a slave
     *                                  address on a serial line
     */
    public CompletionStage<RegisterValues> readInputRegisters(int address, int quantity) {
        return read(new ModbusRequest.ReadInputRegisters(address, quantity),
                r -> ((ModbusResponse.ReadInputRegisters) r).values());
    }

    /**
     * Writes one coil (function 05). The client sends it once: see
     * {@linkplain ModbusClient##writes A write is sent once}.
     *
     * @param address the address of the coil, 0 to 65535
     * @param on      the new state, {@code true} for on
     * @return a stage that completes when the server confirms the write, or after the turnaround delay for a broadcast,
     *         or fails as described in {@linkplain ModbusClient##failures Failures}
     * @throws IllegalArgumentException if an argument is out of range, or if the unit of this view is 248 to 255 on
     *                                  a serial line
     */
    public CompletionStage<Void> writeSingleCoil(int address, boolean on) {
        return send(new ModbusRequest.WriteSingleCoil(address, on));
    }

    /**
     * Writes one holding register (function 06). The client sends it once: see
     * {@linkplain ModbusClient##writes A write is sent once}.
     *
     * @param address the address of the register, 0 to 65535
     * @param value   the new value, 0 to 65535; for a signed or typed value, use
     *                {@link #writeMultipleRegisters(int, RegisterValues)} with a {@link RegisterValues.Builder}
     * @return a stage that completes when the server confirms the write, or after the turnaround delay for a broadcast,
     *         or fails as described in {@linkplain ModbusClient##failures Failures}
     * @throws IllegalArgumentException if an argument is out of range, or if the unit of this view is 248 to 255 on
     *                                  a serial line
     */
    public CompletionStage<Void> writeSingleRegister(int address, int value) {
        return send(new ModbusRequest.WriteSingleRegister(address, value));
    }

    /**
     * Writes consecutive coils (function 15). The client sends it once: see
     * {@linkplain ModbusClient##writes A write is sent once}.
     *
     * @param address the address of the first coil, 0 to 65535
     * @param values  the states, 1 to 1968; the range ends at address 65535 at the latest
     * @return a stage that completes when the server confirms the write, or after the turnaround delay for a broadcast,
     *         or fails as described in {@linkplain ModbusClient##failures Failures}
     * @throws IllegalArgumentException if an argument is out of range, or if the unit of this view is 248 to 255 on
     *                                  a serial line
     */
    public CompletionStage<Void> writeMultipleCoils(int address, CoilValues values) {
        return send(new ModbusRequest.WriteMultipleCoils(address, values));
    }

    /**
     * Writes consecutive holding registers (function 16). The client sends it once: see
     * {@linkplain ModbusClient##writes A write is sent once}.
     *
     * {@snippet :
     * RegisterValues setpoint = RegisterValues.builder().putFloat(21.5f, WordOrder.CDAB).build();
     * unit.writeMultipleRegisters(100, setpoint);   // registers 100 and 101
     * }
     *
     * @param address the address of the first register, 0 to 65535
     * @param values  the values, 1 to 123 registers; the range ends at address 65535 at the latest
     * @return a stage that completes when the server confirms the write, or after the turnaround delay for a broadcast,
     *         or fails as described in {@linkplain ModbusClient##failures Failures}
     * @throws IllegalArgumentException if an argument is out of range, or if the unit of this view is 248 to 255 on
     *                                  a serial line
     */
    public CompletionStage<Void> writeMultipleRegisters(int address, RegisterValues values) {
        return send(new ModbusRequest.WriteMultipleRegisters(address, values));
    }

    /**
     * Changes bits of one holding register (function 22). The server computes
     * {@code (current AND andMask) OR (orMask AND NOT andMask)}: a bit set in {@code andMask} keeps its value, and
     * the other bits take the bit of {@code orMask}. The client sends it once: see
     * {@linkplain ModbusClient##writes A write is sent once}.
     *
     * {@snippet :
     * unit.maskWriteRegister(7, 0xFFFE, 0x0001);   // set bit 0 of register 7, keep the other bits
     * }
     *
     * @param address the address of the register, 0 to 65535
     * @param andMask the bits to keep, 0 to 65535
     * @param orMask  the bits to set where {@code andMask} is 0, 0 to 65535
     * @return a stage that completes when the server confirms the write, or after the turnaround delay for a broadcast,
     *         or fails as described in {@linkplain ModbusClient##failures Failures}
     * @throws IllegalArgumentException if an argument is out of range, or if the unit of this view is 248 to 255 on
     *                                  a serial line
     */
    public CompletionStage<Void> maskWriteRegister(int address, int andMask, int orMask) {
        return send(new ModbusRequest.MaskWriteRegister(address, andMask, orMask));
    }

    /**
     * Writes holding registers, then reads holding registers, in one request (function 23). The server writes
     * first. The client sends it once, as for a write: see {@linkplain ModbusClient##writes A write is sent once}.
     *
     * @param readAddress  the address of the first register to read, 0 to 65535
     * @param readQuantity the number of registers to read, 1 to 125; the range ends at address 65535 at the latest
     * @param writeAddress the address of the first register to write, 0 to 65535
     * @param values       the values to write, 1 to 121 registers; the range ends at address 65535 at the latest
     * @return a stage that completes with exactly {@code readQuantity} registers, read after the write, or fails as
     *         described in {@linkplain ModbusClient##failures Failures}
     * @throws IllegalArgumentException if an argument is out of range, or if the unit of this view is not a slave
     *                                  address on a serial line
     */
    public CompletionStage<RegisterValues> readWriteMultipleRegisters(int readAddress, int readQuantity,
            int writeAddress, RegisterValues values) {
        return read(new ModbusRequest.ReadWriteMultipleRegisters(readAddress, readQuantity, writeAddress,
                values), r -> ((ModbusResponse.ReadWriteMultipleRegisters) r).values());
    }

    /**
     * Reads the content of a first-in-first-out queue of registers (function 24). The server does not remove the
     * items from the queue.
     *
     * @param address the address of the FIFO pointer register, 0 to 65535
     * @return a stage that completes with the queued registers, 0 to 31, in the order of the queue, or fails as
     *         described in {@linkplain ModbusClient##failures Failures}
     * @throws IllegalArgumentException if an argument is out of range, or if the unit of this view is not a slave
     *                                  address on a serial line
     */
    public CompletionStage<RegisterValues> readFifoQueue(int address) {
        return read(new ModbusRequest.ReadFifoQueue(address),
                r -> ((ModbusResponse.ReadFifoQueue) r).values());
    }

    /**
     * Reads ranges of file records (function 20).
     *
     * @param references the ranges, 1 to 35; the answer must fit in one PDU, which is 253 bytes
     * @return a stage that completes with the content of each range, in the order of {@code references}, or fails as
     *         described in {@linkplain ModbusClient##failures Failures}
     * @throws IllegalArgumentException if an argument is out of range, or if the unit of this view is not a slave
     *                                  address on a serial line
     */
    public CompletionStage<List<RegisterValues>> readFileRecord(List<FileReference> references) {
        return read(new ModbusRequest.ReadFileRecord(references),
                r -> ((ModbusResponse.ReadFileRecord) r).records());
    }

    /**
     * Writes ranges of file records (function 21). The client sends it once: see
     * {@linkplain ModbusClient##writes A write is sent once}.
     *
     * @param records the ranges with their content, at least one; each range takes 7 bytes plus 2 bytes for each
     *                register, and all ranges together take at most 251 bytes
     * @return a stage that completes when the server confirms the write, or after the turnaround delay for a broadcast,
     *         or fails as described in {@linkplain ModbusClient##failures Failures}
     * @throws IllegalArgumentException if an argument is out of range, or if the unit of this view is 248 to 255 on
     *                                  a serial line
     */
    public CompletionStage<Void> writeFileRecord(List<FileRecord> records) {
        return send(new ModbusRequest.WriteFileRecord(records));
    }

    /**
     * Reads identification objects of the device (function 43, MEI type 14), with one request. One answer can hold
     * only a part of the objects: if {@link DeviceIdentification#moreFollows()} is {@code true}, ask again from
     * {@link DeviceIdentification#nextObjectId()}.
     *
     * @param accessCode 1 for the basic objects, 2 for the regular objects, 3 for the extended objects, or 4 for
     *                   the one object {@code objectId}
     * @param objectId   the first object to read, or with access code 4 the object to read, 0 to 255
     * @return a stage that completes with the objects of this answer, or fails as described in
     *         {@linkplain ModbusClient##failures Failures}
     * @throws IllegalArgumentException if an argument is out of range, or if the unit of this view is not a slave
     *                                  address on a serial line
     */
    public CompletionStage<DeviceIdentification> readDeviceIdentification(int accessCode, int objectId) {
        return read(new ModbusRequest.ReadDeviceIdentification(accessCode, objectId),
                r -> ((ModbusResponse.ReadDeviceIdentification) r).identification());
    }

    /**
     * Sends a request of function 43 (Encapsulated Interface Transport) with another MEI type than 14. The client
     * sends it once, as for a write.
     *
     * @param meiType the MEI type, 0 to 255, not 14
     * @param data    the request data after the MEI type, at most 251 bytes
     * @return a stage that completes with the response data after the MEI type, or fails as described in
     *         {@linkplain ModbusClient##failures Failures}
     * @throws IllegalArgumentException if an argument is out of range, or if the unit of this view is not a slave
     *                                  address on a serial line
     */
    public CompletionStage<DataBytes> encapsulatedInterface(int meiType, DataBytes data) {
        return read(new ModbusRequest.EncapsulatedInterface(meiType, data),
                r -> ((ModbusResponse.EncapsulatedInterface) r).data());
    }

    /**
     * Reads the eight exception status outputs of a serial line device (function 07). The meaning of each bit
     * depends on the device.
     *
     * @return a stage that completes with the 8 status bits, 0 to 255, or fails as described in
     *         {@linkplain ModbusClient##failures Failures}
     * @throws IllegalArgumentException if an argument is out of range, or if the unit of this view is not a slave
     *                                  address on a serial line
     */
    public CompletionStage<Integer> readExceptionStatus() {
        return read(new ModbusRequest.ReadExceptionStatus(),
                r -> ((ModbusResponse.ReadExceptionStatus) r).status());
    }

    /**
     * Sends a diagnostics request to a serial line device (function 08). The client sends it once, as for a write,
     * because some sub-functions change the device. Sub-function 04 (force listen only mode) gets no answer:
     * its stage fails with a {@link ModbusTimeoutException}.
     *
     * {@snippet :
     * // Sub-function 0 returns the query data: the same two bytes.
     * DataBytes echo = ModbusClient.await(unit.diagnostics(0, DataBytes.of((byte) 0xA5, (byte) 0x37)));
     * }
     *
     * @param subFunction the sub-function, 0 to 65535
     * @param data        the data of the sub-function: two bytes, or up to 250 bytes for sub-function 0
     * @return a stage that completes with the data of the answer, or fails as described in
     *         {@linkplain ModbusClient##failures Failures}
     * @throws IllegalArgumentException if an argument is out of range, or if the unit of this view is not a slave
     *                                  address on a serial line
     */
    public CompletionStage<DataBytes> diagnostics(int subFunction, DataBytes data) {
        return read(new ModbusRequest.Diagnostics(subFunction, data),
                r -> ((ModbusResponse.Diagnostics) r).data());
    }

    /**
     * Reads the communication event counter of a serial line device (function 11). The client sends it once, as for
     * a write.
     *
     * @return a stage that completes with the status and the counter, or fails as described in
     *         {@linkplain ModbusClient##failures Failures}
     * @throws IllegalArgumentException if an argument is out of range, or if the unit of this view is not a slave
     *                                  address on a serial line
     */
    public CompletionStage<CommEventCounter> getCommEventCounter() {
        return read(new ModbusRequest.GetCommEventCounter(), r -> {
            var c = (ModbusResponse.GetCommEventCounter) r;
            return new CommEventCounter(c.status(), c.eventCount());
        });
    }

    /**
     * Reads the communication event log of a serial line device (function 12). The client sends it once, as for a
     * write.
     *
     * @return a stage that completes with the counters and the last events, or fails as described in
     *         {@linkplain ModbusClient##failures Failures}
     * @throws IllegalArgumentException if an argument is out of range, or if the unit of this view is not a slave
     *                                  address on a serial line
     */
    public CompletionStage<CommEventLog> getCommEventLog() {
        return read(new ModbusRequest.GetCommEventLog(), r -> {
            var c = (ModbusResponse.GetCommEventLog) r;
            return new CommEventLog(c.status(), c.eventCount(), c.messageCount(), c.events());
        });
    }

    /**
     * Reads the description of a serial line device (function 17): its type, its run status and other data that
     * depend on the device.
     *
     * @return a stage that completes with the bytes of the answer after the byte count, or fails as described in
     *         {@linkplain ModbusClient##failures Failures}
     * @throws IllegalArgumentException if an argument is out of range, or if the unit of this view is not a slave
     *                                  address on a serial line
     */
    public CompletionStage<DataBytes> reportServerId() {
        return read(new ModbusRequest.ReportServerId(), r -> ((ModbusResponse.ReportServerId) r).data());
    }

    /**
     * Sends a request with a function code that the specification does not define, for example a code in a
     * {@linkplain FunctionCode#isUserDefined() user-defined range}. The client sends it once, as for a write.
     *
     * @param function the function code; not a code that {@link FunctionCode#defined()} lists
     * @param data     the request data after the function code, at most 252 bytes
     * @return a stage that completes with the response data after the function code, or fails as described in
     *         {@linkplain ModbusClient##failures Failures}
     * @throws IllegalArgumentException if the function code is defined, if the data is too long, or if the unit of
     *                                  this view is not a slave address on a serial line
     */
    public CompletionStage<DataBytes> custom(FunctionCode function, DataBytes data) {
        return read(new ModbusRequest.Raw(function, data), r -> ((ModbusResponse.Raw) r).data());
    }

    /** The view for a point: this one, or the one of the unit that the point names. */
    private ModbusUnit at(Point point) {
        return point.unit().map(this::sibling).orElse(this);
    }

    private ModbusUnit sibling(UnitId other) {
        return other.equals(id) ? this : new ModbusUnit(client, other, limits, owner);
    }

    private void checkOneSlave() {
        if (client.isSerial() && id.equals(UnitId.BROADCAST)) {
            throw new IllegalArgumentException("a broadcast gets no answer: unit 0 is only for writes");
        }
    }

    private CompletionStage<Void> send(ModbusRequest request) {
        return client.submit(new Pending<>(id, request, r -> null, limits, owner, null));
    }

    private <T> CompletionStage<T> read(ModbusRequest request, Function<ModbusResponse, T> map) {
        checkOneSlave();
        return client.submit(new Pending<>(id, request, map, limits, owner, null));
    }

    @Override
    public String toString() {
        return "ModbusUnit[" + id.value() + "]";
    }
}
