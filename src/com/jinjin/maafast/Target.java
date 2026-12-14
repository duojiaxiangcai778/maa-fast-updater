package com.jinjin.maafast;

import android.os.Build;

/** 一个可更新的目标应用。 */
public class Target {

    public final String pkg;
    public final String label;
    public final String tagline;
    public final String repo;
    public final String kind;

    public Target(String pkg, String label, String tagline, String repo, String kind) {
        this.pkg = pkg;
        this.label = label;
        this.tagline = tagline;
        this.repo = repo;
        this.kind = kind;
    }

    public static Target[] all() {
        return new Target[]{
                new Target("com.aliothmoon.maameow", "MAA 明日方舟", "MaaMeow", "Aliothmoon/MAA-Meow", "meow"),
                new Target("com.aliothmoon.maafw.maaend", "MaaEnd 终末地", "MaaFwApp", "MaaEnd/MaaEnd", "end")
        };
    }

    public static boolean isArm64() {
        String[] abis = Build.SUPPORTED_ABIS;
        return abis == null || abis.length == 0 || abis[0].contains("arm64");
    }

    /** 从 release 资产里挑出本机架构的安装包。 */
    public boolean matchAsset(String name) {
        if (name == null) return false;
        String n = name.toLowerCase();
        if (!n.endsWith(".apk")) return false;
        boolean arm64 = isArm64();
        if ("meow".equals(kind)) {
            // MaaMeow-vX-arm64-v8a.apk / MaaMeow-vX-z-arm64-v8a-emu-compat.apk / -universal / -x64
            if (n.contains("-universal")) return false;
            if (n.contains("-emu-compat")) return false;
            return arm64 ? n.endsWith("-arm64-v8a.apk") : n.endsWith("-x64.apk");
        }
        // MaaEnd-android-arm64-v8a-vX.apk / MaaEnd-android-x86_64-vX.apk
        if (!n.startsWith("maaend-android-")) return false;
        return arm64 ? n.contains("arm64-v8a") : n.contains("x86_64");
    }

    public String archLabel() {
        return isArm64() ? "arm64-v8a" : "x86_64";
    }
}
