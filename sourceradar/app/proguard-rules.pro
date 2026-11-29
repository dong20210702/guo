# ---- 混淆（与 Media Vault 同款 R8 全套）----
# 本工程没有 Class.forName / getDeclaredXxx 之类的反射调用；JSON 的 serializer
# 全部由 kotlinx.serialization 插件生成并在代码里显式引用（如 Envelope.serializer()）。
# 所以不 keep 自己的业务类 —— 恰恰相反，core 包里的端点拼接、解析逻辑最该混淆。
# 曾经有过一条 `-keep class io.sourceradar.core.** { *; }`，那是 R8 关闭时期的
# 遗留，留着等于什么都没混淆。

# 堆栈里不留源文件名与行号：崩溃日志还能定位到方法，但读不出文件结构
-renamesourcefileattribute SourceFile
-keepattributes SourceFile,LineNumberTable

# Compose / OkHttp / kotlinx.serialization 都依赖注解与泛型签名
-keepattributes Signature
-keepattributes *Annotation*
-keepattributes InnerClasses,EnclosingMethod

# ---- kotlinx.serialization ----
# DTO 本体不需要 keep：序列化器是编译期生成、由代码显式引用的。
# 但生成的 $$serializer 类及其 INSTANCE/构造方法偶尔会被 R8 当成未使用裁掉，
# 这里显式保住（只保成员，不保业务 DTO 的类名）。
-keepclassmembers class **$$serializer {
    *** INSTANCE;
    public <init>(...);
}
-dontwarn kotlinx.serialization.**

# ---- Room ----
# room-runtime 的 consumer rules 已含这一条，写在这里是为了换依赖版本时不漏。
-keep class * extends androidx.room.RoomDatabase
-dontwarn androidx.room.paging.**

# ---- 三方库：JVM 平台用反射挑实现，缺类不该让构建失败 ----
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
