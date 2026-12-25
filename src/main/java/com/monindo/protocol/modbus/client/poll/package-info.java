/**
 * Polling: read {@linkplain com.monindo.protocol.modbus.points.Point points} of a device on a schedule, and write them
 * by name.
 *
 * <p>Start with {@link com.monindo.protocol.modbus.client.poll.Poller}. It uses a connected
 * {@link com.monindo.protocol.modbus.client.ModbusClient}, merges points that are next to each other into one
 * request, and gives a {@link com.monindo.protocol.modbus.client.poll.Sample} for each point.
 *
 * <p>An application that has its own schedule uses a {@link com.monindo.protocol.modbus.client.poll.ReadPlan} in place
 * of a poller.
 */
package com.monindo.protocol.modbus.client.poll;
