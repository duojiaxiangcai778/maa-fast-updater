package com.jinjin.maafast;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

/** Shared pm syntax and result handling for the two silent install paths. */
final class PmInstall {
    private PmInstall() {}

    static String[] command(long bytes, Integer user) {
        if (bytes <= 0) throw new IllegalArgumentException("安装包不存在或为空");
        // With -S and no path, pm reads stdin. Some Android builds parse a bare '-' as an option.
        String size = Long.toString(bytes);
        if (user == null) return new String[]{"/system/bin/pm", "install", "-r", "-S", size};
        if (user < 0) throw new IllegalArgumentException("安卓用户无效");
        return new String[]{"/system/bin/pm", "install", "-r", "--user", user.toString(), "-S", size};
    }

    static String rootCommand(String path, long bytes) {
        String quoted = "'" + path.replace("'", "'\\''") + "'";
        return String.join(" ", command(bytes, null)) + " < " + quoted;
    }

    static String readOutput(Process p) throws IOException {
        StringBuilder text = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (text.length() < 4096) text.append(line, 0, Math.min(4096 - text.length(), line.length())).append('\n');
            }
        }
        return text.toString().trim();
    }

    // Keep the useful reason, not the Java stack trace or an internal shell marker.
    static String error(int exit, String output) {
        String reason = "";
        boolean success = false;
        for (String line : output.split("\n")) {
            line = line.trim();
            if (line.equals("Success")) { success = true; continue; }
            if (line.isEmpty() || line.startsWith("at ")) continue;
            if (line.startsWith("Failure") || line.startsWith("Error:") || line.contains("Exception:")) {
                reason = line;
                success = false;
                break;
            }
            if (reason.isEmpty()) reason = line;
        }
        if (exit == 0 && success) return null;
        if (reason.isEmpty()) return "系统安装未完成（返回码 " + exit + "）";
        return reason.length() > 300 ? reason.substring(0, 300) + "…" : reason;
    }
}
