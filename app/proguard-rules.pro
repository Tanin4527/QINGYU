# 轻羽 Android · ProGuard 规则
# 当前 release 未开启混淆（isMinifyEnabled = false），后续接入 mihomo jar/aar 时在此保留 JNI 桥接类。

# kotlinx.serialization
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keepclassmembers class cc.tanin.qingyu.core.model.** {
    *** Companion;
    kotlinx.serialization.KSerializer serializer(...);
}
