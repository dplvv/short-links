package ru.dplvv.links.infra;

import java.security.SecureRandom;
import java.util.function.Supplier;

public final class SecureCodes implements Supplier<String> {
    private static final String ALPHABET =
            "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz";
    private final SecureRandom random = new SecureRandom();
    private final int length;

    public SecureCodes(int length) {
        this.length = length;
    }

    @Override
    public String get() {
        StringBuilder code = new StringBuilder(length);
        for (int i = 0; i < length; i++) {
            code.append(ALPHABET.charAt(random.nextInt(ALPHABET.length())));
        }
        return code.toString();
    }
}
