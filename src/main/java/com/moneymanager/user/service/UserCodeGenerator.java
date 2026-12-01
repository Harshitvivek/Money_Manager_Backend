package com.moneymanager.user.service;

import java.math.BigInteger;
import java.security.SecureRandom;
import org.springframework.stereotype.Component;

/**
 * Generates the public, non-secret Groups identifiers from 128 SecureRandom bits each: the user code ({@code U} plus
 * 26 uppercase Crockford-base32 characters) and the opaque user reference ({@code gu_} plus 26 such characters).
 * They are identifiers only, never credentials or invitation tokens.
 */
@Component
public class UserCodeGenerator {
    static final String ALPHABET = "0123456789ABCDEFGHJKMNPQRSTVWXYZ";
    private static final BigInteger MASK = BigInteger.valueOf(31);
    private final SecureRandom random = new SecureRandom();

    public String next() {
        return "U" + randomBase32();
    }

    public String nextGroupUserRef() {
        return "gu_" + randomBase32();
    }

    private String randomBase32() {
        byte[] bytes = new byte[16];
        random.nextBytes(bytes);
        BigInteger value = new BigInteger(1, bytes);
        char[] digits = new char[26];
        for (int index = digits.length - 1; index >= 0; index--) {
            digits[index] = ALPHABET.charAt(value.and(MASK).intValue());
            value = value.shiftRight(5);
        }
        return new String(digits);
    }
}
