/**
 * Permits: the catalog of permit products of an issuing association, with versions of their price, duration,
 * membership condition and area coverage; requests for a permit, their approval and payment, and the issued permits.
 * The obligation and the payments of a request stay with {@code billing}, the fishing bans with {@code rules}.
 * Revocation follows.
 */
@org.springframework.modulith.ApplicationModule(displayName = "Dozvole",
        allowedDependencies = {"access :: api", "access :: model", "organizations :: model", "waters :: model", "people :: model",
                "billing :: api", "billing :: model", "rules :: api"})
package ba.ribolov.permits;