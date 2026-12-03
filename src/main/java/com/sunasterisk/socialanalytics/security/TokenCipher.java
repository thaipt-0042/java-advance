package com.sunasterisk.socialanalytics.security;

import java.util.Base64;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.security.crypto.encrypt.AesGcmBytesEncryptor;
import org.springframework.security.crypto.encrypt.BytesEncryptor;

/**
 * AES-256-GCM for the stored OAuth2 tokens ({@code docs/cau-hoi-lam-ro.md} Q8), done by Spring Security's
 * {@link AesGcmBytesEncryptor}: a fresh random IV for each value, stored in front of the ciphertext, and GCM's tag
 * makes a wrong key or an altered value fail instead of decrypting to garbage. This class only checks the key and
 * turns every unreadable value into {@link TokenDecryptionException}.
 */
public final class TokenCipher {

    static final int KEY_BYTES = 32;

    private final BytesEncryptor encryptor;

    private TokenCipher(BytesEncryptor encryptor) {
        this.encryptor = encryptor;
    }

    /**
     * @param base64Key 32 bytes in Base64 ({@code openssl rand -base64 32})
     * @throws IllegalArgumentException not Base64, or not 32 bytes
     */
    public static TokenCipher fromBase64Key(String base64Key) {
        byte[] bytes;
        try {
            bytes = Base64.getDecoder().decode(base64Key.strip());
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException("Token encryption key is not valid Base64");
        }
        if (bytes.length != KEY_BYTES) {
            throw new IllegalArgumentException(
                    "Token encryption key must be %d bytes (got %d)".formatted(KEY_BYTES, bytes.length));
        }
        return new TokenCipher(AesGcmBytesEncryptor.withSecretKey(new SecretKeySpec(bytes, "AES")).build());
    }

    public byte[] encrypt(byte[] plain) {
        return encryptor.encrypt(plain);
    }

    /** @throws TokenDecryptionException another key, or an altered or truncated value */
    public byte[] decrypt(byte[] stored) {
        try {
            return encryptor.decrypt(stored);
        } catch (IllegalStateException ex) {
            // Wrong key, altered value, or no room for the tag.
            throw new TokenDecryptionException();
        } catch (IndexOutOfBoundsException ex) {
            // Shorter than the IV.
            throw new TokenDecryptionException();
        }
    }

    /** The stored token can't be read with this key: the user just has to log in again. */
    public static final class TokenDecryptionException extends RuntimeException {

        TokenDecryptionException() {
            super("Stored token cannot be decrypted with the current key", null, false, false);
        }
    }
}
