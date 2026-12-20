package com.payflow.shared.crypto;

import jakarta.validation.constraints.NotBlank;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties(prefix = "payflow.crypto")
public record CryptoProperties(@NotBlank String dataKey, @NotBlank String dataKeyId, String previousDataKeys) {
}
