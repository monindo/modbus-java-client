package com.monindo.protocol.modbus.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import com.monindo.protocol.modbus.serial.Parity;
import com.monindo.protocol.modbus.serial.SerialMode;
import com.monindo.protocol.modbus.serial.SerialSettings;
import java.time.Duration;
import java.util.List;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;

class LineOptionsTest {

    private static final Duration HOUR = Duration.ofHours(1);

    private static ModbusClient.Builder client() {
        return ModbusClient.serial(() -> new FakeBus().channel(), SerialMode.RTU,
                SerialSettings.of(9600, Parity.EVEN));
    }

    @Test
    void theDefaultSetsNothing() {
        LineOptions none = LineOptions.DEFAULT;
        assertThat(none.frameSilence()).isEmpty();
        assertThat(none.asciiCharacterTimeout()).isEmpty();
        assertThat(none.turnaroundDelay()).isEmpty();
        assertThat(none.silenceBeforeRequest()).isEmpty();
        assertThat(none.localEcho()).isEmpty();
        assertThat(none.over(client().line())).isEqualTo(client().line());
    }

    /** Each option gives the same client as the setter of the client with the same name. */
    @Test
    void eachOptionSetsWhatTheClientSets() {
        LineOptions options = LineOptions.builder().frameSilence(Duration.ofMillis(1))
                .asciiCharacterTimeout(Duration.ofMillis(2)).turnaroundDelay(Duration.ofMillis(3))
                .silenceBeforeRequest(Duration.ofMillis(4)).localEcho(true).build();
        assertThat(options.frameSilence()).contains(Duration.ofMillis(1));
        assertThat(options.asciiCharacterTimeout()).contains(Duration.ofMillis(2));
        assertThat(options.turnaroundDelay()).contains(Duration.ofMillis(3));
        assertThat(options.silenceBeforeRequest()).contains(Duration.ofMillis(4));
        assertThat(options.localEcho()).contains(true);
        LineSettings set = client().frameSilence(Duration.ofMillis(1)).asciiCharacterTimeout(Duration.ofMillis(2))
                .turnaroundDelay(Duration.ofMillis(3)).silenceBeforeRequest(Duration.ofMillis(4)).localEcho(true)
                .line();
        assertThat(options.over(client().line())).isEqualTo(set);
        assertThat(client().line(set).line()).isEqualTo(set);
    }

    @Test
    void theLimitsAreThoseOfTheClient() {
        List<Consumer<Duration>> fromOne = List.of(client()::frameSilence, LineOptions.builder()::frameSilence,
                client()::asciiCharacterTimeout, LineOptions.builder()::asciiCharacterTimeout);
        List<Consumer<Duration>> fromZero = List.of(client()::turnaroundDelay, LineOptions.builder()::turnaroundDelay,
                client()::silenceBeforeRequest, LineOptions.builder()::silenceBeforeRequest);
        fromOne.forEach(setter -> checkLimits(setter, Duration.ofMillis(1)));
        fromZero.forEach(setter -> checkLimits(setter, Duration.ZERO));
    }

    private static void checkLimits(Consumer<Duration> setter, Duration lowest) {
        setter.accept(lowest);
        setter.accept(HOUR);
        assertThatIllegalArgumentException().isThrownBy(() -> setter.accept(lowest.minusMillis(1)));
        assertThatIllegalArgumentException().isThrownBy(() -> setter.accept(HOUR.plusNanos(1)));
    }
}
