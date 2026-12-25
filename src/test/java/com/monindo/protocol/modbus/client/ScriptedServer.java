package com.monindo.protocol.modbus.client;

import com.monindo.protocol.modbus.codec.Mbap;
import com.monindo.protocol.modbus.transport.MbapStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/** A Modbus TCP peer that does what the test says, correct or not. */
final class ScriptedServer implements AutoCloseable {

    record Received(Mbap.Frame frame, Socket socket) {
        int id() {
            return frame.header().transactionId();
        }

        String pdu() {
            return HexFormat.of().formatHex(frame.pdu().toByteArray());
        }

        /** Answers with the transaction id and unit id of the request. */
        void reply(String pdu) {
            send(Mbap.encode(id(), frame.header().unitId(), HexFormat.of().parseHex(pdu)));
        }

        void send(byte[] bytes) {
            try {
                socket.getOutputStream().write(bytes);
                socket.getOutputStream().flush();
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
        }

        void hangUp() {
            try {
                socket.close();
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
        }
    }

    private final ServerSocket server;
    private final BlockingQueue<Received> requests = new LinkedBlockingQueue<>();
    final List<Socket> connections = new CopyOnWriteArrayList<>();

    ScriptedServer() throws IOException {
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

    private void serve(Socket socket) {
        try {
            MbapStream stream = new MbapStream(socket, Duration.ZERO, Duration.ofSeconds(10));
            for (Mbap.Frame frame = stream.next(); frame != null; frame = stream.next()) {
                requests.add(new Received(frame, socket));
            }
        } catch (IOException closed) {
            // The client or the test closed the connection.
        }
    }

    int port() {
        return server.getLocalPort();
    }

    Received next() throws InterruptedException {
        Received received = requests.poll(10, TimeUnit.SECONDS);
        if (received == null) {
            throw new AssertionError("no request arrived");
        }
        return received;
    }

    /** The next request, or {@code null} if none comes. */
    Received poll() throws InterruptedException {
        return requests.poll(200, TimeUnit.MILLISECONDS);
    }

    boolean silent() throws InterruptedException {
        return poll() == null;
    }

    @Override
    public void close() throws IOException {
        server.close();
        for (Socket socket : connections) {
            socket.close();
        }
    }
}
