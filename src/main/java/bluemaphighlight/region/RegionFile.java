package bluemaphighlight.region;

import java.io.ByteArrayInputStream;
import java.io.DataInput;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;
import java.util.zip.DataFormatException;
import java.util.zip.GZIPInputStream;
import java.util.zip.Inflater;

/**
 * Reads chunk payloads out of an Anvil {@code r.X.Z.mca} file (and its {@code c.X.Z.mcc} oversized chunks). Each
 * chunk is decompressed whole into a buffer reused across chunks, so one instance serves one thread.
 */
public final class RegionFile implements AutoCloseable {

    private static final int SECTOR = 4096;
    private static final int GZIP = 1, ZLIB = 2, NONE = 3, LZ4 = 4, EXTERNAL_FLAG = 0x80;

    private final Path path;
    private final FileChannel channel;
    private final int[] offsets = new int[1024];
    private final int[] timestamps = new int[1024];
    private final Inflater inflater = new Inflater();
    private byte[] buffer = new byte[256 * 1024];
    public final int regionX, regionZ;

    public RegionFile(Path path, int regionX, int regionZ) throws IOException {
        this.path = path;
        this.regionX = regionX;
        this.regionZ = regionZ;
        this.channel = FileChannel.open(path, StandardOpenOption.READ);
        if (channel.size() >= 2 * SECTOR) {
            ByteBuffer header = ByteBuffer.allocate(2 * SECTOR);
            readFully(header, 0);
            header.flip();
            header.asIntBuffer().get(offsets).get(timestamps);
        }
    }

    /** Last save of each chunk slot (epoch seconds, 0 if never), as the server wrote them into the header. */
    public int[] timestamps() {
        return timestamps.clone();
    }

    /**
     * @param index {@code (localZ << 5) | localX}
     * @return the decompressed chunk NBT, valid until the next call, or {@code null} if the chunk was never saved
     */
    public DataInput openChunk(int index) throws IOException {
        int entry = offsets[index];
        int sector = entry >>> 8, sectors = entry & 0xFF;
        if (sector < 2 || sectors == 0) return null;
        ByteBuffer head = ByteBuffer.allocate(5);
        readFully(head, (long) sector * SECTOR);
        head.flip();
        int length = head.getInt();
        int compression = head.get() & 0xFF;
        if (length <= 1 || length > sectors * SECTOR) throw new IOException("chunk " + index + ": bad length " + length);

        byte[] raw;
        if ((compression & EXTERNAL_FLAG) != 0) {
            int x = regionX * 32 + (index & 31), z = regionZ * 32 + (index >> 5);
            raw = Files.readAllBytes(path.resolveSibling("c." + x + "." + z + ".mcc"));
            compression &= ~EXTERNAL_FLAG;
        } else {
            ByteBuffer body = ByteBuffer.allocate(length - 1);
            readFully(body, (long) sector * SECTOR + 5);
            raw = body.array();
        }
        return switch (compression) {
            case ZLIB -> inflate(raw);
            case NONE -> new Bytes(raw, raw.length);
            case GZIP -> readAll(new GZIPInputStream(new ByteArrayInputStream(raw)));
            case LZ4 -> readAll(Lz4.open(new ByteArrayInputStream(raw)));
            default -> throw new IOException("unsupported chunk compression " + compression);
        };
    }

    private Bytes inflate(byte[] raw) throws IOException {
        inflater.reset();
        inflater.setInput(raw);
        int n = 0;
        try {
            while (!inflater.finished()) {
                if (n == buffer.length) buffer = Arrays.copyOf(buffer, buffer.length * 2);
                int got = inflater.inflate(buffer, n, buffer.length - n);
                if (got == 0 && (inflater.needsInput() || inflater.needsDictionary())) {
                    throw new IOException("truncated zlib stream");
                }
                n += got;
            }
        } catch (DataFormatException e) {
            throw new IOException(e);
        }
        return new Bytes(buffer, n);
    }

    private static Bytes readAll(InputStream in) throws IOException {
        try (in) {
            byte[] all = in.readAllBytes();
            return new Bytes(all, all.length);
        }
    }

    private void readFully(ByteBuffer buffer, long position) throws IOException {
        while (buffer.hasRemaining()) {
            if (channel.read(buffer, position + buffer.position()) < 0) throw new IOException("truncated " + path);
        }
    }

    @Override
    public void close() throws IOException {
        inflater.end();
        channel.close();
    }

    /** Isolated so a server without lz4-java only fails on LZ4 chunks. */
    private static final class Lz4 {
        static InputStream open(InputStream raw) {
            return new net.jpountz.lz4.LZ4BlockInputStream(raw);
        }
    }
}
