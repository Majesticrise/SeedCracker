package com.seedcracker.core;

import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.PushbackInputStream;
import java.util.zip.GZIPInputStream;
import java.util.zip.InflaterInputStream;

/** Minimal NBT reader that extracts only the level.dat fields this GUI needs. */
final class LevelDatReader {
    private static final int MAX_LENGTH = 4 * 1024 * 1024;

    record LevelInfo(String levelName, String mcVersion, Long worldSeed, String seedField) {}

    private LevelDatReader() {}

    static LevelInfo read(InputStream raw) throws IOException {
        InputStream wrapped = openWrapped(raw);
        DataInputStream in = new DataInputStream(wrapped);
        int rootType = in.readUnsignedByte();
        if (rootType != 10) throw new IOException("level.dat 根节点不是 TAG_Compound");
        readName(in); // root name, normally empty
        Context ctx = new Context();
        readCompound(in, "", ctx);
        Long seed = ctx.worldGenSeed != null ? ctx.worldGenSeed : ctx.randomSeed;
        String seedField = ctx.worldGenSeed != null ? "WorldGenSettings.seed" : (ctx.randomSeed != null ? "RandomSeed" : null);
        return new LevelInfo(ctx.levelName, ctx.mcVersion, seed, seedField);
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

    private static void readCompound(DataInputStream in, String path, Context ctx) throws IOException {
        while (true) {
            int type = in.readUnsignedByte();
            if (type == 0) return;
            String name = readName(in);
            String childPath = path.isEmpty() ? "/" + name : path + "/" + name;

            if (path.isEmpty() && "Data".equals(name) && type == 10) {
                readCompound(in, childPath, ctx);
                continue;
            }
            if ("/Data".equals(path) && "Version".equals(name) && type == 10) {
                readCompound(in, childPath, ctx);
                continue;
            }
            if ("/Data".equals(path) && "WorldGenSettings".equals(name) && type == 10) {
                readCompound(in, childPath, ctx);
                continue;
            }
            if ("/Data".equals(path) && "RandomSeed".equals(name) && type == 4) {
                ctx.randomSeed = in.readLong();
                continue;
            }
            if ("/Data/WorldGenSettings".equals(path) && "seed".equals(name) && type == 4) {
                ctx.worldGenSeed = in.readLong();
                continue;
            }
            if ("/Data".equals(path) && "LevelName".equals(name) && type == 8) {
                ctx.levelName = readString(in);
                continue;
            }
            if ("/Data/Version".equals(path) && "Name".equals(name) && type == 8) {
                ctx.mcVersion = readString(in);
                continue;
            }

            skipPayload(in, type);
        }
    }

    private static String readName(DataInputStream in) throws IOException {
        return readString(in);
    }

    private static String readString(DataInputStream in) throws IOException {
        return in.readUTF();
    }

    private static void skipPayload(DataInputStream in, int type) throws IOException {
        switch (type) {
            case 1 -> in.readByte();
            case 2 -> in.readShort();
            case 3 -> in.readInt();
            case 4 -> in.readLong();
            case 5 -> in.readFloat();
            case 6 -> in.readDouble();
            case 7 -> skipFully(in, checkedLength(in.readInt()));
            case 8 -> skipFully(in, in.readUnsignedShort());
            case 9 -> {
                int elementType = in.readUnsignedByte();
                int count = checkedLength(in.readInt());
                if (elementType == 0 && count != 0) throw new IOException("TAG_End 列表长度非法：" + count);
                for (int i = 0; i < count; i++) skipPayload(in, elementType);
            }
            case 10 -> {
                while (true) {
                    int childType = in.readUnsignedByte();
                    if (childType == 0) break;
                    skipFully(in, in.readUnsignedShort());
                    skipPayload(in, childType);
                }
            }
            case 11 -> skipFully(in, checkedLength(in.readInt()) * 4L);
            case 12 -> skipFully(in, checkedLength(in.readInt()) * 8L);
            default -> throw new IOException("未知 NBT 标签类型：" + type);
        }
    }

    private static int checkedLength(int length) throws IOException {
        if (length < 0 || length > MAX_LENGTH) throw new IOException("NBT 长度非法：" + length);
        return length;
    }

    private static void skipFully(DataInputStream in, long count) throws IOException {
        if (count < 0) throw new IOException("跳过长度非法：" + count);
        long remaining = count;
        byte[] buffer = new byte[8192];
        while (remaining > 0) {
            int chunk = (int) Math.min(buffer.length, remaining);
            int read = in.read(buffer, 0, chunk);
            if (read < 0) throw new EOFException();
            remaining -= read;
        }
    }

    private static final class Context {
        String levelName;
        String mcVersion;
        Long randomSeed;
        Long worldGenSeed;
    }
}
