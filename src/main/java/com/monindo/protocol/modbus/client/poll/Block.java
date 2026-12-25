package com.monindo.protocol.modbus.client.poll;

import com.monindo.protocol.modbus.FunctionCode;
import com.monindo.protocol.modbus.UnitId;
import com.monindo.protocol.modbus.points.Point;
import com.monindo.protocol.modbus.points.Table;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** One read request: a range of one table of one unit, and the points that it holds. */
record Block(UnitId unit, Table table, int start, int quantity, List<Item> points) {

    /** A point and its place in the plan. */
    record Item(int index, Point point) {
    }

    /** One request for each point. */
    List<Block> split() {
        return points.stream().map(i -> new Block(unit, i.point().table(), i.point().address(), i.point().length(),
                List.of(i))).toList();
    }

    ReadRequest request() {
        return new ReadRequest(unit, switch (table) {
            case COIL -> FunctionCode.READ_COILS;
            case DISCRETE_INPUT -> FunctionCode.READ_DISCRETE_INPUTS;
            case HOLDING_REGISTER -> FunctionCode.READ_HOLDING_REGISTERS;
            case INPUT_REGISTER -> FunctionCode.READ_INPUT_REGISTERS;
        }, start, quantity);
    }

    /**
     * The requests for points. Points of one unit and table share a request when at most {@code maxGap} items are
     * between them and the request stays within its limit. A point is never split.
     */
    static List<Block> plan(List<Point> points, UnitId defaultUnit, int maxGap, int maxRegisters, int maxBits) {
        record Key(UnitId unit, Table table) {
        }
        Map<Key, List<Item>> groups = new LinkedHashMap<>();
        for (int i = 0; i < points.size(); i++) {
            Point p = points.get(i);
            groups.computeIfAbsent(new Key(p.unit().orElse(defaultUnit), p.table()), k -> new ArrayList<>())
                    .add(new Item(i, p));
        }
        List<Block> blocks = new ArrayList<>();
        groups.forEach((key, list) -> {
            int limit = key.table().bits() ? maxBits : maxRegisters;
            list.sort(Comparator.comparingInt(i -> i.point().address()));
            int from = 0;
            while (from < list.size()) {
                int start = list.get(from).point().address();
                int end = start + list.get(from).point().length();
                int to = from + 1;
                while (to < list.size()) {
                    Point next = list.get(to).point();
                    int nextEnd = Math.max(end, next.address() + next.length());
                    if (next.address() > end + maxGap || nextEnd - start > limit) {
                        break;
                    }
                    end = nextEnd;
                    to++;
                }
                blocks.add(new Block(key.unit(), key.table(), start, end - start,
                        List.copyOf(list.subList(from, to))));
                from = to;
            }
        });
        return blocks;
    }
}
