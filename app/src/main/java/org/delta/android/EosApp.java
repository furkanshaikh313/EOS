package org.delta.android;

import android.app.Application;

/** Runs once in each of the app's processes. */
public final class EosApp extends Application {
    @Override public void onCreate() {
        super.onCreate();
        Logs.start(this);
    }
}
