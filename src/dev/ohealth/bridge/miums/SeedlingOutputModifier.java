package dev.ohealth.bridge.miums;

import android.os.Bundle;

/**
 * 业务模块挂接到 {@link NavigationTransport} 手表输出管道的扩展接口。
 *
 * <p>每个业务模块自行处理节点树（桌面指示窗 A/A1/B/B0、背景色、D1 图标）与最终 Bundle
 * （震动档位等），{@code miums} 只负责调度。</p>
 */
public interface SeedlingOutputModifier {
    default void onSeedlingTree(Object seedlingUiData, boolean isTransit) {
    }

    void onWatchOutput(Bundle data, boolean isTransit);
}
