package com.syncspace.configuration;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.core.convert.converter.Converter;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;

/**
 * Maps a validated Keycloak (OIDC) access token to the same authentication
 * shape the local JWT filter produces: principal = the SyncSpace user UUID,
 * authorities = {@code ROLE_USER} plus one {@code ROLE_<realm role>} per
 * Keycloak realm role. That keeps every {@code @AuthenticationPrincipal UUID}
 * controller working unchanged for both token types.
 *
 * <p>The user id comes from the {@code syncspace_user_id} claim when present
 * (add it with a Keycloak protocol mapper backed by a user attribute — see
 * docs/oauth-oidc.md), otherwise from {@code sub} when that parses as a UUID.
 * A token with neither yields an authentication with a null principal and no
 * authorities, which the authorization rules reject for protected endpoints.
 */
public class OidcJwtAuthenticationConverter implements Converter<Jwt, AbstractAuthenticationToken> {

    static final String USER_ID_CLAIM = "syncspace_user_id";

    @Override
    public AbstractAuthenticationToken convert(Jwt jwt) {
        UUID userId = userIdFrom(jwt);
        if (userId == null) {
            return new UsernamePasswordAuthenticationToken(null, jwt, List.of());
        }
        List<GrantedAuthority> authorities = new ArrayList<>();
        authorities.add(new SimpleGrantedAuthority("ROLE_USER"));
        for (String role : realmRoles(jwt)) {
            authorities.add(new SimpleGrantedAuthority("ROLE_" + role.toUpperCase().replace('-', '_')));
        }
        return new UsernamePasswordAuthenticationToken(userId, jwt, authorities);
    }

    private UUID userIdFrom(Jwt jwt) {
        Object claim = jwt.getClaim(USER_ID_CLAIM);
        if (claim instanceof String value) {
            UUID parsed = parseUuid(value);
            if (parsed != null) {
                return parsed;
            }
        }
        return parseUuid(jwt.getSubject());
    }

    private UUID parseUuid(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return UUID.fromString(value.trim());
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    @SuppressWarnings("unchecked")
    private List<String> realmRoles(Jwt jwt) {
        Object realmAccess = jwt.getClaim("realm_access");
        if (realmAccess instanceof Map<?, ?> map && map.get("roles") instanceof Collection<?> roles) {
            return roles.stream().filter(String.class::isInstance).map(String.class::cast).toList();
        }
        return List.of();
    }
}
