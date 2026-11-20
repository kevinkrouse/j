/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.extension.clojure;

import static org.junit.jupiter.api.Assertions.*;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

public class BencodeTest {
    private static byte[] encoded(Object value) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        Bencode.write(output, value);
        return output.toByteArray();
    }

    private static InputStream bytes(String value) {
        return new ByteArrayInputStream(value.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void lengthsCountUtf8BytesAndConsecutiveFramesConsumeNoMoreThanTheirOwnBytes() throws Exception {
        String unicode = "é中😀";
        assertArrayEquals(("9:" + unicode).getBytes(StandardCharsets.UTF_8), encoded(unicode));
        List<Object> frames = List.of(Map.of("value", unicode), Long.MIN_VALUE, Long.MAX_VALUE, "", List.of());
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        for (Object frame : frames)
            Bencode.write(output, frame);
        InputStream input = new FilterInputStream(new ByteArrayInputStream(output.toByteArray())) {
            @Override
            public int read(byte[] target, int offset, int length) throws IOException {
                return super.read(target, offset, Math.min(1, length));
            }
        };
        for (Object frame : frames)
            assertEquals(frame, Bencode.read(input));
        assertNull(Bencode.read(input));
    }

    @Test
    void integerWidthsAreNormalizedToLongWithoutLosingBoundaryValues() throws Exception {
        List<Object> source = List.of((byte) -2, (short) 300, 42, 0L, Long.MIN_VALUE, Long.MAX_VALUE);
        assertEquals(List.of(-2L, 300L, 42L, 0L, Long.MIN_VALUE, Long.MAX_VALUE),
                Bencode.read(new ByteArrayInputStream(encoded(source))));
    }

    @Test
    void everyTruncatedPrefixFailsInsteadOfBecomingCleanEof() throws Exception {
        byte[] message = encoded(Map.of("out", "héllo 中😀", "status", List.of("done")));
        for (int length = 1; length < message.length; ++length) {
            byte[] partial = Arrays.copyOf(message, length);
            assertThrows(IOException.class, () -> Bencode.read(new ByteArrayInputStream(partial)), "cut " + length);
        }
        assertNull(Bencode.read(new ByteArrayInputStream(new byte[0])));
    }

    @ParameterizedTest
    @ValueSource(strings = {"e", "x", " ", "ie", "i-e", "i-0e", "i01e", "i+1e", "i1xe",
        "i9223372036854775808e", "i-9223372036854775809e", "01:a", "-1:a", "1xa", "999999999999999999999:a",
        "di1e1:ae", "d1:ai1e1:ai2ee"})
    void malformedFramesAndDuplicateDictionaryKeysAreRejected(String wire) {
        assertThrows(IOException.class, () -> Bencode.read(bytes(wire)));
    }

    @Test
    void malformedUtf8AndUnpairedJavaSurrogatesAreRejected() {
        for (byte[] malformed : List.of(new byte[] {(byte) 0xc0, (byte) 0xaf},
                new byte[] {(byte) 0xed, (byte) 0xa0, (byte) 0x80}, new byte[] {(byte) 0xff})) {
            ByteArrayOutputStream wire = new ByteArrayOutputStream();
            wire.writeBytes((malformed.length + ":").getBytes(StandardCharsets.US_ASCII));
            wire.writeBytes(malformed);
            assertThrows(IOException.class, () -> Bencode.read(new ByteArrayInputStream(wire.toByteArray())));
        }
        assertThrows(IOException.class, () -> encoded("\ud800"));
        assertThrows(IOException.class, () -> encoded("\udc00"));
    }

    @Test
    void byteAndNestingLimitsApplyToWholeFramesIncludingContainerOverhead() throws Exception {
        assertEquals("a", Bencode.read(bytes("1:a"), 3, 1));
        assertThrows(IOException.class, () -> Bencode.read(bytes("1:a"), 2, 1));
        assertEquals(List.of("a", "b"), Bencode.read(bytes("l1:a1:be"), 8, 1));
        assertThrows(IOException.class, () -> Bencode.read(bytes("l1:a1:be"), 7, 1));
        assertEquals(List.of(List.of("a")), Bencode.read(bytes("ll1:aee"), 20, 2));
        assertThrows(IOException.class, () -> Bencode.read(bytes("ll1:aee"), 20, 1));
        assertThrows(IOException.class, () -> Bencode.read(bytes("32000000:"), 100, 2));
        assertThrows(IllegalArgumentException.class, () -> Bencode.read(bytes("0:"), 0, 1));
    }

    @Test
    void dictionaryEncodingSortsUtf8BytesRatherThanUtf16CodeUnits() throws Exception {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("𐀀", 2L);
        map.put("\ue000", 1L);
        assertArrayEquals("d3:\ue000i1e4:𐀀i2ee".getBytes(StandardCharsets.UTF_8), encoded(map));
        assertEquals(map, Bencode.read(bytes("d4:𐀀i2e3:\ue000i1ee")));
    }

    @Test
    void decodedCollectionsCannotBeMutatedWhileSharedByAsyncConsumers() throws Exception {
        Map<?, ?> map = (Map<?, ?>) Bencode.read(bytes("d1:ali1eee"));
        assertThrows(UnsupportedOperationException.class, map::clear);
        List<?> nested = (List<?>) map.get("a");
        assertThrows(UnsupportedOperationException.class, nested::clear);
    }

    @Test
    void unsupportedOutgoingValuesDoNotGetSilentlyCoerced() {
        for (Object value : List.of(1.5, true, Map.of(1, "not a string key"), new Object()))
            assertThrows(IOException.class, () -> encoded(value));
        assertThrows(IOException.class, () -> encoded(null));
    }

    @Test
    void seededNestedUnicodeRoundTrips() throws Exception {
        Random random = new Random(0x4e5245504cL);
        for (int i = 0; i < 2000; ++i) {
            Object source = randomValue(random, 0);
            assertEquals(source, Bencode.read(new ByteArrayInputStream(encoded(source))));
        }
    }

    private static Object randomValue(Random random, int depth) {
        int kind = random.nextInt(depth == 4 ? 2 : 4);
        if (kind == 0)
            return random.nextLong();
        if (kind == 1)
            return randomString(random);
        int count = random.nextInt(5);
        if (kind == 2) {
            List<Object> values = new ArrayList<>();
            for (int i = 0; i < count; ++i)
                values.add(randomValue(random, depth + 1));
            return values;
        }
        Map<String, Object> values = new LinkedHashMap<>();
        for (int i = 0; i < count; ++i)
            values.put("key" + i + randomString(random), randomValue(random, depth + 1));
        return values;
    }

    private static String randomString(Random random) {
        int[] alphabet = {'a', '"', '\\', '\n', 0, 0xe9, 0x4e2d, 0x1f600};
        StringBuilder value = new StringBuilder();
        int length = random.nextInt(12);
        for (int i = 0; i < length; ++i)
            value.appendCodePoint(alphabet[random.nextInt(alphabet.length)]);
        return value.toString();
    }
}
