# Work with a faulty device

The client is strict by default. Some devices do not follow the protocol. A tolerance is a builder flag that accepts
one kind of fault: `.tolerate(ClientTolerance.X)`.

## Find the fault

1. Keep the client strict.
2. Run the request that fails.
3. Find the log line of the logger `com.monindo.protocol.modbus`.
4. Look for `refused by strict mode`. The line gives the exact flag to add to the builder.

```text
modbus UNEXPECTED_REPLY 10.0.0.7:502: the reply is from unit 0, not 3 [refused by strict mode. To accept it, add .tolerate(ClientTolerance.UNIT_ID_MISMATCH) to the builder]
```

The exception of the failed request ends with the same text.

A line without this text is a fault that no tolerance accepts.

| What you see | Flag to add |
|---|---|
| `the reply is from unit 0, not 3` | `ClientTolerance.UNIT_ID_MISMATCH` |
| `protocol id is not 0`, and the request ends with a time-out | `ClientTolerance.PROTOCOL_ID` |
| `the write confirmation has another value than the request` | `ClientTolerance.WRITE_ECHO_MISMATCH` |
| `more data than the request asked for` | `ClientTolerance.EXTRA_DATA` |
| `bytes after the end of the response` | `ClientTolerance.TRAILING_BYTES` |

## Accept the fault

Name only the tolerances that the log asked for.

```java
ModbusClient client = ModbusClient.tcp("10.0.0.7")
        .tolerate(ClientTolerance.UNIT_ID_MISMATCH, ClientTolerance.TRAILING_BYTES)
        .anomalyReports(true)
        .build();
```

When several units share a client, accept the fault for one unit. The others stay strict.

```java
ModbusUnit faulty = client.unit(new UnitId(3),
        UnitOptions.builder().tolerate(ClientTolerance.EXTRA_DATA).build());
```

An application can find the tolerance without the text of the log:
`ClientTolerance.accepting(failure)` gives it, or nothing. Ask a person before you accept a fault.

## Check that it is used

Each accepted fault gives a log line with `accepted by` and the name of the tolerance:

```text
modbus FAULT_TOLERATED 10.0.0.7:502: accepted by ClientTolerance.UNIT_ID_MISMATCH: the reply is from unit 0, not 3
```

`statistics().count(DiagnosticEvent.Type.FAULT_TOLERATED)` gives the number of accepted faults.

`WRITE_ECHO_MISMATCH` completes a write although the device confirms another value. Read the value back if it
matters.

The meaning of each tolerance is in the [client reference](../reference/client-api.md#tolerances).
