package com.personal.vibratuner.ipc;

import com.personal.vibratuner.ipc.IEngineCallback;
import android.os.ParcelFileDescriptor;

interface IYouTubeEngine {
    const int PROTOCOL = 1;
    const int VERSION = 1;
    const int UPDATE = 2;
    const int INFO = 3;
    const int DOWNLOAD = 4;

    // Enqueue only. The callback binder identifies one request, including cancellation.
    void submit(int protocol, int operation, String videoId, int duration, int start, int end,
                long estimatedBytes, long estimatedSeconds, in ParcelFileDescriptor output,
                IEngineCallback callback);
    oneway void cancel(IEngineCallback callback);
}
