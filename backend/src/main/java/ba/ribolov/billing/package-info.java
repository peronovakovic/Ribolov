/**
 * Financial obligations and payments: the membership fee, opened when a membership request is approved and settled by
 * a full payment or decided by the administrator, and the price of a permit, opened when its request is approved and
 * driven by {@code permits} through {@link ba.ribolov.billing.api.PermitCharges}.
 */
@org.springframework.modulith.ApplicationModule(displayName = "Uplate",
        allowedDependencies = {"access :: api", "access :: model", "organizations :: model", "people :: model",
                "membership :: api", "membership :: model"})
package ba.ribolov.billing;