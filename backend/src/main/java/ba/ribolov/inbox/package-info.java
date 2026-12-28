/** Personal portal inbox and its durable delivery queue. The SMTP transport is shared with access and people. */
@org.springframework.modulith.ApplicationModule(displayName = "Obavještenja ribolovca",
        allowedDependencies = {"access :: api", "access :: model", "people :: model", "membership :: model",
                "billing :: model", "permits :: model", "rules :: model", "notifications :: api"})
package ba.ribolov.inbox;
