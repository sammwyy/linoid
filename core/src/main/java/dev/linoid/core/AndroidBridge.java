package dev.linoid.core;

import android.content.Context;
import android.os.BatteryManager;
import android.os.Build;

import java.util.LinkedHashMap;
import java.util.Map;

final class AndroidBridge {
    private final BatteryManager battery;

    AndroidBridge(Context context) {
        battery = context.getSystemService(BatteryManager.class);
    }

    Map<String, String> snapshot() {
        Map<String, String> values = new LinkedHashMap<>();
        values.put("LINOID_BRIDGE_VERSION", "1");
        values.put("LINOID_ANDROID_API", Integer.toString(Build.VERSION.SDK_INT));
        int percent = battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
        if (percent >= 0 && percent <= 100) {
            values.put("LINOID_BATTERY_PERCENT", Integer.toString(percent));
        }
        return values;
    }
}
