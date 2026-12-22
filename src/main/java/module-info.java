/**
 * The Modbus client (master): it reads and writes the data of Modbus devices over Modbus TCP, Modbus/TCP Security
 * (TLS), and RTU or ASCII on a serial line or through a gateway.
 *
 * {@snippet id=quick-start :
 * try (ModbusClient client = ModbusClient.tcp("192.0.2.10").build()) {
 *     client.connect().toCompletableFuture().join();
 *     UnitId unit = new UnitId(1);
 *
 *     // Holding registers 0 to 3: a float, then an unsigned 32-bit counter, low word first.
 *     RegisterValues registers = client.readHoldingRegisters(unit, 0, 4).toCompletableFuture().join();
 *     float temperature = registers.getFloat(0, WordOrder.CDAB);
 *     long starts = registers.getUint32(2, WordOrder.CDAB);
 *
 *     client.writeSingleRegister(unit, 10, 500).toCompletableFuture().join();
 * }
 * }
 *
 * <h2>Where to start</h2>
 * <ul>
 *   <li>{@link com.monindo.protocol.modbus.client.ModbusClient}: create a client, connect, read and write. Its
 *       description lists the operations, the failures and the rules for threads.</li>
 *   <li>{@link com.monindo.protocol.modbus.RegisterValues}: get typed values from registers, and put them in
 *       registers: integers, floats, values with decimals and text.</li>
 *   <li>{@link com.monindo.protocol.modbus.client.poll.Poller}: read named points on a schedule, and write them.</li>
 *   <li>{@link com.monindo.protocol.modbus.client.ClientTolerance}: accept a known fault of a device.</li>
 *   <li>{@link com.monindo.protocol.modbus.serial.SerialChannel}: the interface of a serial line. For a serial port
 *       of this computer, add the module {@code com.monindo.protocol.modbus.serial.jserialcomm}.</li>
 * </ul>
 *
 * <h2>Design</h2>
 * <ul>
 *   <li>Strict: the client checks each answer against its request. A faulty answer gives a failure, not wrong
 *       data.</li>
 *   <li>A write is sent once. Only reads are sent again, and only if the application asks for it.</li>
 *   <li>Asynchronous and thread-safe: each operation returns a {@link java.util.concurrent.CompletionStage} that
 *       completes once, within its time limit.</li>
 *   <li>Bounded: each queue and each wait has a limit.</li>
 *   <li>No dependency outside the JDK and the module {@code com.monindo.protocol.modbus.common}, which this module
 *       requires transitively.</li>
 * </ul>
 *
 * @spec https://www.modbus.org/file/secure/modbusprotocolspecification.pdf
 *       MODBUS Application Protocol Specification V1.1b3
 */
module com.monindo.protocol.modbus.client {
    requires transitive com.monindo.protocol.modbus.common;

    exports com.monindo.protocol.modbus.client;
    exports com.monindo.protocol.modbus.client.poll;
}
