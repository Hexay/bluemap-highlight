package bluemaphighlight.region;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.zip.GZIPInputStream;
import java.util.zip.InflaterInputStream;

/** Reads chunk payloads out of an Anvil {@code r.X.Z.mca} file (and its {@code c.X.Z.mcc} oversized chunks). */
public final class RegionFile implements AutoCloseable {

    private static final int SECTOR = 4096;
    private static final int GZIP = 1, ZLIB = 2, NONE = 3, LZ4 = 4, EXTERNAL_FLAG = 0x80;

    private final Path path;
    private final FileChannel channel;
    private final int[] offsets = new int[1024];
    public final int regionX, regionZ;

    public RegionFile(Path path, int regionX, int regionZ) throws IOException {
        this.path = path;
        this.regionX = regionX;
        this.regionZ = regionZ;
        this.channel = FileChannel.open(path, StandardOpenOption.READ);
        ByteBuffer header = ByteBuffer.allocate(SECTOR);
        if (channel.size() >= SECTOR) {
            readFully(header, 0);
            header.flip();
            header.asIntBuffer().get(offsets);
        }
    }

    /**
     * @param index {@code (localZ << 5) | localX}
     * @return the decompressed chunk NBT stream, or {@code null} if the chunk was never saved
     */
    public DataInputStream openChunk(int index) throws IOException {
        int entry = offsets[index];
        int sector = entry >>> 8, sectors = entry & 0xFF;
        if (sector < 2 || sectors == 0) return null;
        ByteBuffer head = ByteBuffer.allocate(5);
        readFully(head, (long) sector * SECTOR);
        head.flip();
        int length = head.getInt();
        int compression = head.get() & 0xFF;
        if (length <= 1 || length > sectors * SECTOR) throw new IOException("chunk " + index + ": bad length " + length);

        InputStream raw;
        if ((compression & EXTERNAL_FLAG) != 0) {
            int x = regionX * 32 + (index & 31), z = regionZ * 32 + (index >> 5);
            raw = Files.newInputStream(path.resolveSibling("c." + x + "." + z + ".mcc"));
            compression &= ~EXTERNAL_FLAG;
        } else {
            ByteBuffer body = ByteBuffer.allocate(length - 1);
            readFully(body, (long) sector * SECTOR + 5);
            raw = new ByteArrayInputStream(body.array());
        }
        return new DataInputStream(decompress(raw, compression));
    }

    private static InputStream decompress(InputStream raw, int compression) throws IOException {
        return switch (compression) {
            case GZIP -> new GZIPInputStream(raw, 8192);
            case ZLIB -> new InflaterInputStream(raw);
            case NONE -> raw;
            case LZ4 -> Lz4.open(raw);
            default -> throw new IOException("unsupported chunk compression " + compression);
        };
    }

    private void readFully(ByteBuffer buffer, long position) throws IOException {
        while (buffer.hasRemaining()) {
            if (channel.read(buffer, position + buffer.position()) < 0) throw new IOException("truncated " + path);
        }
    }

    @Override
    public void close() throws IOException {
        channel.close();
    }

    /** Isolated so a server without lz4-java only fails on LZ4 chunks. */
    private static final class Lz4 {
        static InputStream open(InputStream raw) {
            return new net.jpountz.lz4.LZ4BlockInputStream(raw);
        }
    }
}
