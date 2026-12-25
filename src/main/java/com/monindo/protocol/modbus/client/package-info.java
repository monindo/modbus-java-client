/**
 * The Modbus client (master) over Modbus TCP, Modbus/TCP Security and serial lines. Start with
 * {@link ModbusClient}.
 *
 * {@snippet class=JavadocSnippetsTest region=quick-start}
 *
 * <p>The values that requests and answers carry, such as {@link com.monindo.protocol.modbus.RegisterValues} and
 * {@link com.monindo.protocol.modbus.UnitId}, and the failures, such as
 * {@link com.monindo.protocol.modbus.ModbusTimeoutException}, are in the module
 * {@code com.monindo.protocol.modbus.common}.
 *
 * <p>{@link com.monindo.protocol.modbus.client.ModbusUnit} is one unit of a client, with its own settings, reads of many
 * points and writes that are read back. {@link com.monindo.protocol.modbus.client.SerialLines} shares a serial port
 * between several parts of an application, and {@link com.monindo.protocol.modbus.client.LineOptions} has the settings of
 * one line.
 * {@link com.monindo.protocol.modbus.client.RegisterWrites} is for a device that has only one of the two functions that
 * write registers.
 */
package com.monindo.protocol.modbus.client;
