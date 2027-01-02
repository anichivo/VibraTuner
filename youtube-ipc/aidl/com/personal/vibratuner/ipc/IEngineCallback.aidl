package com.personal.vibratuner.ipc;

oneway interface IEngineCallback {
    void progress(long bytes, long total, int percent, long eta);
    void complete(String value, boolean updated);
    void failed(String reason);
}
