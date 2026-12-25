# Poller reference

`com.monindo.protocol.modbus.client.poll.Poller` reads [points](https://github.com/monindo/modbus-java-common/blob/main/docs/reference/point-map.md)
on a schedule and writes them. The class is thread-safe.

```java
PointMap map = PointMap.readCsv(reader).requireValid();
try (Poller poller = Poller.of(client, new UnitId(1))
        .every(Duration.ofSeconds(1), map.points())
        .onChange(sample -> log(sample))
        .start()) {
    poller.write(map.find("setpoint").orElseThrow(), PointValue.of(21)).toCompletableFuture().join();
}
```

Connect the client before you start the poller. `Poller.of(modbusUnit)` uses the options of the unit.

## Settings

| Builder method | Default | Range |
|---|---|---|
| `every(period, points)` | no group | period 100 ms to 1 d; 64 groups; 10 000 points together |
| `maxGap(items)` | 0 | 0 to 2000 |
| `maxBlock(registers, bits)` | 125, 2000 | 1 to 125, 1 to 2000 |
| `stopWhenSilent(stop)` | on | |
| `onSample(listener)` | none | every result |
| `onChange(listener)` | none | the first result, then each change of value, failure type or exception code |

## Methods

| Method | Result |
|---|---|
| `latest(name)` | the last sample of a scheduled point |
| `lastGood(name)` | the last sample with a value |
| `read(points)` | one read now, without a change of `latest` |
| `write(point, value)` | function 05 for a coil, 06 for one register, 16 for several; sent once |
| `close()` | stops the polling; the client stays open |

## Rules

- A `Sample` has a value or a `ModbusException`, and the time of the answer.
- Points of one unit and table that touch share a request, up to 125 registers or 2000 bits. A point is never split.
- With `maxGap(0)`, a request reads no address outside the points.
- After exception 02 or 03 for a merged request, the group reads these points one by one until it restarts.
- A group sends one request at a time. A late cycle skips the missed periods.
- After a time-out or exception 0A or 0B, a unit gets no more requests in this cycle. Its other points get a failed
  sample, where `attempted()` is false. `stopWhenSilent(false)` sends all requests.
- A failure gives failed samples. The polling continues.
- Each group calls its listeners on its own virtual thread. A slow listener delays its group only.
- Values of two requests are not a consistent snapshot.
