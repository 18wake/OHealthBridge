package com.oplus.seedling.sdk.seedling;

import java.util.List;
import java.util.Map;

/** JVM test double matching the host SDK node constructor used by reflection. */
public final class EngineTreeNodeData {
    public final String type;
    public final String level;
    public final Map<String, Object> props;
    public final List<EngineTreeNodeData> children;

    public EngineTreeNodeData(String type, String level, Map<String, Object> props,
                              List<EngineTreeNodeData> children) {
        this.type = type;
        this.level = level;
        this.props = props;
        this.children = children;
    }
}
