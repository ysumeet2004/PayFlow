package com.payflow.shared;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.payflow.shared.crypto.CryptoProperties;
import com.payflow.shared.crypto.DataCipher;
import java.util.Base64;
import org.junit.jupiter.api.Test;

class DataCipherTest {

    private final DataCipher cipher = new DataCipher(new CryptoProperties(Base64.getEncoder().encodeToString(new byte[32]), "k1", null));

    @Test
    void roundTripsWithMatchingContext() {
        DataCipher.Sealed sealed = cipher.encrypt("123456789012", "bank:a:b");
        assertThat(new String(sealed.ciphertext(), java.nio.charset.StandardCharsets.ISO_8859_1)).doesNotContain("123456789012");
        assertThat(cipher.decrypt(sealed.ciphertext(), "k1", "bank:a:b")).isEqualTo("123456789012");
    }

    @Test
    void refusesCiphertextMovedToAnotherRow() {
        DataCipher.Sealed sealed = cipher.encrypt("123456789012", "bank:a:b");
        assertThatThrownBy(() -> cipher.decrypt(sealed.ciphertext(), "k1", "bank:a:c")).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void usesFreshNonceEachTime() {
        assertThat(cipher.encrypt("same", "ctx").ciphertext()).isNotEqualTo(cipher.encrypt("same", "ctx").ciphertext());
    }

    @Test
    void masksToLastFour() {
        assertThat(DataCipher.mask(DataCipher.last4("1234 5678 9012"))).isEqualTo("XXXXXX9012");
    }

    @Test
    void decryptsWithPreviousKeysAfterRotation() {
        String oldKey = Base64.getEncoder().encodeToString(new byte[32]);
        byte[] fresh = new byte[32];
        fresh[0] = 7;
        String newKey = Base64.getEncoder().encodeToString(fresh);
        DataCipher.Sealed old = cipher.encrypt("123456789012", "bank:a:b");
        DataCipher rotated = new DataCipher(new CryptoProperties(newKey, "k2", "k1:" + oldKey));
        assertThat(rotated.decrypt(old.ciphertext(), "k1", "bank:a:b")).isEqualTo("123456789012");
        DataCipher.Sealed resealed = rotated.encrypt("123456789012", "bank:a:b");
        assertThat(resealed.keyId()).isEqualTo("k2");
        assertThat(rotated.isCurrent("k2")).isTrue();
        assertThat(rotated.isCurrent("k1")).isFalse();
        assertThatThrownBy(() -> cipher.decrypt(resealed.ciphertext(), "k2", "bank:a:b")).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void rejectsUnknownOrDuplicateKeyIds() {
        String key = Base64.getEncoder().encodeToString(new byte[32]);
        assertThatThrownBy(() -> cipher.decrypt(new byte[40], "k9", "ctx")).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> new DataCipher(new CryptoProperties(key, "k1", "k1:" + key))).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> new DataCipher(new CryptoProperties(key, "k1", "broken"))).isInstanceOf(IllegalStateException.class);
    }
}
