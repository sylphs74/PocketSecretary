# OkHttp
-dontwarn okhttp3.internal.platform.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
-dontwarn org.jspecify.annotations.**
-dontwarn javax.naming.**

# Gmail の IMAP（JavaMail for Android）：プロバイダーとデータハンドラーを名前で読み込む
-keep class javax.mail.** { *; }
-keep class com.sun.mail.** { *; }
-keep class javax.activation.** { *; }
-keep class myjava.awt.datatransfer.** { *; }
-dontwarn java.awt.**
-dontwarn javax.security.sasl.**
-dontwarn javax.naming.**
-dontwarn com.sun.mail.**
-dontwarn javax.activation.**

# 端末内 LLM（LiteRT-LM）：ネイティブ側から名前で呼ばれるクラス・メソッドを残す
-keep class com.google.ai.edge.litertlm.** { *; }
-dontwarn com.google.ai.edge.litertlm.**

# 3D モデルの描画（Filament）：ネイティブ側から名前で呼ばれるクラスを残す
-keep class com.google.android.filament.** { *; }
-dontwarn com.google.android.filament.**
