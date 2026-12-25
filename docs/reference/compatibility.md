# Compatibility

The third-party servers that modbus-java-client was tested against, on 2026-12-25, with
release 0.2.0.

## Test conditions

- Each third-party library is its official release, without changes. It runs in a container, with a short test
  program that serves four zeroed tables of 10000 items.
- The client and the containers run on one computer, with Java 25. The network tests use the loopback address.
- The serial tests use a pseudo terminal in the container. Its other end is carried over TCP. The client uses it as
  a serial line at 19200 bit/s.
- No physical device and no serial hardware were used.

In each setup, the client makes these 13 checks:

1. Write one register (function 06).
2. Read the register back (03).
3. Write one register with the function for several registers (16).
4. Read the register back (03).
5. Write ten coils (15).
6. Read the coils back (01).
7. Write three registers (16).
8. Read the registers back (03).
9. Write one coil (05).
10. Read the coil back (01).
11. Read two input registers (04).
12. Read ten discrete inputs (02).
13. Read an address outside the tables, and get exception 02 (illegal data address).

## Summary

| Server | Version | Modbus TCP | RTU | ASCII | Reads (01 to 04) | Writes (05, 06, 15, 16) | Exception response | Checks passed |
|---|---|---|---|---|---|---|---|---|
| pymodbus | 3.16.3 | Yes | Yes | Yes | Yes | Yes | Yes | 39 of 39 |
| libmodbus | 3.2.0 | Yes | Yes | – (1) | Yes | Yes | Yes | 26 of 26 |
| j2mod | 3.4.0 | Yes | Yes | Yes | Yes | Yes | Yes | 39 of 39 |
| simonvetter/modbus | 1.6.4 | Yes | – (2) | – (2) | Yes | Yes | Yes | 13 of 13 |

In total: 9 setups, 117 of 117 checks passed.

## Modbus/TCP Security

Both sides authenticate with a certificate.

| Server | What was checked | Result |
|---|---|---|
| simonvetter/modbus 1.6.4 | the role `operator` writes a register and reads it back | Yes |
| simonvetter/modbus 1.6.4 | the role `viewer` reads, and its write gets exception 01 | Yes |
| OpenSSL 3.5.10 | TLS 1.3 with `TLS_AES_128_GCM_SHA256` and `TLS_AES_256_GCM_SHA384` | connected |
| OpenSSL 3.5.10 | TLS 1.2 with ECDHE, ECDSA or RSA keys, and AES-GCM of 128 or 256 bits | connected |
| OpenSSL 3.5.10 | TLS 1.1, a CBC suite, ChaCha20-Poly1305 | refused by the client |
| OpenSSL 3.5.10 | a second connection, TLS 1.2 and 1.3 | session resumed |

The role rule belongs to the test program of the server.

## Notes

1. libmodbus has no ASCII mode. Its RTU slave was tested.
2. simonvetter/modbus has no serial slave.

## Not tested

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
