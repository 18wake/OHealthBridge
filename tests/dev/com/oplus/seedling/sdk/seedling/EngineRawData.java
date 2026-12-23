package com.oplus.seedling.sdk.seedling;

/** JVM test double matching the host SDK raw resource constructor. */
public final class EngineRawData {
    public final String key;
    public final String type;
    public final byte[] data;

    public EngineRawData(String key, String type, byte[] data) {
        this.key = key;
        this.type = type;
        this.data = data;
    }
}
