# These names are used by exported JNI symbols and by upstream RegisterNatives.
-keep,includedescriptorclasses class com.emmaneyboy.nzdnstt.vpn.NativeCore {
    native <methods>;
}
-keep,includedescriptorclasses class hev.htproxy.TProxyService {
    native <methods>;
}

# Configuration records store enum names, including the balancing and SSH modes.
-keepclassmembers enum com.emmaneyboy.nzdnstt.model.** {
    public static final ** *;
}
