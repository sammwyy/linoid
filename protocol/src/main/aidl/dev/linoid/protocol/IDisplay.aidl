package dev.linoid.protocol;

import android.os.ParcelFileDescriptor;
import dev.linoid.protocol.IWindowEvents;

interface IDisplay {
    const int VERSION = 2;
    boolean start(int version, in ParcelFileDescriptor listener, IWindowEvents events);
    oneway void stop(IWindowEvents events);
    oneway void visible(IWindowEvents events, boolean visible);
    oneway void show(IWindowEvents events, long id);
}
