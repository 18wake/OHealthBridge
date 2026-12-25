package dev.ohealth.bridge.miums;

import android.os.Bundle;

/**
 * 统一的 MiUMS 渲染与输出修饰接口。
 *
 * <p>合并原有的 {@link SeedlingOutputModifier} 与各通道重复挂载的
 * {@code ConverterWorker#convertFluidNew} Hook，由 {@link NavigationTransport}
 * 全局只挂一次并按 {@code serviceId} 分发；震动档位仅在 {@code transport}
 * 阶段由框架统一消费一次。</p>
 */
public interface UmsRenderHook extends SeedlingOutputModifier {
    /** 异步转换器（{@code convertFluidNew}）阶段修饰 {@code Bundle}。 */
    void onConvertBundle(Bundle data);

    /** 带 {@code cardId} 上下文的 {@code onNotificationFluid} 输出阶段修饰（无 ID 时为 {@code -1}）。 */
    void onWatchOutput(Bundle data, boolean isTransit, int cardId);

    /**
     * 当 {@code convertFluidNew} 阶段 {@code Bundle} 缺少 {@code KEY_SERVICE_ID}
     * 或包名映射无法直接定位时，由业务层补充判定归属。
     */
    boolean matchesBundle(Object bean, Bundle data);

    /** 默认空实现基类，减少无 Java 8 lambda 场景下的样板代码。 */
    abstract class Adapter implements UmsRenderHook {
        @Override
        public void onSeedlingTree(Object seedlingUiData, boolean isTransit) {
        }

        @Override
        public void onWatchOutput(Bundle data, boolean isTransit) {
        }

        @Override
        public void onWatchOutput(Bundle data, boolean isTransit, int cardId) {
            onWatchOutput(data, isTransit);
        }

        @Override
        public void onConvertBundle(Bundle data) {
        }

        @Override
        public boolean matchesBundle(Object bean, Bundle data) {
            return false;
        }
    }
}
