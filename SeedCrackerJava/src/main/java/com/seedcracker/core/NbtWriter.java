package com.seedcracker.core;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.GZIPOutputStream;

/**
 * 最小 NBT 序列化器，与 {@link NbtReader} 往返对称：按 Java 运行时类型推断 NBT 标签类型，
 * 保留未知字段与所有数组类型。用于结构起点坐标的原地写回。
 *
 * <p>字符串用 {@link DataOutputStream#writeUTF} 编码，与 NbtReader 的 readUTF 对称。
 * 结构 ID 等字段均为 ASCII，与标准 NBT 的 UTF-8 表示一致。</p>
 */
public final class NbtWriter {
    private NbtWriter() {}

    /** 序列化一个根 Compound（写出 TAG_Compound + 空根名 + payload）。 */
    public static byte[] write(Map<String, Object> root) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(bytes);
        out.writeByte(10); // TAG_Compound
        out.writeUTF(""); // 根名
        writeCompound(out, root);
        out.flush();
        return bytes.toByteArray();
    }

    private static void writeCompound(DataOutputStream out, Map<String, Object> compound) throws IOException {
        for (Map.Entry<String, Object> entry : compound.entrySet()) {
            Object value = entry.getValue();
            int type = tagType(value);
            out.writeByte(type);
            out.writeUTF(entry.getKey());
            writePayload(out, type, value);
        }
        out.writeByte(0); // TAG_End
    }

    private static int tagType(Object value) throws IOException {
        if (value instanceof Byte) return 1;
        if (value instanceof Short) return 2;
        if (value instanceof Integer) return 3;
        if (value instanceof Long) return 4;
        if (value instanceof Float) return 5;
        if (value instanceof Double) return 6;
        if (value instanceof byte[]) return 7;
        if (value instanceof String) return 8;
        if (value instanceof List<?>) return 9;
        if (value instanceof Map<?, ?>) return 10;
        if (value instanceof int[]) return 11;
        if (value instanceof long[]) return 12;
        throw new IOException("无法序列化的 NBT 值类型：" + (value == null ? "null" : value.getClass().getName()));
    }

    @SuppressWarnings("unchecked")
    private static void writePayload(DataOutputStream out, int type, Object value) throws IOException {
        switch (type) {
            case 1 -> out.writeByte((Byte) value);
            case 2 -> out.writeShort((Short) value);
            case 3 -> out.writeInt((Integer) value);
            case 4 -> out.writeLong((Long) value);
            case 5 -> out.writeFloat((Float) value);
            case 6 -> out.writeDouble((Double) value);
            case 7 -> {
                byte[] bytes = (byte[]) value;
                out.writeInt(bytes.length);
                out.write(bytes);
            }
            case 8 -> out.writeUTF((String) value);
            case 9 -> {
                List<Object> list = (List<Object>) value;
                int elementType = list.isEmpty() ? 0 : tagType(list.get(0));
                out.writeByte(elementType);
                out.writeInt(list.size());
                for (Object item : list) writePayload(out, elementType, item);
            }
            case 10 -> writeCompound(out, (Map<String, Object>) value);
            case 11 -> {
                int[] values = (int[]) value;
                out.writeInt(values.length);
                for (int v : values) out.writeInt(v);
            }
            case 12 -> {
                long[] values = (long[]) value;
                out.writeInt(values.length);
                for (long v : values) out.writeLong(v);
            }
            default -> throw new IOException("未知 NBT 标签类型：" + type);
        }
    }

    /** 按 region 压缩类型压缩 NBT 字节：0/3=none, 1=gzip, 2=zlib。 */
    public static byte[] compress(byte[] nbt, int compression) throws IOException {
        switch (compression) {
            case 0, 3 -> { return nbt; }
            case 1 -> {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                try (GZIPOutputStream gzip = new GZIPOutputStream(out)) { gzip.write(nbt); }
                return out.toByteArray();
            }
            case 2 -> {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                try (DeflaterOutputStream deflate = new DeflaterOutputStream(out)) { deflate.write(nbt); }
                return out.toByteArray();
            }
            default -> throw new IOException("不支持的 region 压缩类型：" + compression);
        }
    }
}
