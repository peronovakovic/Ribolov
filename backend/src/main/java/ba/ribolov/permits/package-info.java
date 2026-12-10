/**
 * Permits. For now the catalog: the permit products of an issuing association, with versions of their
 * price, duration, membership condition and area coverage. Requests, issuing and revocation follow.
 */
@org.springframework.modulith.ApplicationModule(displayName = "Dozvole",
        allowedDependencies = {"access :: api", "access :: model", "organizations :: model", "waters :: model"})
package ba.ribolov.permits;
