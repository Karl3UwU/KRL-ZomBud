package io.github.karl3uwu.zombud.core;

import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.X509EncodedKeySpec;

/**
 * Ed25519 signature checks with the JDK's own provider (in {@code java.base} since Java 22; the game ships Java 25),
 * so krl-core, the agent and the launcher need no crypto library for verifying.
 */
public final class Ed25519 {
    private Ed25519() {}

    /** DER prefix of an X.509 SubjectPublicKeyInfo for an Ed25519 key (OID 1.3.101.112); the 32 key bytes follow. */
    private static final byte[] X509_PREFIX = {0x30, 0x2a, 0x30, 0x05, 0x06, 0x03, 0x2b, 0x65, 0x70, 0x03, 0x21, 0x00};

    /**
     * True when {@code signature} is a valid Ed25519 signature of {@code message} by the raw 32-byte public key.
     *
     * @throws GeneralSecurityException when the key can't be used at all (wrong length, not a curve point)
     */
    public static boolean verify(byte[] publicKey32, byte[] message, byte[] signature) throws GeneralSecurityException {
        if (publicKey32 == null || publicKey32.length != 32) {
            throw new java.security.InvalidKeyException("Ed25519 public key must be 32 bytes");
        }
        byte[] der = new byte[X509_PREFIX.length + 32];
        System.arraycopy(X509_PREFIX, 0, der, 0, X509_PREFIX.length);
        System.arraycopy(publicKey32, 0, der, X509_PREFIX.length, 32);
        PublicKey key = KeyFactory.getInstance("Ed25519").generatePublic(new X509EncodedKeySpec(der));
        Signature s = Signature.getInstance("Ed25519");
        s.initVerify(key);
        s.update(message);
        if (signature == null || signature.length != 64) return false;
        return s.verify(signature);
    }
}
