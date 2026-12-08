package bluemaphighlight.region;

import java.io.DataInput;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Minimal NBT reader that only materializes named tags in {@code keep} (at any depth) and skips the rest without
 * allocating, so light and biome arrays never get copied. Compounds become {@code Map<String, Object>}, lists
 * {@code List<Object>}, numbers their boxed type, arrays {@code byte[]/int[]/long[]}.
 */
public final class Nbt {

    private static final int END = 0, BYTE = 1, SHORT = 2, INT = 3, LONG = 4, FLOAT = 5, DOUBLE = 6, BYTE_ARRAY = 7,
            STRING = 8, LIST = 9, COMPOUND = 10, INT_ARRAY = 11, LONG_ARRAY = 12;

    private final DataInput in;
    private final Set<String> keep;

    private Nbt(DataInput in, Set<String> keep) {
        this.in = in;
        this.keep = keep;
    }

    /** Reads the unnamed-or-named root compound. */
    public static Map<String, Object> readRoot(DataInput in, Set<String> keep) throws IOException {
        int type = in.readByte();
        if (type != COMPOUND) throw new IOException("root tag is not a compound: " + type);
        in.skipBytes(in.readUnsignedShort());
        return new Nbt(in, keep).compound();
    }

    private Map<String, Object> compound() throws IOException {
        Map<String, Object> map = new HashMap<>();
        for (int type = in.readByte(); type != END; type = in.readByte()) {
            String name = in.readUTF();
            if (keep.contains(name)) map.put(name, value(type));
            else skip(type);
        }
        return map;
    }

    private Object value(int type) throws IOException {
        return switch (type) {
            case BYTE -> in.readByte();
            case SHORT -> in.readShort();
            case INT -> in.readInt();
            case LONG -> in.readLong();
            case FLOAT -> in.readFloat();
            case DOUBLE -> in.readDouble();
            case BYTE_ARRAY -> {
                byte[] a = new byte[length()];
                in.readFully(a);
                yield a;
            }
            case STRING -> in.readUTF();
            case LIST -> {
                int elementType = in.readByte();
                int n = length();
                List<Object> list = new ArrayList<>(n);
                for (int i = 0; i < n; i++) list.add(value(elementType));
                yield list;
            }
            case COMPOUND -> compound();
            case INT_ARRAY -> {
                int[] a = new int[length()];
                for (int i = 0; i < a.length; i++) a[i] = in.readInt();
                yield a;
            }
            case LONG_ARRAY -> {
                long[] a = new long[length()];
                for (int i = 0; i < a.length; i++) a[i] = in.readLong();
                yield a;
            }
            default -> throw new IOException("unknown tag type " + type);
        };
    }

    private void skip(int type) throws IOException {
        switch (type) {
            case BYTE -> in.skipBytes(1);
            case SHORT -> in.skipBytes(2);
            case INT, FLOAT -> in.skipBytes(4);
            case LONG, DOUBLE -> in.skipBytes(8);
            case BYTE_ARRAY -> skipFully(length());
            case STRING -> skipFully(in.readUnsignedShort());
            case LIST -> {
                int elementType = in.readByte();
                int n = length();
                for (int i = 0; i < n; i++) skip(elementType);
            }
            case COMPOUND -> {
                for (int t = in.readByte(); t != END; t = in.readByte()) {
                    skipFully(in.readUnsignedShort());
                    skip(t);
                }
            }
            case INT_ARRAY -> skipFully(length() * 4L);
            case LONG_ARRAY -> skipFully(length() * 8L);
            default -> throw new IOException("unknown tag type " + type);
        }
    }

    private int length() throws IOException {
        int n = in.readInt();
        if (n < 0) throw new IOException("negative length " + n);
        return n;
    }

    // DataInput.skipBytes may skip less than asked on a stream
    private void skipFully(long n) throws IOException {
        while (n > 0) {
            int step = (int) Math.min(n, Integer.MAX_VALUE);
            int skipped = in.skipBytes(step);
            if (skipped <= 0) {
                in.readByte();
                skipped = 1;
            }
            n -= skipped;
        }
    }
}
