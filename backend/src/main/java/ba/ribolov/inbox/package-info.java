/** Personal portal inbox. Mail delivery is independent and is also used by access and people. */
@org.springframework.modulith.ApplicationModule(displayName = "Obavještenja ribolovca",
        allowedDependencies = {"access :: api", "access :: model", "people :: model", "membership :: model",
                "billing :: model", "permits :: model"})
package ba.ribolov.inbox;
