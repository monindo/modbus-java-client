# Verify a write

A device can confirm a write and keep another value, for example when the value is over its limit. This guide shows how
to read the value back.

1. Name the point.

   ```java
   Point setpoint = Point.holdingRegister("setpoint", 10).scale(new BigDecimal("0.1")).build();
   ```

2. Write and verify. The client writes once, then reads the same registers. It sends no other request in between.

   ```java
   ModbusUnit unit = client.unit(new UnitId(1));
   PointValue held = ModbusClient.await(unit.writeVerified(setpoint, PointValue.of(21)));
   ```

3. Handle each failure.

   | Failure | The device | What to do |
   |---|---|---|
   | `WriteNotVerifiedException` with a `readBack()` | confirmed the write, and holds another value | show both values |
   | `WriteNotVerifiedException` without a `readBack()` | confirmed the write; the read failed | read again later |
   | another failure, `delivery()` is `NOT_SENT` | did not get the write | send it again if you want |
   | another failure, `delivery()` is `UNKNOWN` | can have done the write | read the value |
   | `ModbusExceptionResponse` | refused the write | look at the exception code |

Do not use `writeVerified` for a register that changes by itself, or for a command that the device resets to 0.

## Write to a device that has only function 06 or only function 16

The client writes one register with function 06 and several registers with function 16. Some devices have only one of
these functions. They refuse the other one: `ModbusExceptionResponse` with `Exception 1 (IllegalFunction)`.

1. Read in the manual of the device which functions it has. Exception 01 can also mean that the device refuses writes.
2. Choose the setting.

   | The device has | Setting |
   |---|---|
   | function 16 only | `RegisterWrites.MULTIPLE_ONLY` |
   | function 06 only | `RegisterWrites.SINGLE_ONLY` |

3. Give it to the unit.

   ```java
   ModbusUnit unit = client.unit(new UnitId(1),
           UnitOptions.builder().registerWrites(RegisterWrites.MULTIPLE_ONLY).build());
   ModbusClient.await(unit.writeVerified(setpoint, PointValue.of(21)));
   ```

If all devices of the client are the same, use `registerWrites` of the client builder.

With `SINGLE_ONLY`, the client refuses a value of several registers, for example a `FLOAT32`, before it sends a byte. It
does not divide the value: between two writes, the device would hold a part of the old value and a part of the new one.

## Write one bit of a register

The client writes a bit with function 22, and only when you permit it. Not all devices have this function.

```java
Point enable = Point.holdingRegister("enable", 20).bit(3).build();
ModbusUnit unit = client.unit(new UnitId(1), UnitOptions.builder().maskWrite(true).build());
ModbusClient.await(unit.writeVerified(enable, PointValue.of(true)));
```

Without `maskWrite(true)`, the client refuses the write before it sends a byte. It never reads the register, changes the
bit and writes the register: another master could change the register between the two.
