# How the client treats requests and failures

This page explains the choices behind the behaviour of the client. The [client reference](../reference/client-api.md)
gives the exact limits.

## One request at a time

Many Modbus devices accept one request at a time. Some lose the second request without a message. So the client sends
one request and waits for its answer before it sends the next one. You can call several operations at the same time:
they wait in a queue.

The queue has a limit. If the application sends faster than the device answers, the client refuses the new requests. It
does not fill the memory.

## A time limit that includes the queue

The time limit of a request starts when you call the operation. It is the time that your application waits, not the
time that the device takes. A device that does not answer cannot stop your application.

On a serial line, this limit alone is not good for a device behind a slow one: the wait in the queue uses its time. So
there is a second limit, `responseTimeout`, that starts when the request is sent. Use it to find a silent device fast,
and keep `requestTimeout` as the longest wait of the application.

## A write is sent once

A missing answer does not prove that the write failed. The device can receive the request, change the value and lose
the answer. If the client sent the write again, a pump could start two times.

So the client sends a write one time, and each failure says what is known. `NOT_SENT` is a promise: no byte left, so
the write is not done. `UNKNOWN` is not: read the value to know the result. A read
changes nothing, so you can permit the client to repeat it with `readRetries`.

## A strange answer is a failure

The client compares each answer with its request: the transaction, the unit, the function, the quantity and the echo of
a write. An answer that does not agree can be a late answer, or the answer of another device. If the client accepted
it, your application would use a wrong value and not know it.

Some devices break the protocol all the time. You can accept one known fault with
[a tolerance](../how-to/work-with-a-faulty-device.md). The client does not guess.

## Three silences open a new connection

A connection can look open when the other side is gone. After three requests in a row without an answer, the client
closes the connection and opens a new one.
