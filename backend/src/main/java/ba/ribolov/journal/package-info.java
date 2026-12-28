/** The personal catch journal is independent of public posts and official inspections. */
@org.springframework.modulith.ApplicationModule(displayName = "Dnevnik ulova",
        allowedDependencies = {"access :: api", "access :: model", "people :: model"})
package ba.ribolov.journal;
