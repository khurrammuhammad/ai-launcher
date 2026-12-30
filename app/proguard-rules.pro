# Only an annotation used while OpenTelemetry itself is built. The Claude library brings it along.
-dontwarn com.google.auto.value.AutoValue
# So that the report under Settings, Problems can be traced back to a line.
-keepattributes SourceFile,LineNumberTable
