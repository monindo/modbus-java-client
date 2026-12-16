package com.monindo.protocol.modbus.client.docs;

import com.monindo.protocol.modbus.kb.RequirementChecks;
import java.io.IOException;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The requirement identifiers of the tests exist, and the committed matrix agrees with the sources. */
class RequirementCoverageTest {

    @Test
    void theIdentifiersOfTheTestsExist() throws IOException {
        RequirementChecks.knowledgeBaseIdentifiersExist(List.of());
    }

    @Test
    void securityIdentifiersExistAndVerifiedOnesHaveATest() throws IOException {
        RequirementChecks.securityIdentifiersAgree();
    }

    @Test
    void matrixIsUpToDate() throws IOException {
        RequirementChecks.matrixIsUpToDate("modbus-client");
    }
}
