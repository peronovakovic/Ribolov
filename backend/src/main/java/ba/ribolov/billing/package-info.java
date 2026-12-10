/**
 * Financial obligations and payments. For now the obligation of the membership fee: it is opened when
 * a membership request is approved and is settled by a full payment or decided by the administrator.
 */
@org.springframework.modulith.ApplicationModule(displayName = "Uplate",
        allowedDependencies = {"access :: api", "access :: model", "organizations :: model", "people :: model",
                "membership :: api", "membership :: model"})
package ba.ribolov.billing;
