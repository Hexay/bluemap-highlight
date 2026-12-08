package bluemaphighlight.region;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.List;
import java.util.Map;

/** Test NBT encoder: Map → compound, List → list, Integer/Byte/Long/String, long[]/byte[]. */
final class NbtWriter {

    private NbtWriter() {
    }

    static byte[] root(Map<String, ?> compound) {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(bytes)) {
            out.writeByte(10);
            out.writeUTF("");
            compound(out, compound);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return bytes.toByteArray();
    }

    private static void compound(DataOutputStream out, Map<String, ?> map) throws IOException {
        for (Map.Entry<String, ?> e : map.entrySet()) {
            out.writeByte(type(e.getValue()));
            out.writeUTF(e.getKey());
            value(out, e.getValue());
        }
        out.writeByte(0);
    }

    private static int type(Object v) {
        if (v instanceof Byte) return 1;
        if (v instanceof Integer) return 3;
        if (v instanceof Long) return 4;
        if (v instanceof byte[]) return 7;
        if (v instanceof String) return 8;
        if (v instanceof List) return 9;
        if (v instanceof Map) return 10;
        if (v instanceof long[]) return 12;
        throw new IllegalArgumentException(String.valueOf(v));
    }

    @SuppressWarnings("unchecked")
    private static void value(DataOutputStream out, Object v) throws IOException {
        switch (v) {
            case Byte b -> out.writeByte(b);
            case Integer i -> out.writeInt(i);
            case Long l -> out.writeLong(l);
            case byte[] a -> {
                out.writeInt(a.length);
                out.write(a);
            }
            case String s -> out.writeUTF(s);
            case List<?> list -> {
                out.writeByte(list.isEmpty() ? 0 : type(list.get(0)));
                out.writeInt(list.size());
                for (Object o : list) value(out, o);
            }
            case Map<?, ?> m -> compound(out, (Map<String, ?>) m);
            case long[] a -> {
                out.writeInt(a.length);
                for (long l : a) out.writeLong(l);
            }
            default -> throw new IllegalArgumentException(String.valueOf(v));
        }
    }
}
