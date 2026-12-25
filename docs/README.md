# Documentation of modbus-java-client

Start with [Read and write your first registers](tutorials/first-client.md). Then use the how-to guides for a task,
the reference for exact names and defaults, and the explanation to understand the design.

The shared values, failures, events and TLS settings are in the documentation of modbus-java-common.

## Tutorials

| Page | Content |
|---|---|
| [Read and write your first registers](tutorials/first-client.md) | Start a simulated device, write a value, read it back and see a refused request |

## How-to guides

| Page | Content |
|---|---|
| [Read and write data](how-to/read-and-write.md) | Connect, read, write and handle failures |
| [Connect with TLS](how-to/connect-with-tls.md) | Use Modbus/TCP Security |
| [Use a serial line or a gateway](how-to/use-a-serial-line.md) | Use RTU and ASCII |
| [Share a serial port](how-to/share-a-serial-port.md) | Use one port for several devices of the application |
| [Verify a write](how-to/verify-a-write.md) | Read the value back, and know what to do after a failure |
| [Use the client in a Spring application](how-to/use-in-spring.md) | Declare it as a bean |
| [Work with a faulty device](how-to/work-with-a-faulty-device.md) | Accept a fault of a device |
| [Report a protocol anomaly](how-to/report-a-protocol-anomaly.md) | Log an anomaly and send it to the maintainers |

## Reference

| Page | Content |
|---|---|
| [Client reference](reference/client-api.md) | Operations, settings, states and failures |
| [Unit reference](reference/unit.md) | Operations and settings for one unit, points and verified writes |
| [Read plan reference](reference/read-plan.md) | Read many points with few requests |
| [Poller reference](reference/poller.md) | Named points on a schedule, and writes |
| [Compatibility](reference/compatibility.md) | The third-party servers that the client was tested against |
| [Dependency licences](reference/dependency-licenses.md) | Licences of what the library uses |

## Explanation

| Page | Content |
|---|---|
| [How the client treats requests and failures](explanation/requests-and-failures.md) | Why a write is sent once, and what the client does with a strange or missing answer |
| [Security of the client](explanation/security.md) | What Modbus cannot protect, what the client does and what you must do |

## Maintenance

Each page describes the current code. Update a page when the public API, a default or a behaviour that it describes
changes. `DocsConsistencyTest` checks that every page is in this index and that its links resolve.
