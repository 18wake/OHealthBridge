package com.oplus.wrapper.os;

/** 小米缺少 ColorOS 的追踪包装层，兼容实现不记录厂商追踪事件。 */
public final class Trace {
    public static final long TRACE_TAG_VIEW = 0x4000L;
    private Trace() {
    }

    public static void traceBegin(long tag, String name) {
    }

    public static void traceEnd(long tag) {
    }

    public static void asyncTraceBegin(long tag, String name, int cookie) {
    }

    public static void asyncTraceEnd(long tag, String name, int cookie) {
    }
}
