package com.monindo.protocol.modbus.client;

/**
 * The functions that a device has to write holding registers: 06 (write single register, section 6.6), 16
 * (write multiple registers, section 6.12) or both. A device can have only one of them. It then answers the other one with
 * {@linkplain com.monindo.protocol.modbus.ExceptionCode#ILLEGAL_FUNCTION exception 01}.
 *
 * {@snippet class=JavadocSnippetsTest region=register-writes}
 *
 * <table class="striped">
 *   <caption>Function of the write of a point</caption>
 *   <thead>
 *     <tr><th scope="col">Value</th><th scope="col">Point of one register</th>
 *         <th scope="col">Point of several registers</th></tr>
 *   </thead>
 *   <tbody>
 *     <tr><th scope="row">{@link #BOTH}, the default</th><td>06</td><td>16</td></tr>
 *     <tr><th scope="row">{@link #SINGLE_ONLY}</th><td>06</td><td>refused, nothing is sent</td></tr>
 *     <tr><th scope="row">{@link #MULTIPLE_ONLY}</th><td>16</td><td>16</td></tr>
 *   </tbody>
 * </table>
 *
 * <p>The setting applies to {@link ModbusUnit#write write} and {@link ModbusUnit#writeVerified writeVerified} of a
 * holding register point. It does not apply to:
 * <ul>
 *   <li>the methods with the name of a function, such as {@link ModbusUnit#writeSingleRegister writeSingleRegister}:
 *       they always send that function;</li>
 *   <li>one bit of a register: see {@link UnitOptions.Builder#maskWrite(boolean)};</li>
 *   <li>coils: the write of a coil point is always function 05.</li>
 * </ul>
 *
 * <p>The client never tries the other function after exception 01, because a write is sent once.
 *
 * @see ModbusClient.Builder#registerWrites(RegisterWrites)
 * @see UnitOptions.Builder#registerWrites(RegisterWrites)
 * @spec https://www.modbus.org/file/secure/modbusprotocolspecification.pdf
 *       MODBUS Application Protocol Specification V1.1b3
 */
public enum RegisterWrites {

    /** The device has functions 06 and 16. */
    BOTH,

    /**
     * The device has function 06 only. The client refuses the write of a value of several registers before it sends a
     * byte. It never sends such a value with several functions 06: between two of them, the device would hold a part of
     * the old value and a part of the new one.
     */
    SINGLE_ONLY,

    /** The device has function 16 only. The client also uses it for one register. */
    MULTIPLE_ONLY
}
