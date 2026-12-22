package com.monindo.protocol.modbus.client.poll;

import com.monindo.protocol.modbus.codec.Mbap;
import com.monindo.protocol.modbus.transport.MbapStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/** A small Modbus TCP device for the poller tests: functions 1 to 6 and 16, with faults on demand. */
final class FakeDevice implements AutoCloseable {

    final int[] holding = new int[200];
    final int[] input = new int[200];
    final boolean[] bits = new boolean[200];
    final List<String> log = new CopyOnWriteArrayList<>();
    volatile int exception;
    volatile int missing = -1;
    volatile boolean silent;

    private final ServerSocket server;
    private final List<Socket> connections = new CopyOnWriteArrayList<>();

    FakeDevice() throws IOException {
        server = new ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"));
        Thread.ofVirtual().start(() -> {
            try {
                while (true) {
                    Socket socket = server.accept();
                    connections.add(socket);
                    Thread.ofVirtual().start(() -> serve(socket));
                }
            } catch (IOException closed) {
                // The test ended.
            }
        });
    }

    int port() {
        return server.getLocalPort();
    }

    void drop() throws IOException {
        for (Socket socket : connections) {
            socket.close();
        }
    }

    private void serve(Socket socket) {
        try {
            MbapStream stream = new MbapStream(socket, Duration.ZERO, Duration.ofSeconds(10));
            for (Mbap.Frame frame = stream.next(); frame != null; frame = stream.next()) {
                byte[] answer = answer(ByteBuffer.wrap(frame.pdu().toByteArray()));
                if (!silent) {
                    socket.getOutputStream().write(Mbap.encode(frame.header().transactionId(),
                            frame.header().unitId(), answer));
                }
            }
        } catch (IOException closed) {
            // The client or the test closed the connection.
        }
    }

    private synchronized byte[] answer(ByteBuffer request) {
        int function = request.get();
        int address = request.getShort() & 0xFFFF;
        int second = request.getShort() & 0xFFFF;
        boolean single = function == 5 || function == 6;
        log.add(function + ":" + address + (single ? "" : "+" + second));
        int refused = exception;
        if (!single && missing >= address && missing < address + second) {
            refused = 2;
        }
        if (refused != 0) {
            return new byte[] {(byte) (function | 0x80), (byte) refused};
        }
        if (function == 1 || function == 2) {
            byte[] out = new byte[2 + (second + 7) / 8];
            out[0] = (byte) function;
            out[1] = (byte) (out.length - 2);
            for (int i = 0; i < second; i++) {
                if (bits[address + i]) {
                    out[2 + i / 8] |= (byte) (1 << i % 8);
                }
            }
            return out;
        }
        if (function == 3 || function == 4) {
            ByteBuffer out = ByteBuffer.allocate(2 + 2 * second);
            out.put((byte) function).put((byte) (2 * second));
            int[] table = function == 3 ? holding : input;
            for (int i = 0; i < second; i++) {
                out.putShort((short) table[address + i]);
            }
            return out.array();
        }
        if (function == 5) {
            bits[address] = second != 0;
        } else if (function == 6) {
            holding[address] = second;
        } else {
            request.get();
            for (int i = 0; i < second; i++) {
                holding[address + i] = request.getShort() & 0xFFFF;
            }
        }
        return ByteBuffer.allocate(5).put((byte) function).putShort((short) address).putShort((short) second).array();
    }

    @Override
    public void close() throws IOException {
        server.close();
        drop();
    }
}
