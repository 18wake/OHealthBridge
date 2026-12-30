package dev.ohealth.bridge.feed;

import java.util.List;
import java.util.Map;

/**
 * Consumer callback interface receiving normalized MiUMS Feed Protocol v1 events.
 */
public interface LiveCardSink {
    void onEnvelopeUpsert(FeedEnvelope envelope, Map<String, byte[]> resolvedAssets);

    void onEnvelopeRemove(FeedEnvelope envelope);

    void onSnapshotSync(List<FeedEnvelope> activeSessions, Map<String, Map<String, byte[]>> resolvedAssets);

    void onClearAll();

    void onProviderStateChanged(boolean connected, String detail);
}
