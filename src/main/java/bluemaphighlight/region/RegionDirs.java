package bluemaphighlight.region;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import org.bukkit.NamespacedKey;
import org.bukkit.World;

/** Where a Bukkit world keeps its {@code region/} folder, across the pre-26.1 and {@code dimensions/} layouts. */
public final class RegionDirs {

    private RegionDirs() {
    }

    /** @return the region folder, or {@code null} if none exists yet */
    public static Path find(World world) {
        Path folder = world.getWorldFolder().toPath();
        NamespacedKey key = world.getKey();
        Path legacy = switch (world.getEnvironment()) {
            case NETHER -> folder.resolve("DIM-1");
            case THE_END -> folder.resolve("DIM1");
            default -> folder;
        };
        for (Path candidate : List.of(folder.resolve("dimensions").resolve(key.getNamespace()).resolve(key.getKey()),
                legacy)) {
            if (Files.isDirectory(candidate.resolve("region"))) return candidate.resolve("region");
        }
        return onlyDimension(folder.resolve("dimensions"));
    }

    // a world folder holding exactly one dimension, whatever its key
    private static Path onlyDimension(Path dimensions) {
        if (!Files.isDirectory(dimensions)) return null;
        try (Stream<Path> namespaces = Files.list(dimensions)) {
            List<Path> regions = namespaces.filter(Files::isDirectory).flatMap(ns -> {
                try (Stream<Path> dims = Files.list(ns)) {
                    return dims.map(d -> d.resolve("region")).filter(Files::isDirectory).toList().stream();
                } catch (IOException e) {
                    return Stream.empty();
                }
            }).toList();
            return regions.size() == 1 ? regions.get(0) : null;
        } catch (IOException e) {
            return null;
        }
    }
}
