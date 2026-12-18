package com.oplus.content;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 自包含的 OplusFeatureConfigManager 桩。
 *
 * 真实实现会初始化 com.oplus.content.OplusFeatureCache，后者在静态块里构造
 *     new PropertyInvalidatedCache(int, String)
 * 而 ColorOS 魔改的 android.app.PropertyInvalidatedCache 才有这个构造，
 * 小米的 framework.jar 没有，于是抛：
 *     NoSuchMethodError: No direct method <init>(ILjava/lang/String;)V
 *     at com.oplus.content.OplusFeatureCache.<clinit>
 *     at com.oplus.content.OplusFeatureConfigManager.getInstance
 * 导致 :transport 进程反复崩溃重启。
 *
 * 本桩不引用 PropertyInvalidatedCache，只返回安全的默认值，
 * 让依赖它的 OPPO 组件（Seedling 插件等）能正常走完初始化。
 */
public class OplusFeatureConfigManager {

    private static final OplusFeatureConfigManager INSTANCE = new OplusFeatureConfigManager();

    private OplusFeatureConfigManager() {
    }

    public static OplusFeatureConfigManager getInstance() {
        return INSTANCE;
    }

    // ---- 特性查询：一律返回"不支持"，等价于非 OPPO 机型 ----

    public boolean hasFeature(String name) {
        return false;
    }

    public boolean hasFeature(String name, boolean defValue) {
        return defValue;
    }

    public boolean hasFeature(String name, String defValue) {
        return false;
    }

    public boolean hasFeatureCache(String name) {
        return false;
    }

    public List<String> getFeatureList() {
        return Collections.emptyList();
    }

    public List<String> getFeatureList(String prefix) {
        return Collections.emptyList();
    }

    public String[] getFeatureArray() {
        return new String[0];
    }

    // ---- 注册/更新：全部忽略 ----

    public void addFeature(String name) {
    }

    public void addFeatures(List<String> names) {
    }

    public void removeFeature(String name) {
    }

    public void updateFeature(String name, boolean enable) {
    }

    public void registerFeatureCallback(Object callback) {
    }

    public void unregisterFeatureCallback(Object callback) {
    }

    /** 供极少数调用方取原始数据用 */
    public List<String> getAllFeature() {
        return new ArrayList<>();
    }
}
