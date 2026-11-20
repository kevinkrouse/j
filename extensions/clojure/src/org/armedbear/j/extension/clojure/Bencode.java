/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.extension.clojure;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** nREPL uses textual UTF-8 byte strings, not arbitrary binary bencode values. */
public final class Bencode {
    private static final int MAX_BYTES = 32 * 1024 * 1024;
    private static final int MAX_DEPTH = 128;

    private Bencode() {}

    public static Object read(InputStream input) throws IOException {
        return read(input, MAX_BYTES, MAX_DEPTH);
    }

    public static Object read(InputStream input, int maxBytes, int maxDepth) throws IOException {
        if (maxBytes < 1 || maxDepth < 1)
            throw new IllegalArgumentException("Bencode limits must be positive");
        Decoder decoder = new Decoder(input, maxBytes, maxDepth);
        int first = decoder.take();
        return first < 0 ? null : decoder.value(first, 0);
    }

    public static void write(OutputStream output, Object value) throws IOException {
        new Encoder(output).value(value, 0);
    }

    static void validate(Object value) throws IOException {
        encodedSize(value, 0);
    }

    private static int encodedSize(Object value, int depth) throws IOException {
        if (value instanceof String text) {
            int bytes = utf8Length(text);
            return checkedSize((long) bytes + decimalLength(bytes) + 1);
        }
        if (value instanceof Byte || value instanceof Short || value instanceof Integer || value instanceof Long)
            return decimalLength(((Number) value).longValue()) + 2;
        if (depth >= MAX_DEPTH)
            throw new IOException("Bencode nesting exceeds limit");
        int bytes = 2;
        if (value instanceof List<?> list) {
            for (Object item : list)
                bytes = checkedSize((long) bytes + encodedSize(item, depth + 1));
        } else if (value instanceof Map<?, ?> map) {
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                if (!(entry.getKey() instanceof String key))
                    throw new IOException("Bencode dictionary key is not a string");
                bytes = checkedSize((long) bytes + encodedSize(key, depth + 1));
                bytes = checkedSize((long) bytes + encodedSize(entry.getValue(), depth + 1));
            }
        } else {
            throw new IOException("Unsupported nREPL bencode value");
        }
        return bytes;
    }

    private static int checkedSize(long bytes) throws IOException {
        if (bytes > MAX_BYTES)
            throw new IOException("Bencode frame exceeds byte limit");
        return (int) bytes;
    }

    private static int decimalLength(long value) {
        int length = value < 0 ? 1 : 0;
        do {
            ++length;
            value /= 10;
        } while (value != 0);
        return length;
    }

    private static int utf8Length(String text) throws IOException {
        long bytes = 0;
        for (int i = 0; i < text.length(); ++i) {
            char c = text.charAt(i);
            if (c < 0x80)
                ++bytes;
            else if (c < 0x800)
                bytes += 2;
            else if (Character.isHighSurrogate(c)) {
                if (++i == text.length() || !Character.isLowSurrogate(text.charAt(i)))
                    throw new IOException("Unpaired surrogate in nREPL string");
                bytes += 4;
            } else if (Character.isLowSurrogate(c)) {
                throw new IOException("Unpaired surrogate in nREPL string");
            } else {
                bytes += 3;
            }
            if (bytes > MAX_BYTES)
                throw new IOException("Bencode string exceeds frame limit");
        }
        return (int) bytes;
    }

    private static final class Decoder {
        private final InputStream input;
        private final int maxBytes;
        private final int maxDepth;
        private int consumed;

        Decoder(InputStream input, int maxBytes, int maxDepth) {
            this.input = input;
            this.maxBytes = maxBytes;
            this.maxDepth = maxDepth;
        }

        int take() throws IOException {
            int next = input.read();
            if (next >= 0) {
                if (consumed == maxBytes)
                    throw new IOException("Bencode frame exceeds byte limit");
                ++consumed;
            }
            return next;
        }

        int required() throws IOException {
            int next = take();
            if (next < 0)
                throw new EOFException("Truncated bencode frame");
            return next;
        }

        Object value(int tag, int depth) throws IOException {
            if (tag >= '0' && tag <= '9')
                return text(tag);
            if (tag == 'i')
                return integer();
            if (tag != 'l' && tag != 'd')
                throw new IOException("Invalid bencode value tag");
            if (depth >= maxDepth)
                throw new IOException("Bencode nesting exceeds limit");
            int next = required();
            if (tag == 'l') {
                if (next == 'e')
                    return List.of();
                ArrayList<Object> values = new ArrayList<>();
                while (next != 'e') {
                    values.add(value(next, depth + 1));
                    next = required();
                }
                return Collections.unmodifiableList(values);
            }
            if (next == 'e')
                return Map.of();
            LinkedHashMap<String, Object> values = new LinkedHashMap<>();
            while (next != 'e') {
                if (next < '0' || next > '9')
                    throw new IOException("Bencode dictionary key is not a string");
                String key = text(next);
                Object item = value(required(), depth + 1);
                if (values.putIfAbsent(key, item) != null)
                    throw new IOException("Duplicate bencode dictionary key");
                next = required();
            }
            return Collections.unmodifiableMap(values);
        }

        private long integer() throws IOException {
            int next = required();
            boolean negative = next == '-';
            if (negative)
                next = required();
            if (next < '0' || next > '9')
                throw new IOException("Invalid bencode integer");
            boolean zero = next == '0';
            long limit = negative ? Long.MIN_VALUE : -Long.MAX_VALUE;
            long result = 0;
            int digits = 0;
            while (next != 'e') {
                if (next < '0' || next > '9' || zero && digits != 0)
                    throw new IOException("Invalid bencode integer");
                int digit = next - '0';
                if (result < limit / 10 || result * 10 < limit + digit)
                    throw new IOException("Bencode integer overflow");
                result = result * 10 - digit;
                ++digits;
                next = required();
            }
            if (negative && zero)
                throw new IOException("Negative zero in bencode integer");
            return negative ? result : -result;
        }

        private String text(int first) throws IOException {
            int length = first - '0';
            int next = required();
            if (first == '0' && next != ':')
                throw new IOException("Leading zero in bencode length");
            while (next != ':') {
                if (next < '0' || next > '9' || length > (maxBytes - (next - '0')) / 10)
                    throw new IOException("Invalid or oversized bencode length");
                length = length * 10 + next - '0';
                next = required();
            }
            if (length > maxBytes - consumed)
                throw new IOException("Bencode string exceeds frame limit");
            if (length == 0)
                return "";
            byte[] bytes = new byte[length];
            int offset = 0;
            boolean ascii = true;
            while (offset < length) {
                int count = input.read(bytes, offset, length - offset);
                if (count < 0)
                    throw new EOFException("Truncated bencode string");
                if (count == 0) {
                    bytes[offset++] = (byte) required();
                    continue;
                }
                consumed += count;
                offset += count;
            }
            for (byte value : bytes)
                if (value < 0) {
                    ascii = false;
                    break;
                }
            if (ascii)
                return new String(bytes, StandardCharsets.US_ASCII);
            try {
                return StandardCharsets.UTF_8.newDecoder()
                        .onMalformedInput(CodingErrorAction.REPORT)
                        .onUnmappableCharacter(CodingErrorAction.REPORT)
                        .decode(ByteBuffer.wrap(bytes)).toString();
            }
            catch (CharacterCodingException e) {
                throw new IOException("Invalid UTF-8 in nREPL string", e);
            }
        }
    }

    private static final class Encoder {
        private record Key(byte[] bytes, Object value) {}

        private final OutputStream output;
        private final byte[] digits = new byte[20];
        private int written;

        Encoder(OutputStream output) {
            this.output = output;
        }

        void value(Object value, int depth) throws IOException {
            if (value instanceof String text) {
                text(utf8(text));
            } else if (value instanceof Byte || value instanceof Short || value instanceof Integer || value instanceof Long) {
                one('i');
                decimal(((Number) value).longValue());
                one('e');
            } else if (value instanceof List<?> list) {
                container(depth);
                one('l');
                for (Object item : list)
                    value(item, depth + 1);
                one('e');
            } else if (value instanceof Map<?, ?> map) {
                container(depth);
                ArrayList<Key> keys = new ArrayList<>();
                long keyBytes = 2;
                for (Map.Entry<?, ?> entry : map.entrySet()) {
                    if (!(entry.getKey() instanceof String key))
                        throw new IOException("Bencode dictionary key is not a string");
                    byte[] encoded = utf8(key);
                    keyBytes += encoded.length + 3L;
                    if (keyBytes > MAX_BYTES)
                        throw new IOException("Bencode dictionary exceeds frame limit");
                    keys.add(new Key(encoded, entry.getValue()));
                }
                keys.sort((a, b) -> Arrays.compareUnsigned(a.bytes(), b.bytes()));
                one('d');
                for (Key key : keys) {
                    text(key.bytes());
                    value(key.value(), depth + 1);
                }
                one('e');
            } else {
                throw new IOException("Unsupported nREPL bencode value");
            }
        }

        private void container(int depth) throws IOException {
            if (depth >= MAX_DEPTH)
                throw new IOException("Bencode nesting exceeds limit");
        }

        private static byte[] utf8(String text) throws IOException {
            utf8Length(text);
            return text.getBytes(StandardCharsets.UTF_8);
        }

        private void text(byte[] bytes) throws IOException {
            decimal(bytes.length);
            one(':');
            many(bytes, 0, bytes.length);
        }

        private void decimal(long value) throws IOException {
            boolean negative = value < 0;
            long remaining = value > 0 ? -value : value;
            int start = digits.length;
            do {
                digits[--start] = (byte) ('0' - remaining % 10);
                remaining /= 10;
            } while (remaining != 0);
            if (negative)
                digits[--start] = '-';
            many(digits, start, digits.length - start);
        }

        private void one(int value) throws IOException {
            if (written == MAX_BYTES)
                throw new IOException("Bencode frame exceeds byte limit");
            output.write(value);
            ++written;
        }

        private void many(byte[] bytes, int offset, int length) throws IOException {
            if (length > MAX_BYTES - written)
                throw new IOException("Bencode frame exceeds byte limit");
            output.write(bytes, offset, length);
            written += length;
        }
    }
}
