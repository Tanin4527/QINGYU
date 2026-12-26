# 轻羽 Android · R8 / ProGuard 规则（release 已开启 isMinifyEnabled + isShrinkResources）
#
# 覆盖：
# 1. kotlinx.serialization 生成的 serializer / Companion（AppState 整份 JSON 持久化依赖它们）；
# 2. Manifest 注册的组件与 Application / ViewModel 入口；
# 3. 数据模型字段（DataStore 里已有 app_state_v1 JSON，字段名不能变）。

# ---------------------------------------------------------------- 通用属性
-keepattributes *Annotation*, InnerClasses, Signature, Exceptions, EnclosingMethod
-dontnote kotlinx.serialization.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**

# ---------------------------------------------------------------- kotlinx.serialization 官方规则
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# 本工程全部可序列化模型：保留 $$serializer 与 Companion.serializer()
-keep,includedescriptorclasses class cc.tanin.qingyu.core.model.**$$serializer { *; }
-keepclassmembers class cc.tanin.qingyu.core.model.** {
    *** Companion;
    kotlinx.serialization.KSerializer serializer(...);
}
-keepclasseswithmembers class cc.tanin.qingyu.core.model.** {
    kotlinx.serialization.KSerializer serializer(...);
}
# 数据模型按原名/原字段序列化（旧 JSON 反序列化与持久化兼容）
-keep class cc.tanin.qingyu.core.model.** { *; }

# ---------------------------------------------------------------- 应用内更新
# UpdateManager 的 GitHub Release JSON 模型（GithubRelease / GithubAsset）用 kotlinx.serialization 解析
-keep class cc.tanin.qingyu.core.net.** { *; }
# FileProvider 由 Manifest 注册（androidx.core 自带 consumer 规则，这里显式保留更稳妥）
-keep class androidx.core.content.FileProvider { *; }

# ---------------------------------------------------------------- 内核引擎（0.2.0 mihomo 真内核）
# CoreEngine / MihomoEngine / MihomoApiClient / MihomoRuntime：JNI 无关但保留整包，避免 R8 裁剪协程/OkHttp 回调内联后行为变化
-keep class cc.tanin.qingyu.core.engine.** { *; }
-dontwarn okhttp3.internal.platform.**

# ---------------------------------------------------------------- 远程诊断与控制（0.2.1）
# QingyuRemoteService / BootReceiver / RemoteCommandExecutor / RootDaemonInstaller / RemoteRuntime
-keep class cc.tanin.qingyu.core.remote.** { *; }

# ---------------------------------------------------------------- 应用入口组件
# MainActivity（launcher / qingyu:// 深链 / VPN 授权结果回调）
-keep class cc.tanin.qingyu.MainActivity { *; }
# QingyuApp（Manifest android:name=".QingyuApp"）
-keep class cc.tanin.qingyu.QingyuApp { *; }
# QingyuVpnService（BIND_VPN_SERVICE，系统绑定并启动前台通知）
-keep class cc.tanin.qingyu.core.vpn.** { *; }

# AndroidViewModel(Application) 构造器不能被 R8 裁掉
-keepclassmembers class * extends androidx.lifecycle.ViewModel {
    <init>(...);
}
-keep class cc.tanin.qingyu.ui.QingyuViewModel { *; }

# ---------------------------------------------------------------- 第三方库
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn javax.annotation.**

# 枚举 valueOf/values（RunMode 等被序列化读写）
-keepclassmembers enum * {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}
