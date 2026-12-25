# Share a serial port

A serial port opens once. This guide shows how several parts of an application use the devices of one line.

1. Create one `SerialLines` for the application. Give the function that makes a channel from the name of a port. The
   second argument sets the builder of each line.

   ```java
   SerialLines lines = SerialLines.of(JSerialCommChannel::of,
           builder -> builder.responseTimeout(Duration.ofMillis(500)));
   ```

2. Join the port for each device. The first `join` creates the line. All users of a port give the same settings.
   For a line with an echo or a slow adapter, see [Give a line its own options](#give-a-line-its-own-options).

   ```java
   SerialLines.Lease pump = lines.join("/dev/ttyUSB0", SerialMode.RTU, SerialSettings.of(9600, Parity.EVEN));
   ```

3. Connect, then use the units.

   ```java
   ModbusClient.await(pump.connect());
   ModbusUnit unit = pump.unit(new UnitId(1));
   RegisterValues values = ModbusClient.await(unit.readHoldingRegisters(0, 4));
   ```

4. Close the lease when the device is not needed. Its requests fail at once. The last lease closes the port.

   ```java
   pump.close();
   ```

If `join` gives `IllegalStateException`, another user has the port with another mode, other settings or other options.
The message has both values. Give the same values to all users of the port, or close the other leases first.

Always use the same name for a port. `SerialLines` does not know that two names are the same port, for example a link
in `/dev/serial/by-id` and `/dev/ttyUSB0`.

## Give a line its own options

The second argument of `SerialLines.of` applies to all ports. When one line needs other values, give `LineOptions` to
`join`:

```java
LineOptions adapter = LineOptions.builder()
        .silenceBeforeRequest(Duration.ofMillis(20))
        .localEcho(true)
        .build();
SerialLines.Lease pump = lines.join("/dev/ttyUSB0", SerialMode.RTU, settings, adapter);
```

Give the same options to each `join` of this port. A `join` with other values is refused, for example with
`the port /dev/ttyUSB0 is in use with localEcho true, not false`.

The [reference](../reference/client-api.md#lineoptions) has all the options. To know if an adapter has an echo, see
[Remove the echo of the adapter](use-a-serial-line.md#remove-the-echo-of-the-adapter).

## Keep a slow or silent device from the others

A line has one request at a time, so a silent device uses the time of the others.

- Set `responseTimeout` a little above the slowest answer. It starts when the request is sent, so the time in the
  queue does not count.
- Give a slow device its own time limit with `UnitOptions`:

  ```java
  ModbusUnit slow = pump.unit(new UnitId(7), UnitOptions.builder().responseTimeout(Duration.ofSeconds(2)).build());
  ```

- Read with a [read plan](../reference/read-plan.md): a unit that does not answer costs one time limit in each cycle.
