/** One person per individual, the associations that keep that person's data and identity checks. */
@org.springframework.modulith.ApplicationModule(displayName = "Osobe",
        allowedDependencies = {"access :: api", "access :: model", "organizations :: model", "notifications :: api"})
package ba.ribolov.people;