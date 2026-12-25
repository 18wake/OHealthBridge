package dev.ohealth.bridge.miums;

/** 业务的静态元数据和逐帧策略。实现无状态，模块与健康进程使用同一份定义。 */
interface UmsBusiness {
    /** A terminal frame keeps its short TTL; reconciliation must never renew it. */
    static boolean canRenew(boolean renew, boolean terminal) {
        return renew && !terminal;
    }

    String serviceId();
    String instancePrefix();
    String domain();
    String action();
    boolean acceptsCardType(int type);
    String defaultVariant();
    Frame accept(String uiData);
    Upk upk(String variant);

    /** 只有明确声明多个卡位的业务才允许并行实例。 */
    default int instanceCount() { return 1; }

    /** 每帧仍由 accept 决定实际时限，此值是持久化恢复和本地降级时的业务上限。 */
    default long maxTtlMs() { return 120000L; }

    /** 当 {@code :ums} 重启丢失内存 {@code hostToken} 时，需要定向通知补推状态的源应用包名。 */
    default String syncPackage() { return ""; }

    final class Frame {
        final long ttlMs;
        final String variant;
        final boolean terminal;

        Frame(long ttlMs, String variant) {
            this(ttlMs, variant, false);
        }

        Frame(long ttlMs, String variant, boolean terminal) {
            this.ttlMs = ttlMs;
            this.variant = variant;
            this.terminal = terminal;
        }
    }

    final class Upk {
        final long version;
        final String asset;
        final String file;
        final boolean lite;

        Upk(long version, String file) {
            this(version, file, false);
        }

        Upk(long version, String file, boolean lite) {
            this.version = version;
            this.file = file;
            this.lite = lite;
            this.asset = "miums/upk/" + file;
        }
    }
}
