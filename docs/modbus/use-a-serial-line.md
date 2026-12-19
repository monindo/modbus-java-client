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

If requests end with a time-out and the statistics show checksum errors, raise `frameSilence` or check the line
settings.

## Set the request time limit above the slowest reply

A serial frame has no transaction id. A reply that comes after the time limit looks like the answer of the next
request to the same device.

After a request without a valid reply, the client discards input before its next request to the same device. It does
this until half the time limit, at most 1 s, after the failure. Requests to other devices do not wait.

The client cannot recognize a reply that comes later than that. Set `requestTimeout` above the slowest reply of your
devices.
