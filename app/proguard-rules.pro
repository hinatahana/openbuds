# HaloControl R8 规则
# Compose 与 Kotlin 协程由默认规则 + 各自 AAR 的 consumer rules 覆盖，这里只兜底。

-dontwarn org.jetbrains.annotations.**

# 协议层有按字节解析的常量，整体保留，避免 R8 合并/重命名后行为漂移
-keep class dev.atri.openbuds.HaloProtocol { *; }

# Compose 运行时通过反射查找 @Composable 的默认参数，保留元数据
-keepattributes Signature,InnerClasses,EnclosingMethod
-keepattributes RuntimeVisibleAnnotations,RuntimeVisibleParameterAnnotations,AnnotationDefault

# 保留行号，崩溃栈才可读
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile
