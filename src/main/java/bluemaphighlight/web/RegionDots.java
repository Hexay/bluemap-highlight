package bluemaphighlight.web;

import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import de.bluecolored.bluemap.api.BlueMapMap;
import de.bluecolored.bluemap.api.markers.MarkerSet;
import de.bluecolored.bluemap.api.markers.POIMarker;

import bluemaphighlight.config.Layer;
import bluemaphighlight.model.RegionSummary;
import bluemaphighlight.model.WorldIndex;
import bluemaphighlight.store.WebStore;

/**
 * One BlueMap marker set per layer on each map of a world. Its toggle in the webapp's marker menu also shows and hides
 * the client's 3D outlines (highlight.js parents them to the set); its markers are one dot per region, visible beyond
 * the outline distance.
 */
public final class RegionDots {

    private final List<Layer> layers;
    private final double outlineDistance;

    public RegionDots(List<Layer> layers, double outlineDistance) {
        this.layers = layers;
        this.outlineDistance = outlineDistance;
    }

    /** Creates each layer's set and removes sets of layers no longer enabled (left over from before a reload). */
    public void createSets(Collection<BlueMapMap> maps) {
        Set<String> current = layers.stream().map(Layer::markerSetId).collect(Collectors.toSet());
        for (BlueMapMap map : maps) {
            List.copyOf(map.getMarkerSets().keySet()).stream()
                    .filter(id -> id.startsWith(Layer.MARKER_SET_PREFIX) && !current.contains(id))
                    .forEach(map.getMarkerSets()::remove);
            for (Layer layer : layers) {
                map.getMarkerSets().put(layer.markerSetId(), MarkerSet.builder()
                        .label(layer.name())
                        .toggleable(true)
                        .defaultHidden(!layer.defaultVisible())
                        .build());
            }
        }
    }

    public void update(Collection<BlueMapMap> maps, long regionKey, RegionSummary summary) {
        String id = "r." + WorldIndex.keyX(regionKey) + "." + WorldIndex.keyZ(regionKey);
        for (Layer layer : layers) {
            int count = summary.counts()[layer.index()];
            double[] c = summary.centroids()[layer.index()];
            POIMarker dot = count == 0 ? null : POIMarker.builder()
                    .label(layer.name() + ": " + count)
                    .position(c[0], c[1], c[2])
                    .icon(WebStore.dotUrl(layer), 8, 8)
                    .minDistance(outlineDistance)
                    .listed(false)
                    .build();
            for (BlueMapMap map : maps) {
                MarkerSet set = map.getMarkerSets().get(layer.markerSetId());
                if (set == null) continue;
                if (dot == null) set.remove(id);
                else set.put(id, dot);
            }
        }
    }
}
