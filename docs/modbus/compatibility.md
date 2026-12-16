# Compatibility

The third-party servers that modbus-java-client 0.1.0 was tested against, on 2026-12-16.

## Test conditions

- Each third-party library is its official release, without changes. It runs in a container, with a short test
  program that serves four zeroed tables of 10000 items.
- The client and the containers run on one computer. The Modbus TCP tests use the loopback address.
- The serial tests use a pseudo terminal in the container. Its other end is carried over TCP. The client uses it as
  a serial line at 19200 bit/s.
- No physical device and no serial hardware were used.

In each setup, the client makes these 11 checks:

1. Write one register (function 06).
2. Read the register back (03).
3. Write ten coils (15).
4. Read the coils back (01).
5. Write three registers (16).
6. Read the registers back (03).
7. Write one coil (05).
8. Read the coil back (01).
9. Read two input registers (04).
10. Read ten discrete inputs (02).
11. Read an address outside the tables, and get exception 02 (illegal data address).

## Summary

| Server | Version | Modbus TCP | RTU | ASCII | Reads (01 to 04) | Writes (05, 06, 15, 16) | Exception response | Checks passed |
|---|---|---|---|---|---|---|---|---|
| pymodbus | 3.16.3 | Yes | Yes | Yes | Yes | Yes | Yes | 33 of 33 |
| libmodbus | 3.2.0 | Yes | Yes | – (1) | Yes | Yes | Yes | 22 of 22 |
| j2mod | 3.4.0 | Yes | Yes | Yes | Yes | Yes | Yes | 33 of 33 |

In total: 8 setups, 88 of 88 checks passed.

## Notes

1. libmodbus has no ASCII mode. Its RTU slave was tested.

## Not tested

- Modbus/TCP Security against a third-party server.
- Functions 07, 08, 11, 12, 17, 20 to 24 and 43 against these servers.
- Physical devices, serial hardware and serial gateways.

## Legend

| Value | Meaning |
|---|---|
| Yes | Every check passed. |
| Partial | Some checks passed. A note gives the difference and the setting that works around it. |
| No | The checks failed. A note gives the cause. |
| – | The implementation does not have the feature, or it was not tested. |

These projects are independent of this one. The versions are the tested ones.
