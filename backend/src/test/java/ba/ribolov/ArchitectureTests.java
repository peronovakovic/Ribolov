package ba.ribolov;

import org.junit.jupiter.api.Test;
import org.springframework.modulith.core.ApplicationModules;
import static org.assertj.core.api.Assertions.assertThat;

class ArchitectureTests {
    @Test
    void allModulesAreDiscoveredAndTheirBoundariesAreRespected() {
        var modules = ApplicationModules.of(RibolovApplication.class);
        assertThat(modules.stream().map(module -> module.getIdentifier().toString()))
                .containsExactlyInAnyOrder("organizations", "access", "people", "membership", "waters", "billing",
                        "permits", "rules", "fieldwork", "site", "profile", "posts", "reporting", "documents", "notifications", "inbox", "journal", "audit");
        modules.verify();
    }
}
