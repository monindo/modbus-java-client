# Client reference

`com.monindo.protocol.modbus.client.ModbusClient`. The class is thread-safe.

## Creation

| Method | Line |
|---|---|
| `tcp(host)` | Modbus TCP, port 502, or 802 with TLS |
| `tcp(host, port)` | Modbus TCP on a chosen port |
| `serial(channels, mode, settings)` | RTU or ASCII |

`unit(id)` gives a [view of one unit](unit.md), with its own settings, points and verified writes.

`await(stage)` waits for a result. It throws the `ModbusException` itself. After an interrupt, it cancels the request
and throws `CancellationException`.

`SerialLines` gives one serial port to several users: see
[Share a serial port](../how-to/share-a-serial-port.md).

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
| `responseTimeout` | none | 1 ms to 1 h |
| `connectTimeout` | 3 s | 1 ms to 1 h |
| `reconnectDelay` | 1 s | 0 to 1 h |
| `reconnectJitter` | 0.2 | 0 to 1 |
| `autoReconnect` | on | |
| `addressResolver` | the resolver of the JDK | TCP only |
| `maxInFlight` | 1 | 1 to 16 |
| `maxPendingRequests` | 64 | 1 to 10000 |
| `readRetries` | 0 | 0 to 5 |
| `frameSilence` | 50 ms | 1 ms to 1 h |
| `asciiCharacterTimeout` | 1 s | 1 ms to 1 h |
| `turnaroundDelay` | 100 ms | 0 to 1 h |
| `silenceBeforeRequest` | the silence of the standard | 0 to 1 h; serial only |
| `localEcho` | off | serial only |
| `maskWrite` | off | |
| `registerWrites` | `BOTH` | see [Register writes](unit.md#register-writes) |
| `tolerate` | none | see [Tolerances](#tolerances) |
| `anomalyReports` | off | see [Report a protocol anomaly](../how-to/report-a-protocol-anomaly.md) |
| `tls`, `listener`, `callbackExecutor`, `scheduler` | none | |

### Time limits

`requestTimeout` starts when you call the operation, so it includes the time in the queue. `responseTimeout` starts
when the request is sent. The first limit that ends gives a `ModbusTimeoutException`. Each attempt of a read has its
own `responseTimeout`; `requestTimeout` is for all of them.

### Connection

- `addressResolver` gives the address for each connection, also for a reconnection. When it throws `IOException`, the
  client does not connect. TLS checks the certificate against the host name of the builder.
- The time between two attempts is `reconnectDelay` plus a random part, at most `reconnectJitter` times the delay. Many
  clients then do not connect at the same moment.
- After a first `connect()` that failed, the next request opens the connection, with `autoReconnect`.

### Serial line

- `silenceBeforeRequest` is for devices that need more time between two requests. The client uses the longer one of
  this value and the silence of the standard.
- `localEcho` is for an adapter that returns the bytes that it sends. See
  [Use a serial line or a gateway](../how-to/use-a-serial-line.md#remove-the-echo-of-the-adapter).

## LineOptions

The settings of one port of `SerialLines`. Build them with `LineOptions.builder()` and give them to `join`. A setting
that you do not give comes from the second argument of `SerialLines.of`, or else from the defaults above.

| Setting | Range | Effect |
|---|---|---|
| `frameSilence` | 1 ms to 1 h | RTU only |
| `asciiCharacterTimeout` | 1 ms to 1 h | ASCII only |
| `turnaroundDelay` | 0 to 1 h | RTU and ASCII |
| `silenceBeforeRequest` | 0 to 1 h | RTU and ASCII |
| `localEcho` | on or off | RTU and ASCII |

`join` compares the values that apply with those in use on the port. Another value gives `IllegalStateException`.

- A setting that you do not give is equal to the same value given explicitly.
- In RTU, a silence shorter than the silence of the standard counts as the silence of the standard.
- A setting without effect in the mode is not compared.

## Threads

- A TCP connection uses virtual threads. A serial line uses one platform thread.
- All clients share one timer thread. `scheduler` replaces it.

## Rules

- A write is sent once. A retry applies only to reads.
- After three requests in a row without answer, the client opens the connection again.
  A cancelled request counts when its time limit is over and the server sent nothing after the cancel.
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
