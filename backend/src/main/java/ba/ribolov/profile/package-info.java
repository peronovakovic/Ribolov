/**
 * The personal profile of a signed-in user: their photo, their name and the associations whose member they are now,
 * or "guest". It is the user's own, read apart from every role; the photo is kept by {@code access} with the account.
 */
@org.springframework.modulith.ApplicationModule(displayName = "Lični profil",
        allowedDependencies = {"access :: api", "access :: model", "organizations :: model", "people :: model", "membership :: model"})
package ba.ribolov.profile;
