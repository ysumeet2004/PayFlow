package com.payflow.identity;

import com.payflow.shared.error.ApiException;
import java.util.Locale;
import java.util.Set;
import org.springframework.stereotype.Component;

@Component
public class PasswordPolicy {

    private static final int MIN_LENGTH = 12;
    private static final int MAX_LENGTH = 128;
    private static final Set<String> BANNED = Set.of(
            "password1234", "password12345", "passw0rd1234", "qwerty123456", "123456789012", "letmein12345",
            "welcome12345", "admin1234567", "payflow12345", "iloveyou1234", "changeme1234");

    public void validate(String password, String email) {
        if (password == null || password.length() < MIN_LENGTH) {
            throw ApiException.validation("password", "must be at least " + MIN_LENGTH + " characters");
        }
        if (password.length() > MAX_LENGTH) {
            throw ApiException.validation("password", "must be at most " + MAX_LENGTH + " characters");
        }
        int classes = 0;
        classes += password.chars().anyMatch(Character::isLowerCase) ? 1 : 0;
        classes += password.chars().anyMatch(Character::isUpperCase) ? 1 : 0;
        classes += password.chars().anyMatch(Character::isDigit) ? 1 : 0;
        classes += password.chars().anyMatch(c -> !Character.isLetterOrDigit(c)) ? 1 : 0;
        if (classes < 3) {
            throw ApiException.validation("password", "must mix at least three of lowercase, uppercase, digits and symbols");
        }
        String lower = password.toLowerCase(Locale.ROOT);
        if (BANNED.contains(lower)) {
            throw ApiException.validation("password", "is too common");
        }
        if (email != null) {
            String local = email.toLowerCase(Locale.ROOT).split("@")[0];
            if (local.length() >= 4 && lower.contains(local)) {
                throw ApiException.validation("password", "must not contain your email name");
            }
        }
    }
}
