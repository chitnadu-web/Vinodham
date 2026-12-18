# QuickJS looks up this method by its JVM name and signature.
-keepclasseswithmembers,includedescriptorclasses class com.devxrohan.nuvora.javascript.QuickJsRuntime {
    native <methods>;
}
-keep class com.devxrohan.nuvora.javascript.JavaScriptHost {
    public byte[] dispatch(java.lang.String, byte[]);
}
