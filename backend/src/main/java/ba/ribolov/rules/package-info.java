/**
 * Rules of fishing in an area. For now the full fishing bans that an association publishes for the areas it manages
 * (POD-06); a ban blocks new permit sales and has its effect only while that association manages the area. The
 * versioned rules of POD-04 follow here. Areas and jurisdiction stay with {@code waters}; this module depends on it
 * and on {@code access} for the acting role, which {@code waters} itself cannot do without a dependency cycle.
 */
@org.springframework.modulith.ApplicationModule(displayName = "Pravila i zabrane",
        allowedDependencies = {"access :: api", "access :: model", "organizations :: model", "waters :: model"})
package ba.ribolov.rules;
