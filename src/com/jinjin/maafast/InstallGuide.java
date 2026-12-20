package com.jinjin.maafast;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.content.Context;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityManager;
import android.widget.Toast;

/** User-enabled spoken/visual hints only. Never reads nodes, performs gestures or confirms installation. */
public final class InstallGuide extends AccessibilityService {
    private static volatile long until;
    static void arm() { until=android.os.SystemClock.elapsedRealtime()+120000L; }
    static boolean enabled(Context context) {
        AccessibilityManager a=(AccessibilityManager)context.getSystemService(Context.ACCESSIBILITY_SERVICE);
        if(a==null)return false;
        for(AccessibilityServiceInfo x:a.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK))
            if(x.getResolveInfo()!=null && x.getResolveInfo().serviceInfo!=null &&
               InstallGuide.class.getName().equals(x.getResolveInfo().serviceInfo.name)) return true;
        return false;
    }
    @Override public void onAccessibilityEvent(AccessibilityEvent e) {
        if(e==null || e.getEventType()!=AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED ||
           android.os.SystemClock.elapsedRealtime()>until || until==0) return;
        until=0;
        Toast.makeText(this,"请核对应用名称和版本，再手动确认安装。完成后返回 MAA 秒更。",Toast.LENGTH_LONG).show();
    }
    @Override public void onInterrupt() { until=0; }
}
