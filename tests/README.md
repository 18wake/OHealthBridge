# 桌面 JVM 回归测试

在仓库根目录用 PowerShell 执行以下命令。

```powershell
python tests/run_jvm_tests.py
```

需要 Python 3.9+、JDK 17（`java`、`javac` 在 PATH 中）、Android SDK platform-34 和 build-tools 36.0.0。脚本读取 `ANDROID_HOME`，未设置时沿用 `../analysis/tools/android-sdk`。Kotlin 1.9.23 从用户目录下的 `.gradle/wrapper/dists` 查找，也可以通过 `KOTLIN_LIB` 指定 Gradle 8.9 的 `lib` 目录。

脚本优先使用 `build/music-deps` 中已有的四个原始归档和用户 Gradle 缓存中的 `org.json`。缺少的归档从 Maven Central 下载到系统临时目录。所有归档先校验 SHA-256，AAR 只取 `classes.jar`。退出时自动清理临时目录，保留已有缓存和 `build/`。无需签名、手机或 APK 构建。

## 编译和运行

1. 编译 `apistub/`、生成并编译相机 AIDL 接口，再用 `K2JVMCompiler -jvm-target 11` 编译相机 Kotlin。
2. `src/` 使用 `javac -encoding UTF-8 -source 8 -target 8 -bootclasspath android.jar`。类路径依次为 API 桩、相机和模块输出目录、Kotlin stdlib、DexKit、FlatBuffers、libxposed service、libxposed interface。
3. 编译 `tests/dev`，按文件名逐个运行 `*Test.java` 的 `main`。运行类路径依次为测试输出、上一步的模块类路径、`json-20180813.jar`、`android.jar`。真实的 JSON 实现必须排在 Android 桩之前。脚本会在编译或断言失败时以非零状态退出。

## 依赖校验

| 归档 | SHA-256 |
| --- | --- |
| DexKit 2.3.1 AAR | `da4448017a2a66dd299da2a300db05987e253aa6e865ad7a7879a7a48906b373` |
| FlatBuffers Java 23.5.26 | `8d10cac2ea9878896077ba437d76fdb1b9a07f55a863c560bb8a024b04103f8b` |
| libxposed service 102.0.0 AAR | `a665e4af4638924047f5d5cb610553e15bc2c0ea2ce64a27afb6dee257ff014c` |
| libxposed interface 102.0.0 AAR | `4e0b76d6050be1d3dc0d35525180ad7d9b60a47fd8d8fe1d18c2bdc840be9ddb` |
| org.json 20180813（仅桌面测试） | `518080049ba83181914419d11a25d9bc9833a2d729b6a6e7469fa52851356da8` |
