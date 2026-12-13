package com.seedcracker.core;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.PushbackInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.GZIPInputStream;
import java.util.zip.InflaterInputStream;

/** 最小 NBT 解析器：只保留 MCA 结构扫描需要的类型，其余 payload 安全跳过/保留。 */
public final class NbtReader {
    private static final int MAX_ARRAY_LENGTH = 4 * 1024 * 1024;
    private static final int MAX_PRIMITIVE_ARRAY_LENGTH = 1 * 1024 * 1024;
    private static final int MAX_LIST_PRESIZE = 4096;

    public static final class Compound extends LinkedHashMap<String, Object> {
        public Compound() {
            super();
        }
    }

    private NbtReader() {}

    public static Map<String, Object> read(InputStream raw) throws IOException {
        InputStream wrapped = openWrapped(raw);
        DataInputStream in = new DataInputStream(wrapped);
        int rootType = in.readUnsignedByte();
        if (rootType != 10) throw new IOException("NBT 根节点不是 TAG_Compound，type=" + rootType);
        readName(in);
        return readCompound(in);
    }

    @SuppressWarnings("unchecked")
    public static Map<String, Object> child(Map<String, Object> parent, String... path) {
        Object current = parent;
        for (String part : path) {
            if (!(current instanceof Map<?, ?> map)) return null;
            current = map.get(part);
        }
        return current instanceof Map<?, ?> map ? (Map<String, Object>) map : null;
    }

    /** @deprecated scanner uses direct map access; kept for API compatibility. */
    @Deprecated
    public static List<?> list(Map<String, Object> parent, String key) {
        if (parent == null) return null;
        Object value = parent.get(key);
        return value instanceof List<?> list ? list : null;
    }

    public static String string(Map<String, Object> parent, String... keys) {
        if (parent == null) return null;
        for (String key : keys) {
            Object value = parent.get(key);
            if (value instanceof String text) return text;
        }
        return null;
    }

    public static Integer integer(Map<String, Object> parent, String... keys) {
        if (parent == null) return null;
        for (String key : keys) {
            Object value = parent.get(key);
            if (value instanceof Integer number) return number;
            if (value instanceof Long number) return Math.toIntExact(number);
        }
        return null;
    }

    private static InputStream openWrapped(InputStream raw) throws IOException {
        PushbackInputStream probe = new PushbackInputStream(raw, 2);
        byte[] head = new byte[2];
        int read = probe.read(head);
        if (read > 0) probe.unread(head, 0, read);
        if (read >= 2 && (head[0] & 0xFF) == 0x1F && (head[1] & 0xFF) == 0x8B) {
            return new GZIPInputStream(probe);
        }
        if (read >= 1 && (head[0] & 0x0F) == 8) {
            if (read >= 2 && ((head[0] & 0xFF) << 8 | (head[1] & 0xFF)) % 31 == 0) {
                return new InflaterInputStream(probe);
            }
        }
        return probe;
    }

    private static String readName(DataInputStream in) throws IOException {
        return in.readUTF();
    }

    private static Compound readCompound(DataInputStream in) throws IOException {
        Compound result = new Compound();
        while (true) {
            int type = in.readUnsignedByte();
            if (type == 0) return result;
            String name = readName(in);
            result.put(name, readPayload(in, type));
        }
    }

    private static Object readPayload(DataInputStream in, int type) throws IOException {
        return switch (type) {
            case 1 -> in.readByte();
            case 2 -> in.readShort();
            case 3 -> in.readInt();
            case 4 -> in.readLong();
            case 5 -> in.readFloat();
            case 6 -> in.readDouble();
            case 7 -> {
                int length = checkedLength(in.readInt(), "字节数组", MAX_ARRAY_LENGTH);
                byte[] bytes = new byte[length];
                in.readFully(bytes);
                yield bytes;
            }
            case 8 -> readName(in);
            case 9 -> readList(in);
            case 10 -> readCompound(in);
            case 11 -> {
                int length = checkedLength(in.readInt(), "int 数组", MAX_PRIMITIVE_ARRAY_LENGTH);
                int[] values = new int[length];
                for (int i = 0; i < length; i++) values[i] = in.readInt();
                yield values;
            }
            case 12 -> {
                int length = checkedLength(in.readInt(), "long 数组", MAX_PRIMITIVE_ARRAY_LENGTH);
                long[] values = new long[length];
                for (int i = 0; i < length; i++) values[i] = in.readLong();
                yield values;
            }
            default -> throw new IOException("未知 NBT 标签类型：" + type);
        };
    }

    private static List<Object> readList(DataInputStream in) throws IOException {
        int elementType = in.readUnsignedByte();
        int count = checkedLength(in.readInt(), "列表", MAX_ARRAY_LENGTH);
        if (elementType == 0 && count != 0) throw new IOException("TAG_End 列表长度非法：" + count);
        List<Object> result = new ArrayList<>(Math.min(count, MAX_LIST_PRESIZE));
        for (int i = 0; i < count; i++) result.add(readPayload(in, elementType));
        return result;
    }

    private static int checkedLength(int length, String what, int max) throws IOException {
        if (length < 0 || length > max) {
            throw new IOException(what + "长度非法：" + length);
        }
        return length;
    }
}
