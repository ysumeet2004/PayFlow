package com.payflow.shared.security;

import com.nimbusds.jose.jwk.source.ImmutableSecret;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.UUID;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.stereotype.Component;

@Component
public class TokenService {

    public static final String ISSUER = "payflow";
    public static final String CLAIM_COMPANY = "cid";
    public static final String CLAIM_MEMBERSHIP = "mid";
    public static final String CLAIM_AUTHZ_VERSION = "ver";

    private final SecurityProperties properties;
    private final JwtEncoder encoder;
    private final JwtDecoder decoder;
    private final SecureRandom random = new SecureRandom();

    public TokenService(SecurityProperties properties) {
        this.properties = properties;
        byte[] secret = Base64.getDecoder().decode(properties.jwtSecret());
        if (secret.length < 64) {
            throw new IllegalStateException("JWT secret must be at least 512 bits");
        }
        SecretKey key = new SecretKeySpec(secret, "HmacSHA512");
        this.encoder = new NimbusJwtEncoder(new ImmutableSecret<>(key));
        NimbusJwtDecoder nimbus = NimbusJwtDecoder.withSecretKey(key).macAlgorithm(MacAlgorithm.HS512).build();
        nimbus.setJwtValidator(JwtValidators.createDefaultWithIssuer(ISSUER));
        this.decoder = nimbus;
    }

    public IssuedAccessToken issueAccessToken(UUID userId, UUID companyId, UUID membershipId, Integer authzVersion) {
        Instant now = Instant.now();
        Instant expiresAt = now.plus(properties.accessTokenTtl());
        JwtClaimsSet.Builder claims = JwtClaimsSet.builder()
                .issuer(ISSUER)
                .subject(userId.toString())
                .issuedAt(now)
                .expiresAt(expiresAt)
                .id(UUID.randomUUID().toString());
        if (companyId != null) {
            claims.claim(CLAIM_COMPANY, companyId.toString())
                    .claim(CLAIM_MEMBERSHIP, membershipId.toString())
                    .claim(CLAIM_AUTHZ_VERSION, authzVersion);
        }
        JwsHeader header = JwsHeader.with(MacAlgorithm.HS512).build();
        String token = encoder.encode(JwtEncoderParameters.from(header, claims.build())).getTokenValue();
        return new IssuedAccessToken(token, expiresAt);
    }

    public JwtDecoder decoder() {
        return decoder;
    }

    public String newOpaqueToken() {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    public static String sha256(String value) {
        try {
            java.security.MessageDigest digest = java.security.MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }

    public record IssuedAccessToken(String token, Instant expiresAt) {
    }
}
