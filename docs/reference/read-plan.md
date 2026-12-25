# Read plan reference

`com.monindo.protocol.modbus.client.poll.ReadPlan` reads many points with few requests. Build it once and use it in
each cycle: `unit.read(plan)`. It is thread-safe.

```java
ReadPlan plan = ReadPlan.builder(points).maxGap(4).maxRegisters(60).build();
List<Sample> samples = ModbusClient.await(unit.read(plan));
```

## Settings

| Builder method | Default | Range |
|---|---|---|
| `maxGap` | 0 | 0 to 2000 items between two points that are read and ignored |
| `maxRegisters` | 125 | 1 to 125 for each request |
| `maxBits` | 2000 | 1 to 2000 for each request |
| `stopWhenSilent` | on | |
| `splitOn` | exceptions 02 and 03 | exception codes |

A plan has at most 10 000 points. `build()` refuses a point that has more registers than `maxRegisters`.

## Rules

- Points of one unit and table share a request when they touch, or when the gap is at most `maxGap`. A point is never
  split.
- With `maxGap(0)`, a request reads no address outside the points.
- One request is sent at a time.
- A failure of a request gives failed samples. The stage completes with all samples. It fails only when the receiver
  throws.
- After a code of `splitOn` for a merged request, the plan reads its points one by one, now and in the next cycles.
  `forgetRefusals()` ends this, for example after a new configuration of the device.
- With `stopWhenSilent`, a unit gets no more requests in this cycle after a time-out or exception 0A or 0B. A lost
  connection ends the requests to all units.
- Values of two requests are not a consistent snapshot.
- A cancel of the stage stops the plan.

## Sample

| Component | Content |
|---|---|
| `point` | the point |
| `time` | the time of the answer |
| `value` | the value, or empty |
| `failure` | the failure, or empty |
| `registers` | the registers of the point, empty for bits |
| `request` | unit, function, address and quantity of the request that read it |

`attempted()` is false when no request was sent for the point, because its unit was silent before.
