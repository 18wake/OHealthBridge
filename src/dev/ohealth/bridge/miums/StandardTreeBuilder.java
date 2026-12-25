package dev.ohealth.bridge.miums;

import org.json.JSONObject;

/**
 * 可注册的标准模板节点树构建器接口。
 *
 * <p>用于切断 {@code miums} 包对 {@code fluid} 包内部实现类的反向硬编码依赖。</p>
 */
public interface StandardTreeBuilder {
    boolean matches(JSONObject root);

    boolean attach(Object seedlingUiData, JSONObject ui);
}
