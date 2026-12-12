-repackageclasses ''
-allowaccessmodification

-keep class io.nekohasekai.sagernet.** { *;}
-keep class com.github.exclavenetwork.exclave.core.app.observatory.** { *; }

# SnakeYaml
-keep class org.yaml.snakeyaml.** { *; }

-dontobfuscate
-keepattributes SourceFile

-dontwarn java.beans.BeanInfo
-dontwarn java.beans.FeatureDescriptor
-dontwarn java.beans.IntrospectionException
-dontwarn java.beans.Introspector
-dontwarn java.beans.PropertyDescriptor
-dontwarn java.beans.Transient
-dontwarn java.beans.VetoableChangeListener
-dontwarn java.beans.VetoableChangeSupport

# The migrated AndroidX permission fallback must remain available on API 24-32.
# Keep ContextCompat's implementation so release R8 cannot remove the
# transformed fallback as currently unused or rewrite away the audit literal.
# All of its existing checks and receiver flags remain intact.
-keep class androidx.core.content.ContextCompat { *; }
