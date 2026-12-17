package com.gachi.gacha.server.common.infra.elastic;

public record SearchTarget(
        String index,
        String tieBreakerField,
        String statsPrefix
) {

    public String exactStats() {
        return statsPrefix + "_exact";
    }

    public String expandedStats() {
        return statsPrefix + "_expanded";
    }
}
