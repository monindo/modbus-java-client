package com.monindo.protocol.modbus.client;

import com.monindo.protocol.modbus.serial.SerialMode;
import com.monindo.protocol.modbus.serial.SerialSettings;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * What applies to a whole serial line, apart from its mode and its {@link SerialSettings}.
 *
 * @param frameSilence          the silence that ends an incomplete RTU frame
 * @param asciiCharacterTimeout the longest time between two characters of an ASCII frame
 * @param turnaroundDelay       the wait after a broadcast
 * @param silenceBeforeRequest  the shortest silence before a request
 * @param localEcho             if the adapter gives back what the client sends
 */
record LineSettings(Duration frameSilence, Duration asciiCharacterTimeout, Duration turnaroundDelay,
        Duration silenceBeforeRequest, boolean localEcho) {

    /**
     * The values that the line really uses: with the minimum of RTU, which {@code SerialLink} applies too, and zero for a
     * setting that has no effect in the mode.
     */
    LineSettings inEffect(SerialMode mode, SerialSettings settings) {
        if (mode == SerialMode.ASCII) {
            return new LineSettings(Duration.ZERO, asciiCharacterTimeout, turnaroundDelay, silenceBeforeRequest,
                    localEcho);
        }
        Duration minimum = settings.interFrameDelay();
        return new LineSettings(longer(frameSilence, minimum), Duration.ZERO, turnaroundDelay,
                longer(silenceBeforeRequest, minimum), localEcho);
    }

    /** Names each setting that is not equal, with this value and the other one. Empty if all are equal. */
    String differences(LineSettings other) {
        List<String> found = new ArrayList<>();
        compare(found, "frameSilence", frameSilence, other.frameSilence);
        compare(found, "asciiCharacterTimeout", asciiCharacterTimeout, other.asciiCharacterTimeout);
        compare(found, "turnaroundDelay", turnaroundDelay, other.turnaroundDelay);
        compare(found, "silenceBeforeRequest", silenceBeforeRequest, other.silenceBeforeRequest);
        if (localEcho != other.localEcho) {
            found.add("localEcho " + localEcho + ", not " + other.localEcho);
        }
        return String.join("; ", found);
    }

    private static void compare(List<String> found, String name, Duration used, Duration wanted) {
        if (!used.equals(wanted)) {
            found.add(name + " " + millis(used) + ", not " + millis(wanted));
        }
    }

    private static Duration longer(Duration a, Duration b) {
        return a.compareTo(b) >= 0 ? a : b;
    }

    private static String millis(Duration time) {
        return BigDecimal.valueOf(time.toNanos(), 6).stripTrailingZeros().toPlainString() + " ms";
    }
}
