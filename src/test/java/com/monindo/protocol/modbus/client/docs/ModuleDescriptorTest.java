package com.monindo.protocol.modbus.client.docs;

import com.monindo.protocol.modbus.docs.ModuleChecks;
import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.lang.module.ModuleDescriptor;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** The JPMS boundary of this module: what it exports, what it requires, and nothing opened. */
class ModuleDescriptorTest {

    @Test
    void exportsAndRequiresAreAsDesigned() throws IOException {
        ModuleDescriptor d = ModuleChecks.descriptor("com.monindo.protocol.modbus.client");
        Map<String, Set<String>> expected = Map.of("com.monindo.protocol.modbus.client", Set.of(),
                "com.monindo.protocol.modbus.client.poll", Set.of());
        assertThat(ModuleChecks.exports(d)).isEqualTo(expected);
        ModuleChecks.closedAndPackagesComplete(d, Set.of("java.base", "com.monindo.protocol.modbus.common"));
    }
}
