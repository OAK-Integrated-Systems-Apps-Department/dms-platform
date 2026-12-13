package com.oak.dms.gateway;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** The watched-folder sources the DMS reported in the last heartbeat, by label. */
public class SourceRegistry {
    private volatile Map<String, DmsClient.Source> byLabel = Map.of();

    public void update(List<DmsClient.Source> sources) {
        Map<String, DmsClient.Source> m = new HashMap<>();
        for (DmsClient.Source s : sources) {
            m.put(s.label(), s);
        }
        byLabel = Map.copyOf(m);
    }

    public Optional<DmsClient.Source> find(String label) {
        return Optional.ofNullable(byLabel.get(label));
    }

    /** Registered and switched on. */
    public Optional<DmsClient.Source> usable(String label) {
        return find(label).filter(DmsClient.Source::enabled).filter(s -> s.sourceId() != null);
    }
}
