# Add project specific ProGuard rules here.
# Keep app data classes / serialization models if accessed via reflection.
-keepattributes Signature
-keepattributes *Annotation*

# Keep Firebase Messaging Service and AppWidget components
-keep class com.quarry.congregationscheduler.TaskMessagingService { *; }
-keep class com.quarry.congregationscheduler.CompactScheduleWidget { *; }
-keep class com.quarry.congregationscheduler.WideScheduleWidget { *; }
-keep class com.quarry.congregationscheduler.ScheduleWidgetService { *; }

# Keep AndroidX Security Crypto / Tink rules safe
-dontwarn com.google.crypto.tink.**
-dontwarn org.conscrypt.**
-dontwarn org.openjsse.**
