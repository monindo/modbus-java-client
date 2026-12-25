# Security of the client

This page explains what Modbus cannot protect, what the client does, and what you must do.

## Plain Modbus trusts the network

Plain Modbus has no password, no signature and no encryption. The client cannot know that the answer comes from the
device. A computer on the path can read the traffic, change it, or answer in place of the device.

The checks of the client stop mistakes and late answers. On plain Modbus, they do not stop an attacker on the path, who
can make an answer that agrees with the request.

## What TLS adds

[Modbus/TCP Security](../how-to/connect-with-tls.md) uses TLS with certificates on both sides. The client checks the
certificate and the name of the server. If the TLS connection fails, the client never continues with plain Modbus.

## What the client protects

| Check | What it stops |
|---|---|
| Each answer must agree with its request | A late or wrong answer that becomes a value |
| A write is sent once | A command that runs two times |
| Requests, answers and callbacks have limits | A slow device that fills the memory |
| A bad answer gives a failure | A bad frame that stops the application |

## What you must do

- Put the devices in a separate network. Let a firewall select who can reach them.
- Do not open the Modbus ports to an office network or to the Internet.
- Use Modbus/TCP Security when the device has it.
- Check a value from the network before you act on it.
- Do not use the library for a safety function.
