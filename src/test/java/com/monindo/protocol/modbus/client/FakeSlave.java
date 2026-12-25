package com.monindo.protocol.modbus.client;

import java.nio.ByteBuffer;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CopyOnWriteArraySet;

/** The memory of a small device: functions 1 to 6, 16 and 22, with faults on demand. */
public class FakeSlave {

    public final int[] holding = new int[200];
    public final int[] input = new int[200];
    public final boolean[] bits = new boolean[200];
    public final List<String> log = new CopyOnWriteArrayList<>();
    public final List<Integer> units = new CopyOnWriteArrayList<>();
    public final Set<Integer> silentUnits = new CopyOnWriteArraySet<>();
    public volatile int exception;
    public volatile int missing = -1;
    public volatile boolean silent;
    /** The functions that the device does not have: it answers exception 1. */
    public final Set<Integer> absent = new CopyOnWriteArraySet<>();
    /** Confirms the writes and does not do them. */
    public volatile boolean ignoreWrites;

    /** The answer to a PDU, or {@code null} for none. */
    synchronized byte[] answer(int unit, byte[] pdu) {
        ByteBuffer request = ByteBuffer.wrap(pdu);
        units.add(unit);
        int function = request.get();
        int address = request.getShort() & 0xFFFF;
        int second = request.getShort() & 0xFFFF;
        boolean single = function == 5 || function == 6 || function == 22;
        log.add(function + ":" + address + (single ? "" : "+" + second));
        if (silent || silentUnits.contains(unit)) {
            return null;
        }
        int refused = exception;
        if (function < 5 && missing >= address && missing < address + second) {
            refused = 2;
        }
        if (absent.contains(function)) {
            refused = 1;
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
        if (function == 22) {
            int or = request.getShort() & 0xFFFF;
            if (!ignoreWrites) {
                holding[address] = holding[address] & second | or & ~second;
            }
            return pdu;
        }
        if (ignoreWrites) {
            return ByteBuffer.allocate(5).put(pdu, 0, 5).array();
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
}
