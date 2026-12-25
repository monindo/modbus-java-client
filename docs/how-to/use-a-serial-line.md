# Use a serial line or a gateway

This guide shows how to use RTU or ASCII.

1. Choose a source of channels. The client asks it for a new channel each time it opens the line.

   For a serial port of the computer, add the module `modbus-serial-jserialcomm`:

   ```java
   Supplier<SerialChannel> line = () -> JSerialCommChannel.of("/dev/ttyUSB0");
   ```

   For a gateway that carries serial frames over TCP:

   ```java
   Supplier<SerialChannel> line = () -> SocketSerialChannel.connectTo(
           new InetSocketAddress("192.0.2.20", 4001), Duration.ofSeconds(3));
   ```

2. Create the client with the settings of the devices.

   ```java
   ModbusClient client = ModbusClient.serial(line, SerialMode.RTU, SerialSettings.of(19200, Parity.EVEN))
           .anomalyReports(true)
           .build();
   ```

3. Connect, then read and write with the address of each slave (1 to 247).

4. To write to all slaves, use `UnitId.BROADCAST`. Slaves do not answer, so the result does not show success.

To use one port in several parts of the application, see [Share a serial port](share-a-serial-port.md).

## Find why a device does not answer

`received()` of the `ModbusTimeoutException` tells what the line brought:

| `received()` | Check |
|---|---|
| empty | the power, the wires and the address of the device |
| `WRONG_CHECK` | the wires, the end resistors and noise; raise `frameSilence` |
| `INVALID_BYTES` | the speed, the parity and the stop bits |
| `OTHER_UNIT` | two devices with one address, or an answer that came too late |

If a device answers only the first request, it can need more time between two requests. Set
`silenceBeforeRequest(Duration.ofMillis(50))` and adjust it.

With several ports in `SerialLines`, [give each line its own options](share-a-serial-port.md#give-a-line-its-own-options).

## Remove the echo of the adapter

Some RS-485 adapters with two wires return the bytes that they send. The confirmation of a write of one value has the
same bytes as the request. So with an echo, **a write to a device that is not there looks good**.

1. Write one register to an address without a device.
2. If the write succeeds, the adapter has an echo. Turn it off on the adapter, or set `localEcho(true)`.
   With `SerialLines`, set it in the [options of the line](share-a-serial-port.md#give-a-line-its-own-options).
3. Write again. The write must end with a time-out.

Do not set `localEcho(true)` without an echo: the client takes the confirmation for the echo, and the write ends with
a time-out.

## Set the request time limit above the slowest reply

A serial frame has no transaction id. A reply that comes after the time limit looks like the answer of the next
request to the same device.

After a request without a valid reply, the client discards input before its next request to the same device. It does
this until half the time limit, at most 1 s, after the failure. Requests to other devices do not wait.

The client cannot recognize a reply that comes later than that. Set `responseTimeout`, or `requestTimeout`, above the slowest reply of your
devices.
