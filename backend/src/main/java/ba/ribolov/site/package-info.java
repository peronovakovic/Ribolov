/**
 * The web site of an association: what any signed-in user sees of an active association, without any role in it. Its
 * name, contact and emblem, the areas it manages with the bans in them, its permit price list and its membership prices.
 * Associations maintain the public information in administration. The site owns private water preferences.
 */
@org.springframework.modulith.ApplicationModule(displayName = "Web stranica",
        allowedDependencies = {"access :: api", "access :: model", "people :: model", "organizations :: model", "organizations :: api", "waters :: model",
                "membership :: model", "permits :: api", "rules :: api"})
package ba.ribolov.site;
