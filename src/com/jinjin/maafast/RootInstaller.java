package com.jinjin.maafast;

import java.io.BufferedReader;
import java.io.InputStreamReader;

/** Root 静默安装，直接从已校验的私有缓存向 pm 提供标准输入。 */
public class RootInstaller {

    private static final String[] SU_PATHS = {
            "su", "/system/bin/su", "/system/xbin/su", "/debug_ramdisk/su", "/sbin/su"
    };

    private static Boolean rootCache = null;
    private static String lastDiag = "";

    public static synchronized boolean available() {
        if (rootCache != null) return rootCache;
        StringBuilder diag = new StringBuilder();
        for (String su : SU_PATHS) {
            String out = exec(su, "id");
            if (out == null) {
                diag.append(su).append(":不可执行 ");
                continue;
            }
            if (out.contains("uid=0")) {
                rootCache = true;
                lastDiag = su + " -> uid=0";
                return true;
            }
            diag.append(su).append(':').append(firstLine(out)).append(' ');
        }
        rootCache = false;
        lastDiag = diag.toString();
        return false;
    }

    /** 供资源更新等其它 root 操作复用（成功返回输出，失败返回 null） */
    public static String execRoot(String cmd) {
        return exec(resolveSu(), cmd);
    }

    public static String diagnostics() {
        return lastDiag;
    }

    public static void resetCache() {
        rootCache = null;
        lastDiag = "";
    }

    /** 成功返回 null，失败返回错误说明。 */
    public static String install(String apkPath) {
        java.io.File apk = new java.io.File(apkPath);
        long bytes = apk.length();
        if (!apk.isFile() || bytes <= 0) return "安装包不存在或为空";
        try {
            Process p = new ProcessBuilder(resolveSu(), "-c", PmInstall.rootCommand(apkPath, bytes))
                    .redirectErrorStream(true).start();
            try {
                String output = PmInstall.readOutput(p);
                return PmInstall.error(p.waitFor(), output);
            } finally { p.destroy(); }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return "Root 安装已中断";
        } catch (java.io.IOException e) {
            return "无法执行 Root 安装：" + e.getMessage();
        }
    }

    private static String resolveSu() {
        for (String su : SU_PATHS) {
            String out = exec(su, "id");
            if (out != null && out.contains("uid=0")) return su;
        }
        return "su";
    }

    private static String firstLine(String s) {
        if (s == null) return "无输出";
        String t = s.trim();
        int nl = t.indexOf('\n');
        if (nl > 0) t = t.substring(0, nl);
        return t.isEmpty() ? "无输出" : t.trim();
    }

    private static String exec(String su, String cmd) {
        try {
            Process p = new ProcessBuilder(su, "-c", cmd).redirectErrorStream(true).start();
            StringBuilder sb = new StringBuilder();
            BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream()));
            String line;
            while ((line = r.readLine()) != null) sb.append(line).append('\n');
            r.close();
            p.waitFor();
            return sb.toString();
        } catch (Exception e) {
            return null;
        }
    }
}
