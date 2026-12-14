package dev.linoid.protocol;

import android.app.PendingIntent;

oneway interface IWindowEvents {
    void changed(long id, String title, boolean mapped);
    void failed();
    void pending(long id, in PendingIntent open);
}
