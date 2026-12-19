# Client reference

`com.monindo.protocol.modbus.client.ModbusClient`. The class is thread-safe.

## Creation

| Method | Line |
|---|---|
| `tcp(host)` | Modbus TCP, port 502, or 802 with TLS |
| `tcp(host, port)` | Modbus TCP on a chosen port |
| `serial(channels, mode, settings)` | RTU or ASCII |

## Operations

Each operation returns a `CompletionStage`. It completes exactly once, within the request time limit, also after
`close()`. To cancel, cancel `toCompletableFuture()`. A cancelled write can still be on its way.

| Operations | Function codes |
|---|---|
| `readCoils`, `readDiscreteInputs`, `readHoldingRegisters`, `readInputRegisters` | 01 to 04 |
| `writeSingleCoil`, `writeSingleRegister`, `writeMultipleCoils`, `writeMultipleRegisters` | 05, 06, 15, 16 |
| `maskWriteRegister`, `readWriteMultipleRegisters`, `readFifoQueue` | 22, 23, 24 |
| `readFileRecord`, `writeFileRecord` | 20, 21 |
| `readDeviceIdentification`, `encapsulatedInterface` | 43 |
| `readExceptionStatus`, `diagnostics`, `getCommEventCounter`, `getCommEventLog`, `reportServerId` | 07, 08, 11, 12, 17 |
| `custom` | codes that the standard does not define |

## Settings

| Builder method | Default | Range |
|---|---|---|
| `requestTimeout` | 3 s | 1 ms to 1 h |
| `connectTimeout` | 3 s | 1 ms to 1 h |
| `reconnectDelay` | 1 s | 0 to 1 h |
| `autoReconnect` | on | |
| `maxInFlight` | 1 | 1 to 16 |
| `maxPendingRequests` | 64 | 1 to 10000 |
| `readRetries` | 0 | 0 to 5 |
| `frameSilence` | 50 ms | 1 ms to 1 h |
| `asciiCharacterTimeout` | 1 s | 1 ms to 1 h |
| `turnaroundDelay` | 100 ms | 0 to 1 h |
| `tolerate` | none | see [Tolerances](#tolerances) |
| `anomalyReports` | off | see [Report a protocol anomaly](report-a-protocol-anomaly.md) |
| `tls`, `listener`, `callbackExecutor`, `scheduler` | none | |

The request time limit starts when you call the operation, so it includes the time in the queue.

## Rules

- A write is sent once. A retry applies only to reads.
- After three requests in a row without answer, the client opens the connection again.
- A serial line has one request at a time.
- A broadcast is only for writes.
- Callbacks that do not return are limited to the pending limit plus 16; more requests then fail.

## Tolerances

A refusal by strict mode says which flag to add, in the log and in the exception.

`tolerate(ClientTolerance...)` accepts faults of a device. By default the client accepts none. Each call replaces the
previous one.

| `ClientTolerance` | The client accepts | Applies to |
|---|---|---|
| `UNIT_ID_MISMATCH` | a response with another unit id | TCP |
| `PROTOCOL_ID` | a response whose protocol id is not 0 | TCP |
| `WRITE_ECHO_MISMATCH` | a write confirmation for the requested address with another value, mask or quantity | all |
| `EXTRA_DATA` | more coils or registers than requested; it gives the requested number | all |
| `TRAILING_BYTES` | bytes after the end of the response PDU | all |

No tolerance accepts another function code, another address, or less data than requested.
On a serial line, the address of a slave is always checked.

## Speed

Keep `maxInFlight` at 1 for a device that does not accept several requests. Raise it only if the manual permits it.
