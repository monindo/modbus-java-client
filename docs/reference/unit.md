# Unit reference

`com.monindo.protocol.modbus.client.ModbusUnit` is one unit of a client. `client.unit(id)` and
`client.unit(id, options)` give it. It is immutable and thread-safe, it opens nothing, and there is nothing to close.

## Operations

It has the [operations of the client](client-api.md#operations) without the unit id, and these:

| Method | Result |
|---|---|
| `write(point, value)` | function 05 for a coil, 06 for one register, 16 for several, 22 for a bit; sent once. `registerWrites` changes 06 and 16 |
| `writeVerified(point, value)` | the same, then a read of the same items; the value that the device holds |
| `read(plan)` | the samples of a [read plan](read-plan.md), in the order of its points |
| `read(plan, receiver)` | the same, and gives each sample to the receiver when it arrives |
| `id()` | the unit id |
| `statistics()` | the counters of this unit id |

A point that names a unit goes to that unit, with the options of this one.

A value that the point cannot take gives `PointValueException` at once. Nothing is sent.

## UnitOptions

Build it with `UnitOptions.builder()`. A setting that you do not give comes from the client.

| Setting | Range |
|---|---|
| `responseTimeout` | 1 ms to 1 h |
| `readRetries` | 0 to 5 |
| `tolerate` | see [Tolerances](client-api.md#tolerances); it replaces the ones of the client |
| `maskWrite` | permits function 22 for a bit |
| `registerWrites` | the functions that the device has: see [Register writes](#register-writes) |

## Register writes

| `RegisterWrites` | The device has | Point of one register | Point of several registers |
|---|---|---|---|
| `BOTH`, the default | 06 and 16 | function 06 | function 16 |
| `SINGLE_ONLY` | 06 | function 06 | `PointValueException` with `NOT_WRITABLE`; nothing is sent |
| `MULTIPLE_ONLY` | 16 | function 16 | function 16 |

- The setting applies to `write` and `writeVerified` of a holding register point. It does not apply to coils or bits.
- `writeSingleRegister`, `writeMultipleRegisters` and `readWriteMultipleRegisters` always send their function.
- After exception 01, the client does not try the other function.

## Verified writes

- The client compares the registers, not the numbers.
- The write is sent once and the read once, also with `readRetries`.
- No other request of the same client goes between the two. Another master can still write.
- `WriteNotVerifiedException` has `written()`, `readBack()` and the registers of both. When the read failed,
  `readBack()` is empty and `getCause()` tells why.
- A broadcast cannot be verified.
