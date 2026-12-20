package com.payflow.shared.crypto;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.stereotype.Component;

@Component
public class DataCipher {

    private static final int NONCE_BYTES = 12;
    private static final int TAG_BITS = 128;

    private final SecretKey key;
    private final String keyId;
    private final Map<String, SecretKey> keyring;
    private final SecureRandom random = new SecureRandom();

    public DataCipher(CryptoProperties properties) {
        this.key = aesKey(properties.dataKey());
        this.keyId = properties.dataKeyId();
        Map<String, SecretKey> ring = new LinkedHashMap<>();
        ring.put(keyId, key);
        String previous = properties.previousDataKeys();
        if (previous != null && !previous.isBlank()) {
            for (String entry : previous.split(",")) {
                int colon = entry.indexOf(':');
                if (colon < 1) {
                    throw new IllegalStateException("Previous data keys must be id:base64 pairs");
                }
                String id = entry.substring(0, colon).trim();
                if (ring.containsKey(id)) {
                    throw new IllegalStateException("Data key id " + id + " is configured twice");
                }
                ring.put(id, aesKey(entry.substring(colon + 1).trim()));
            }
        }
        this.keyring = Map.copyOf(ring);
    }

    private static SecretKey aesKey(String base64) {
        byte[] raw = Base64.getDecoder().decode(base64);
        if (raw.length != 32) {
            throw new IllegalStateException("Data key must be 256 bits");
        }
        return new SecretKeySpec(raw, "AES");
    }

    public Set<String> keyIds() {
        return keyring.keySet();
    }

    public boolean isCurrent(String rowKeyId) {
        return keyId.equals(rowKeyId);
    }

    public record Sealed(byte[] ciphertext, String keyId) {
    }

    public String keyId() {
        return keyId;
    }

    public Sealed encrypt(String plaintext, String context) {
        try {
            byte[] nonce = new byte[NONCE_BYTES];
            random.nextBytes(nonce);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, nonce));
            cipher.updateAAD(context.getBytes(StandardCharsets.UTF_8));
            byte[] body = cipher.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));
            return new Sealed(ByteBuffer.allocate(nonce.length + body.length).put(nonce).put(body).array(), keyId);
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("Encryption failed", ex);
        }
    }

    public String decrypt(byte[] sealed, String rowKeyId, String context) {
        SecretKey rowKey = rowKeyId == null ? null : keyring.get(rowKeyId);
        if (rowKey == null) {
            throw new IllegalStateException("Unknown data key id");
        }
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, rowKey, new GCMParameterSpec(TAG_BITS, sealed, 0, NONCE_BYTES));
            cipher.updateAAD(context.getBytes(StandardCharsets.UTF_8));
            return new String(cipher.doFinal(sealed, NONCE_BYTES, sealed.length - NONCE_BYTES), StandardCharsets.UTF_8);
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("Decryption failed", ex);
        }
    }

    public static String last4(String value) {
        String clean = value.replaceAll("[^0-9A-Za-z]", "");
        return clean.length() <= 4 ? clean : clean.substring(clean.length() - 4);
    }

    public static String mask(String last4) {
        return last4 == null ? null : "XXXXXX" + last4;
    }
}
