package com.jvmux.common.util;

import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import net.jpountz.xxhash.XXHash32;
import net.jpountz.xxhash.XXHash64;
import net.jpountz.xxhash.XXHashFactory;

import java.nio.charset.StandardCharsets;

/**
 * Utility for computing 32-bit and 64-bit xxHash digests with a fixed seed.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class XxHasher {
    private static final XXHashFactory FACTORY = XXHashFactory.fastestInstance();
    private static final XXHash32 HASH_32 = FACTORY.hash32();
    private static final XXHash64 HASH_64 = FACTORY.hash64();
    private static final int SEED = 0x9747b28c;

    /**
     * Computes a 32-bit xxHash digest for an ASCII string.
     */
    public static int hash32(String input) {
        byte[] bytes = input.getBytes(StandardCharsets.US_ASCII);
        return HASH_32.hash(bytes, 0, bytes.length, SEED);
    }

    /**
     * Computes a 64-bit xxHash digest for a byte array.
     */
    public static long hash64(byte[] bytes) {
        return HASH_64.hash(bytes, 0, bytes.length, SEED);
    }
}