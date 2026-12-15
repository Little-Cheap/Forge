package com.forge.common.id;

import java.security.SecureRandom;
import java.util.UUID;

/**
 * UUIDv7（RFC 9562）：前 48 位为毫秒时间戳，天然按时间有序，避免随机 UUID 的索引热点。
 * 数据库列保持 uuid 类型，无需额外类型转换。
 */
public final class Uuid7 {

    private static final SecureRandom RANDOM = new SecureRandom();

    private Uuid7() {
    }

    public static UUID generate() {
        long timestamp = System.currentTimeMillis() & 0xFFFFFFFFFFFFL;
        long mostSignificantBits = (timestamp << 16) | 0x7000L | (RANDOM.nextLong() & 0x0FFFL);
        long leastSignificantBits = RANDOM.nextLong();
        leastSignificantBits = (leastSignificantBits & 0x3FFFFFFFFFFFFFFFL) | 0x8000000000000000L;
        return new UUID(mostSignificantBits, leastSignificantBits);
    }

    public static String generateString() {
        return generate().toString();
    }
}
