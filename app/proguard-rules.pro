# Firestore maps documents onto these classes reflectively (toObject /
# CustomClassMapper): keep their no-arg constructors, fields and accessors
# under their original names, or every listener deserializes to defaults.
-keep class com.outcoached.app.data.model.** { *; }
-keepattributes Signature,*Annotation*,InnerClasses,EnclosingMethod

# Crashlytics: keep file/line info so deobfuscated stack traces stay useful.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile
