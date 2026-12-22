package com.monindo.protocol.modbus.client.poll;

import com.monindo.protocol.modbus.UnitId;
import com.monindo.protocol.modbus.points.Point;
import com.monindo.protocol.modbus.points.Table;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** One read request: a range of one table of one unit, and the points that it holds. */
record Block(UnitId unit, Table table, int start, int quantity, List<Point> points) {

    static Block of(UnitId unit, Point p) {
        return new Block(unit, p.table(), p.address(), p.length(), List.of(p));
    }

    /**
     * The requests for points. Points of one unit and table share a request when at most {@code maxGap} items are
     * between them and the request stays within the limit of its function. A point is never split.
     */
    static List<Block> plan(Collection<Point> points, UnitId defaultUnit, int maxGap) {
        record Key(UnitId unit, Table table) {
        }
        Map<Key, List<Point>> groups = new LinkedHashMap<>();
        for (Point p : points) {
            groups.computeIfAbsent(new Key(p.unit().orElse(defaultUnit), p.table()), k -> new ArrayList<>()).add(p);
        }
        List<Block> blocks = new ArrayList<>();
        groups.forEach((key, list) -> {
            list.sort(Comparator.comparingInt(Point::address));
            int from = 0;
            while (from < list.size()) {
                int start = list.get(from).address();
                int end = start + list.get(from).length();
                int to = from + 1;
                while (to < list.size()) {
                    Point next = list.get(to);
                    int nextEnd = Math.max(end, next.address() + next.length());
                    if (next.address() > end + maxGap || nextEnd - start > key.table().maxRead()) {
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
