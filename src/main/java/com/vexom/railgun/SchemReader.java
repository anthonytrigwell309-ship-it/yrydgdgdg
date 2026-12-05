package com.vexom.railgun;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.GZIPInputStream;

/** Minimal reader for Sponge .schem files (WorldEdit format, v1-v3). No dependencies. */
final class SchemReader {

    record Schematic(int width, int height, int length, int offX, int offY, int offZ,
                     String[] palette, int[] blocks) {
        int index(int x, int y, int z) {
            return (y * length + z) * width + x;
        }
    }

    private SchemReader() {
    }

    static Schematic read(File f) throws IOException {
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(
                new GZIPInputStream(new FileInputStream(f))))) {
            if (in.readUnsignedByte() != 10) throw new IOException("Not an NBT file");
            in.readUTF();
            return build(readCompound(in));
        }
    }

    @SuppressWarnings("unchecked")
    private static Schematic build(Map<String, Object> root) throws IOException {
        Map<String, Object> s = root;
        if (root.get("Schematic") instanceof Map<?, ?> inner) s = (Map<String, Object>) inner;

        int w = num(s.get("Width")), h = num(s.get("Height")), l = num(s.get("Length"));
        int[] off = {0, 0, 0};
        if (s.get("Offset") instanceof int[] o && o.length == 3) off = o;

        Map<String, Object> pal;
        byte[] data;
        if (s.get("Blocks") instanceof Map<?, ?> b) {
            pal = (Map<String, Object>) b.get("Palette");
            data = (byte[]) b.get("Data");
        } else {
            pal = (Map<String, Object>) s.get("Palette");
            data = (byte[]) s.get("BlockData");
        }
        if (w <= 0 || h <= 0 || l <= 0 || pal == null || data == null) {
            throw new IOException("Unsupported file. Use the 'WorldEdit .schem' download, not .litematic.");
        }

        int max = 0;
        for (Object v : pal.values()) max = Math.max(max, num(v));
        String[] palette = new String[max + 1];
        for (Map.Entry<String, Object> e : pal.entrySet()) palette[num(e.getValue())] = e.getKey();

        int[] blocks = new int[w * h * l];
        int pos = 0;
        for (int i = 0; i < blocks.length; i++) {
            int val = 0, shift = 0, b;
            do {
                if (pos >= data.length) throw new IOException("Block data ended early");
                b = data[pos++];
                val |= (b & 0x7F) << shift;
                shift += 7;
            } while ((b & 0x80) != 0);
            blocks[i] = val;
        }
        return new Schematic(w, h, l, off[0], off[1], off[2], palette, blocks);
    }

    private static int num(Object o) throws IOException {
        if (o instanceof Number n) return n.intValue();
        throw new IOException("Missing or invalid number in schematic");
    }

    private static Map<String, Object> readCompound(DataInputStream in) throws IOException {
        Map<String, Object> m = new HashMap<>();
        while (true) {
            int t = in.readUnsignedByte();
            if (t == 0) return m;
            String name = in.readUTF();
            m.put(name, readPayload(in, t));
        }
    }

    private static Object readPayload(DataInputStream in, int t) throws IOException {
        switch (t) {
            case 1: return in.readByte();
            case 2: return in.readShort();
            case 3: return in.readInt();
            case 4: return in.readLong();
            case 5: return in.readFloat();
            case 6: return in.readDouble();
            case 7: {
                byte[] a = new byte[in.readInt()];
                in.readFully(a);
                return a;
            }
            case 8: return in.readUTF();
            case 9: {
                int et = in.readUnsignedByte();
                int n = in.readInt();
                List<Object> list = new ArrayList<>();
                for (int i = 0; i < n; i++) list.add(readPayload(in, et));
                return list;
            }
            case 10: return readCompound(in);
            case 11: {
                int[] a = new int[in.readInt()];
                for (int i = 0; i < a.length; i++) a[i] = in.readInt();
                return a;
            }
            case 12: {
                long[] a = new long[in.readInt()];
                for (int i = 0; i < a.length; i++) a[i] = in.readLong();
                return a;
            }
            default: throw new IOException("Unknown NBT tag " + t);
        }
    }
}
