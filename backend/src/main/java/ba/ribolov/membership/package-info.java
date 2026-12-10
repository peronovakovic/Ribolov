/** Membership categories with their price list, and memberships of the people an association keeps. */
@org.springframework.modulith.ApplicationModule(displayName = "Članstvo",
        allowedDependencies = {"access :: api", "access :: model", "organizations :: model", "people :: model"})
package ba.ribolov.membership;