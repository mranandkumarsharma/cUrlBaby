package com.curlbaby;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.regex.Pattern;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Encrypts credentials at rest with AES-GCM. The key is a file next to the
 * database, so this protects a copied or shared database, not a compromised
 * user account.
 */
class Secrets {

    private static final String PREFIX = "enc:v1:";
    private static final int IV_BYTES = 12;
    private static final Pattern NAME =
            Pattern.compile("(?i).*(token|secret|password|passwd|key|auth|cookie).*");

    private final Path keyFile;
    private final SecureRandom random = new SecureRandom();

    Secrets(Path keyFile) {
        this.keyFile = keyFile;
    }

    /** True for variable and header names that usually hold credentials. */
    static boolean isSecret(String name) {
        return NAME.matcher(name).matches();
    }

    String encrypt(String text) {
        try {
            byte[] iv = new byte[IV_BYTES];
            random.nextBytes(iv);
            byte[] sealed = cipher(Cipher.ENCRYPT_MODE, key(true), iv)
                    .doFinal(text.getBytes(StandardCharsets.UTF_8));
            byte[] out = new byte[IV_BYTES + sealed.length];
            System.arraycopy(iv, 0, out, 0, IV_BYTES);
            System.arraycopy(sealed, 0, out, IV_BYTES, sealed.length);
            return PREFIX + Base64.getEncoder().encodeToString(out);
        } catch (GeneralSecurityException | IOException e) {
            throw new ApiCollectionManager.StorageException("Cannot encrypt: " + e.getMessage(), e);
        }
    }

    /** Values written before encryption was added are returned unchanged. */
    String decrypt(String stored) {
        if (!stored.startsWith(PREFIX)) {
            return stored;
        }
        try {
            byte[] data = Base64.getDecoder().decode(stored.substring(PREFIX.length()));
            byte[] iv = java.util.Arrays.copyOf(data, IV_BYTES);
            byte[] plain = cipher(Cipher.DECRYPT_MODE, key(false), iv)
                    .doFinal(data, IV_BYTES, data.length - IV_BYTES);
            return new String(plain, StandardCharsets.UTF_8);
        } catch (GeneralSecurityException | IOException | IllegalArgumentException e) {
            throw new ApiCollectionManager.StorageException(
                    "Cannot decrypt a stored secret; is " + keyFile + " the original key?", e);
        }
    }

    private static Cipher cipher(int mode, byte[] key, byte[] iv) throws GeneralSecurityException {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(mode, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, iv));
        return cipher;
    }

    private byte[] key(boolean create) throws IOException {
        if (create && !Files.exists(keyFile)) {
            byte[] key = new byte[32];
            random.nextBytes(key);
            // Write elsewhere and link into place, so no one sees a partial key.
            Path temp = Files.createTempFile(keyFile.toAbsolutePath().getParent(), ".key", ".tmp");
            try {
                Console.restrictToOwner(temp);
                Files.write(temp, key);
                Files.move(temp, keyFile);
            } catch (FileAlreadyExistsException e) {
                // Another process created it first; use theirs.
            } finally {
                Files.deleteIfExists(temp);
            }
        }
        return Files.readAllBytes(keyFile);
    }
}
