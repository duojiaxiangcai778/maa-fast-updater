package com.jinjin.maafast;

import java.util.Arrays;

/** Pure JVM regression checks. Never launches su or installs an APK. */
public final class AndroidInstallTest {
    private static int passed;

    private static void check(boolean ok, String label) {
        if (!ok) throw new AssertionError(label);
        System.out.println("PASS " + (++passed) + " " + label);
    }

    private static void reject(long bytes, Integer user, String label) {
        try {
            PmInstall.command(bytes, user);
            throw new AssertionError(label);
        } catch (IllegalArgumentException expected) {
            check(true, label);
        }
    }

    public static void main(String[] args) {
        long size = 305417482L;
        String file = "/data/user/0/com.jinjin.maafast/cache/verified-apks/"
                + "MaaEnd-android-arm64-v8a-v3.7.0.apk";
        check(PmInstall.rootCommand(file, size).equals(
                "/system/bin/pm install -r -S 305417482 < '" + file + "'"),
                "Root redirects the verified file without a standalone dash");
        check(PmInstall.rootCommand("/cache/a b'c.apk", 12).equals(
                "/system/bin/pm install -r -S 12 < '/cache/a b'\\''c.apk'"),
                "shell metacharacters stay inside the filename");
        check(Arrays.equals(PmInstall.command(size, 0), new String[]{
                "/system/bin/pm", "install", "-r", "--user", "0", "-S", "305417482"}),
                "Shizuku ends with the byte count and keeps the calling user");
        check(Arrays.equals(PmInstall.command(7, 10), new String[]{
                "/system/bin/pm", "install", "-r", "--user", "10", "-S", "7"}),
                "secondary profile is not replaced with owner");
        reject(0, null, "empty APK rejected");
        reject(-1, 0, "unknown length rejected");
        reject(10, -1, "invalid Android user rejected");
        check(PmInstall.error(0, "Success\r\n") == null, "successful install");
        check(PmInstall.error(0, "warning\nSuccess") == null, "non-fatal service notice");
        check(PmInstall.error(0, "") != null, "empty output is not success");
        check(PmInstall.error(0, "Not a Success") != null, "substring is not success");
        check(PmInstall.error(1, "Success") != null, "nonzero exit wins");
        String failure = "Failure [INSTALL_FAILED_UPDATE_INCOMPATIBLE: signature mismatch]";
        check(failure.equals(PmInstall.error(0, "Success\n" + failure)),
                "installer rejection is preserved");
        String rootCause = "java.lang.IllegalArgumentException: Unknown option -";
        String trace = "Exception occurred while executing 'install':\n" + rootCause
                + "\n  at com.android.server.pm.PackageManagerShellCommand.makeInstallParams"
                + "(PackageManagerShellCommand.java:3671)\n__RC=255";
        check(rootCause.equals(PmInstall.error(255, trace)), "report cause without stack or shell marker");
        check(PmInstall.error(1, "Error: failed to write; Unexpected EOF").contains("Unexpected EOF"),
                "truncated stdin remains an error");
        System.out.println("Android install checks passed: " + passed);
    }
}
