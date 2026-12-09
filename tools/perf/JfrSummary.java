import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordedFrame;
import jdk.jfr.consumer.RecordingFile;

/**
 * java tools/perf/JfrSummary.java <recording.jfr> <phases.tsv> [package prefix]
 * phases.tsv: name, start epoch ms, end epoch ms per line. Per phase, prints the server thread's execution samples,
 * how many have a frame in the plugin's package, the leaf methods of those, and the plugin's own threads' samples.
 * At a 1 ms period a sample is about 1 ms of a thread running Java code.
 */
public class JfrSummary {
    record Phase(String name, long start, long end, Map<String, Integer> leaves, int[] counts) {}

    public static void main(String[] args) throws Exception {
        String prefix = args.length > 2 ? args[2] : "bluemaphighlight.";
        List<Phase> phases = new ArrayList<>();
        for (String line : Files.readAllLines(Path.of(args[1]))) {
            String[] f = line.split("\t");
            phases.add(new Phase(f[0], Long.parseLong(f[1]), Long.parseLong(f[2]), new HashMap<>(), new int[3]));
        }
        for (RecordedEvent e : RecordingFile.readAllEvents(Path.of(args[0]))) {
            if (!e.getEventType().getName().equals("jdk.ExecutionSample")) continue;
            var thread = e.getThread("sampledThread");
            String name = thread == null ? "" : thread.getJavaName();
            long t = e.getStartTime().toEpochMilli();
            for (Phase p : phases) {
                if (t < p.start || t >= p.end) continue;
                if (name.startsWith("BlueMapHighlight-")) p.counts[2]++;
                if (!"Server thread".equals(name)) continue;
                p.counts[0]++;
                List<RecordedFrame> frames = e.getStackTrace() == null ? List.of() : e.getStackTrace().getFrames();
                if (frames.stream().anyMatch(f -> f.getMethod().getType().getName().startsWith(prefix))) {
                    p.counts[1]++;
                    RecordedFrame leaf = frames.get(0);
                    p.leaves.merge(leaf.getMethod().getType().getName() + "." + leaf.getMethod().getName(), 1,
                            Integer::sum);
                }
            }
        }
        for (Phase p : phases) {
            System.out.printf("%-10s %5.1fs server-thread samples %6d, in plugin %5d (%.1f%%); plugin threads %6d%n",
                    p.name, (p.end - p.start) / 1000.0, p.counts[0], p.counts[1],
                    p.counts[0] == 0 ? 0 : 100.0 * p.counts[1] / p.counts[0], p.counts[2]);
            Map<String, Integer> top = new LinkedHashMap<>();
            p.leaves.entrySet().stream().sorted((a, b) -> b.getValue() - a.getValue()).limit(4)
                    .forEach(x -> top.put(x.getKey(), x.getValue()));
            top.forEach((k, v) -> System.out.printf("             %5d %s%n", v, k));
        }
    }
}
