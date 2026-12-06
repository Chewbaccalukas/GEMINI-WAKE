package com.example.util;

import android.content.ComponentName;

import androidx.annotation.NonNull;
import androidx.browser.customtabs.CustomTabsClient;
import androidx.browser.customtabs.CustomTabsServiceConnection;

/**
 * Null-safe CustomTabsServiceConnection bridge so Robolectric shadows or OEM binders that emit
 * a null ComponentName/CustomTabsClient never trigger Kotlin non-null parameter intrinsics.
 */
public abstract class SafeCustomTabsServiceConnection extends CustomTabsServiceConnection {

    @Override
    public final void onCustomTabsServiceConnected(
            @NonNull ComponentName name,
            @NonNull CustomTabsClient client
    ) {
        if (name == null || client == null) {
            onSafeDisconnected();
            return;
        }
        onSafeConnected(name, client);
    }

    @Override
    public final void onServiceDisconnected(ComponentName name) {
        onSafeDisconnected();
    }

    protected abstract void onSafeConnected(@NonNull ComponentName name, @NonNull CustomTabsClient client);

    protected abstract void onSafeDisconnected();
}
