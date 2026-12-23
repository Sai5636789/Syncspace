package com.syncspace.configuration;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.oauth2.jwt.Jwt;

class OidcJwtAuthenticationConverterTest {

    private final OidcJwtAuthenticationConverter converter = new OidcJwtAuthenticationConverter();

    private Jwt.Builder baseJwt() {
        return Jwt.withTokenValue("token")
                .header("alg", "RS256")
                .issuedAt(Instant.now())
                .expiresAt(Instant.now().plusSeconds(300));
    }

    @Test
    void mapsSyncspaceUserIdClaimToUuidPrincipalAndRealmRoles() {
        UUID userId = UUID.randomUUID();
        Jwt jwt = baseJwt()
                .subject(UUID.randomUUID().toString())
                .claim("syncspace_user_id", userId.toString())
                .claim("realm_access", Map.of("roles", List.of("workspace-admin", "offline_access")))
                .build();

        AbstractAuthenticationToken auth = converter.convert(jwt);

        assertThat(auth.getPrincipal()).isEqualTo(userId);
        assertThat(auth.getAuthorities()).extracting("authority")
                .containsExactlyInAnyOrder("ROLE_USER", "ROLE_WORKSPACE_ADMIN", "ROLE_OFFLINE_ACCESS");
    }

    @Test
    void fallsBackToUuidSubjectWhenClaimAbsent() {
        UUID subject = UUID.randomUUID();
        Jwt jwt = baseJwt().subject(subject.toString()).build();

        AbstractAuthenticationToken auth = converter.convert(jwt);

        assertThat(auth.getPrincipal()).isEqualTo(subject);
        assertThat(auth.getAuthorities()).extracting("authority").containsExactly("ROLE_USER");
    }

    @Test
    void nonUuidIdentityYieldsNoPrincipalAndNoAuthorities() {
        Jwt jwt = baseJwt().subject("not-a-uuid").claim("syncspace_user_id", "also-not").build();

        AbstractAuthenticationToken auth = converter.convert(jwt);

        assertThat(auth.getPrincipal()).isNull();
        assertThat(auth.getAuthorities()).isEmpty();
    }
}
