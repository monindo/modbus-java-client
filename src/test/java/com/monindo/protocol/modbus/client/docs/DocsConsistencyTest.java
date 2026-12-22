package com.monindo.protocol.modbus.client.docs;

import com.monindo.protocol.modbus.docs.DocChecks;
import java.io.IOException;
import java.net.URISyntaxException;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Documentation consistency of modbus-client (see DocChecks in the modbus-common test-jar). */
class DocsConsistencyTest {

    static final List<String> MANDATORY = List.of(
            "README.md",
            "AGENTS.md",
            "NOTICE",
            "LICENSE",
            "docs/README.md",
            "internal/README.md",
            "docs/modbus/dependency-licenses.md",
            "docs/modbus/work-with-a-faulty-device.md",
            "internal/modbus/knowledge-base-consumption.md",
            "internal/modbus/requirement-coverage.md",
            "internal/security/SECURITY_REQUIREMENTS.md",
            "internal/security/THREAT_MODEL.md",
            "internal/security/SECURITY_TEST_RESULTS.md",
            "docs/modbus/client-reference.md",
            "docs/modbus/poller-reference.md",
            "docs/modbus/read-and-write.md",
            "docs/modbus/connect-with-tls.md",
            "docs/modbus/use-a-serial-line.md",
            "docs/modbus/use-in-spring.md");

    @Test
    void mandatoryDocumentsExistAndAreIndexed() throws IOException {
        DocChecks.mandatoryDocumentsExistAndAreIndexed(MANDATORY);
    }

    @Test
    void linksAndPathsResolve() throws IOException {
        DocChecks.linksAndPathsResolve();
    }

    @Test
    void securityStatusesAreKnown() throws IOException {
        DocChecks.securityStatusesAreKnown(List.of("internal/security/SECURITY_REQUIREMENTS.md"));
    }

    @Test
    void publicDocumentsStayPublic() throws IOException {
        DocChecks.publicDocumentsStayPublic();
    }

    @Test
    void changelogIsCurrent() throws IOException {
        DocChecks.changelogIsCurrent();
    }

    @Test
    void javadocSnippetsAreTested() throws IOException {
        DocChecks.javadocSnippetsAreTested();
    }

    @Test
    void javadocLinkToCommonIsCurrent() throws IOException, URISyntaxException {
        DocChecks.javadocLinkToCommonIsCurrent();
    }
}
