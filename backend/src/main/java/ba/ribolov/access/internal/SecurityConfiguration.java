package ba.ribolov.access.internal;

import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.client.registration.InMemoryClientRegistrationRepository;
import org.springframework.security.oauth2.client.oidc.web.logout.OidcClientInitiatedLogoutSuccessHandler;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.HttpStatusEntryPoint;
import org.springframework.security.web.authentication.SimpleUrlAuthenticationSuccessHandler;

@Configuration(proxyBeanMethods = false)
class SecurityConfiguration {
    /**
     * The browser reaches the identity provider at the issuer. The backend calls it at the backchannel address, which is
     * the issuer unless the server reaches the provider over a private network; tokens still carry the public issuer.
     */
    @Bean
    ClientRegistrationRepository registrations(@Value("${ribolov.security.issuer}") String issuer,
                                                @Value("${ribolov.security.backchannel-issuer}") String backchannel,
                                                @Value("${ribolov.security.web-client-secret}") String secret) {
        // Explicit provider endpoints allow startup without a network discovery request.
        var registration = ClientRegistration.withRegistrationId("keycloak")
                .clientId("ribolov-web").clientSecret(secret)
                .clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_BASIC)
                .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                .redirectUri("{baseUrl}/login/oauth2/code/{registrationId}")
                .scope("openid", "profile", "email").issuerUri(issuer)
                .authorizationUri(issuer + "/protocol/openid-connect/auth")
                .tokenUri(backchannel + "/protocol/openid-connect/token")
                .jwkSetUri(backchannel + "/protocol/openid-connect/certs")
                .userInfoUri(backchannel + "/protocol/openid-connect/userinfo")
                .userNameAttributeName("sub")
                .providerConfigurationMetadata(Map.of("end_session_endpoint", issuer + "/protocol/openid-connect/logout"))
                .clientName("Ribolov").build();
        return new InMemoryClientRegistrationRepository(registration);
    }

    @Bean
    JwtDecoder jwtDecoder(@Value("${ribolov.security.issuer}") String issuer,
                          @Value("${ribolov.security.backchannel-issuer}") String backchannel) {
        var decoder = NimbusJwtDecoder.withJwkSetUri(backchannel + "/protocol/openid-connect/certs").build();
        decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(
                JwtValidators.createDefaultWithIssuer(issuer), new AudienceValidator("ribolov-api")));
        return decoder;
    }

    @Bean
    @Order(1)
    SecurityFilterChain mobileSecurity(HttpSecurity http) throws Exception {
        return http.securityMatcher("/api/mobile/**")
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .csrf(csrf -> csrf.disable()) // Only the bearer-token chain is exempt from CSRF.
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(HttpMethod.GET, "/api/mobile/v1/session", "/api/mobile/v1/access-contexts").authenticated()
                        .anyRequest().denyAll())
                .oauth2ResourceServer(resource -> resource.jwt(Customizer.withDefaults()))
                .build();
    }

    @Bean
    SecurityFilterChain webSecurity(HttpSecurity http, ClientRegistrationRepository registrations,
                                   @Value("${ribolov.web-url}") String webUrl) throws Exception {
        var authorizationRequests = new org.springframework.security.oauth2.client.web.DefaultOAuth2AuthorizationRequestResolver(
                registrations, "/oauth2/authorization");
        authorizationRequests.setAuthorizationRequestCustomizer(builder -> builder.additionalParameters(parameters -> {
            // A login older than five minutes asks for the password again, for changes that need a fresh one.
            parameters.put("max_age", 300);
            // Keycloak ranks ui_locales above the browser's Accept-Language; the language menu still overrides it.
            parameters.put("ui_locales", "sr");
        }));
        var loginSuccess = new SimpleUrlAuthenticationSuccessHandler(webUrl);
        loginSuccess.setAlwaysUseDefaultTargetUrl(true);
        var logoutSuccess = new OidcClientInitiatedLogoutSuccessHandler(registrations);
        logoutSuccess.setPostLogoutRedirectUri(webUrl);
        return http.authorizeHttpRequests(auth -> auth
                        .requestMatchers(HttpMethod.GET, "/actuator/health", "/actuator/health/liveness",
                                "/actuator/health/readiness", "/api/v1/csrf").permitAll()
                        .requestMatchers("/oauth2/**", "/login/**", "/error").permitAll()
                        .requestMatchers(HttpMethod.GET, "/api/v1/session", "/api/v1/access-contexts", "/api/v1/access-contexts/{id}",
                                "/api/v1/access-contexts/{id}/emblem").authenticated()
                        .requestMatchers("/api/v1/admin/**").authenticated()
                        // Each module authorizes the selected role and association on every request.
                        .requestMatchers("/api/v1/people/**").authenticated()
                        .requestMatchers("/api/v1/memberships/**", "/api/v1/membership-categories/**", "/api/v1/obligations/**",
                                "/api/v1/permit-products/**", "/api/v1/fishing-bans/**", "/api/v1/permit-requests/**", "/api/v1/permits/**",
                                "/api/v1/inspections/**").authenticated()
                        // The angler's own records; the module requires the caller's own angler role.
                        .requestMatchers(HttpMethod.GET, "/api/v1/portal/favorite-waters").authenticated()
                        .requestMatchers(HttpMethod.PUT, "/api/v1/portal/favorite-waters/*").authenticated()
                        .requestMatchers(HttpMethod.DELETE, "/api/v1/portal/favorite-waters/*").authenticated()
                        .requestMatchers(HttpMethod.GET, "/api/v1/portal/catches", "/api/v1/portal/catches/*/photos/*").authenticated()
                        .requestMatchers(HttpMethod.POST, "/api/v1/portal/catches").authenticated()
                        .requestMatchers(HttpMethod.PUT, "/api/v1/portal/catches/*", "/api/v1/portal/catches/*/ranking").authenticated()
                        .requestMatchers(HttpMethod.DELETE, "/api/v1/portal/catches/*").authenticated()
                        .requestMatchers(HttpMethod.GET, "/api/v1/portal/notifications").authenticated()
                        .requestMatchers(HttpMethod.POST, "/api/v1/portal/notifications/read").authenticated()
                        .requestMatchers(HttpMethod.GET, "/api/v1/portal/permits").authenticated()
                        .requestMatchers(HttpMethod.GET, "/api/v1/portal/memberships", "/api/v1/portal/memberships/*/card").authenticated()
                        .requestMatchers(HttpMethod.POST, "/api/v1/portal/memberships", "/api/v1/portal/memberships/preview",
                                "/api/v1/portal/memberships/*/withdraw").authenticated()
                        .requestMatchers(HttpMethod.POST, "/api/v1/portal/profile").authenticated()
                        .requestMatchers(HttpMethod.GET, "/api/v1/portal/permit-requests", "/api/v1/portal/permit-requests/*").authenticated()
                        .requestMatchers(HttpMethod.POST, "/api/v1/portal/permit-requests", "/api/v1/portal/permit-requests/preview",
                                "/api/v1/portal/permit-requests/*/withdraw").authenticated()
                        // The web site of associations: every signed-in user reads it, without a role; nothing is written.
                        .requestMatchers(HttpMethod.GET, "/api/v1/public/waters", "/api/v1/public/waters/*",
                                "/api/v1/public/waters/*/conditions").permitAll()
                        .requestMatchers(HttpMethod.GET, "/api/v1/site/**").authenticated()
                        // The signed-in user's own profile: read without a role; only the user's own photo is changed.
                        .requestMatchers(HttpMethod.GET, "/api/v1/me/profile", "/api/v1/me/photo", "/api/v1/profiles/*/memberships").authenticated()
                        .requestMatchers(HttpMethod.PUT, "/api/v1/me/photo").authenticated()
                        .requestMatchers(HttpMethod.GET, "/api/v1/posts", "/api/v1/posts/*/media/*", "/api/v1/posts/*/author-photo",
                                "/api/v1/posts/*/comments", "/api/v1/posts/*/comments/*/author-photo", "/api/v1/posts/authors", "/api/v1/posts/authors/*", "/api/v1/posts/*/likes", "/api/v1/posts/mine/count",
                                "/api/v1/posts/authors/*/photo").authenticated()
                        .requestMatchers(HttpMethod.POST, "/api/v1/posts", "/api/v1/posts/*/removal", "/api/v1/posts/*/comments",
                                "/api/v1/posts/*/comments/*/removal").authenticated()
                        .requestMatchers(HttpMethod.PUT, "/api/v1/posts/*/like").authenticated()
                        .requestMatchers(HttpMethod.DELETE, "/api/v1/posts/*/like").authenticated()
                        .requestMatchers(HttpMethod.POST, "/api/v1/account-invitations/preview", "/api/v1/account-invitations/code",
                                "/api/v1/account-invitations/accept").authenticated()
                        .requestMatchers(HttpMethod.POST, "/api/v1/invitations/preview", "/api/v1/invitations/accept").authenticated()
                        .anyRequest().denyAll())
                .exceptionHandling(errors -> errors.defaultAuthenticationEntryPointFor(
                        new HttpStatusEntryPoint(HttpStatus.UNAUTHORIZED),
                        request -> request.getServletPath().startsWith("/api/")))
                .oauth2Login(login -> login.successHandler(loginSuccess)
                        .authorizationEndpoint(endpoint -> endpoint.authorizationRequestResolver(authorizationRequests)))
                .logout(logout -> logout.logoutSuccessHandler(logoutSuccess))
                .build();
    }
}
