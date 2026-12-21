package com.oplus.os;

/**
 * 兼容占位：真实 OplusPropertyList 是 OPPO 魔改的 framework 类。
 * OplusBuild 桩不依赖它；若其他 OPPO 代码引用，提供常量避免崩溃。
 */
public class OplusPropertyList {
    public static final String UNKNOWN = "unknown";
    public static final String PROPERTY_OPLUS_VENDOR_MARKET_NAME = "ro.vendor.oplus.market.name";
    public static final String BUILD_VERSION_OPLUSROM_CONFIDENTIAL = "ro.build.version.oplusrom.confidential";
    public static final String VERSION_CONFIDENTIAL = "ro.build.version.confidential";
    public static final String VERSION_SOFTWARECONFIDENTIAL = "ro.build.version.softwareconfidential";
    public static final String VERSION_UPGRADE_DECRYPT_CONFIG = "ro.build.version.upgrade.decrypt";
}
