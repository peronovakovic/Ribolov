/**
 * Work of wardens on the water: the inspections they record after checking a permit and the supplements to them
 * (KON-01 to KON-04). The check itself stays with {@code permits}, the areas of a warden with {@code access}.
 * Registered devices, work without a network and its synchronization follow here.
 */
@org.springframework.modulith.ApplicationModule(displayName = "Terenski rad",
        allowedDependencies = {"access :: api", "access :: model", "organizations :: model", "waters :: model",
                "permits :: api", "permits :: model"})
package ba.ribolov.fieldwork;
