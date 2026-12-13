package com.focusflow.app;

import android.app.KeyguardManager;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.WindowManager;
import com.getcapacitor.BridgeActivity;
import java.lang.ref.WeakReference;

public class MainActivity extends BridgeActivity {

    private static final long FOCUS_RECHECK_DELAY_MS = 350L;
    private static volatile WeakReference<MainActivity> activeInstance = new WeakReference<>(null);

    private final Handler focusCheckHandler = new Handler(Looper.getMainLooper());
    private final Runnable recheckOverlayRunnable = new Runnable() {
        @Override
        public void run() {
            Context appCtx = getApplicationContext();
            if (CallGuardState.isCallLocked && !CallGuardState.isMainUiVisible) {
                StayFocusedOverlayManager.showOverlay(appCtx);
            }
        }
    };

    @Override
    public void onCreate(Bundle savedInstanceState) {
        CallGuardState.restore(getApplicationContext());
        registerPlugin(CallRingtonePlugin.class);
        registerPlugin(StayFocusedPlugin.class);
        super.onCreate(savedInstanceState);
        activeInstance = new WeakReference<>(this);

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true);
            setTurnScreenOn(true);
        }
        syncCallWindowFlags();

        if (!CallGuardState.isCallLocked) {
            StayFocusedCallService.cancelServiceNotifications(getApplicationContext());
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        CallGuardState.restore(getApplicationContext());
        syncCallWindowFlags();

        boolean fromAlarm = intent != null && intent.getBooleanExtra("focusflow_from_call_alarm", false);
        boolean hasPending = CallGuardState.pendingNativeTriggeredCallJson != null
            && !CallGuardState.pendingNativeTriggeredCallJson.trim().isEmpty();
        if (fromAlarm || hasPending) {
            StayFocusedPlugin.notifyNativeCallTriggered();
        }
    }

    @Override
    public void onResume() {
        super.onResume();
        activeInstance = new WeakReference<>(this);
        focusCheckHandler.removeCallbacks(recheckOverlayRunnable);

        CallGuardState.isMainUiResumed = true;
        CallGuardState.hasMainWindowFocus = hasWindowFocus();
        CallGuardState.updateMainUiVisibility();
        syncCallWindowFlags();

        Context appCtx = getApplicationContext();
        if (!CallGuardState.isCallLocked) {
            StayFocusedOverlayManager.hideOverlay(appCtx);
            return;
        }

        if (CallGuardState.isMainUiVisible) {
            StayFocusedOverlayManager.hideOverlay(appCtx);
            return;
        }

        if (isDeviceKeyguardLocked(appCtx)) {
            StayFocusedOverlayManager.showOverlay(appCtx);
        } else if (StayFocusedOverlayManager.isOverlayShowing()) {
            // Focusable overlay blocks MainActivity from acquiring window focus; hide briefly and verify.
            StayFocusedOverlayManager.hideOverlay(appCtx);
            focusCheckHandler.postDelayed(recheckOverlayRunnable, FOCUS_RECHECK_DELAY_MS);
        } else {
            focusCheckHandler.postDelayed(recheckOverlayRunnable, FOCUS_RECHECK_DELAY_MS);
        }
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        focusCheckHandler.removeCallbacks(recheckOverlayRunnable);
        CallGuardState.hasMainWindowFocus = hasFocus;
        CallGuardState.updateMainUiVisibility();

        Context appCtx = getApplicationContext();
        if (CallGuardState.isMainUiVisible) {
            StayFocusedOverlayManager.hideOverlay(appCtx);
        } else if (CallGuardState.isCallLocked && !isChangingConfigurations()) {
            StayFocusedOverlayManager.showOverlay(appCtx);
            if (StayFocusedOverlayManager.shouldAutoBringMainActivityToFront()) {
                StayFocusedOverlayManager.bringMainActivityToFront(appCtx);
            }
        }
    }

    @Override
    public void onPause() {
        focusCheckHandler.removeCallbacks(recheckOverlayRunnable);
        CallGuardState.isMainUiResumed = false;
        CallGuardState.updateMainUiVisibility();
        super.onPause();
        if (isChangingConfigurations()) {
            StayFocusedOverlayManager.syncState(getApplicationContext());
        } else {
            StayFocusedOverlayManager.enforceIfLocked(getApplicationContext());
        }
    }

    @Override
    public void onStop() {
        focusCheckHandler.removeCallbacks(recheckOverlayRunnable);
        CallGuardState.isMainUiResumed = false;
        CallGuardState.hasMainWindowFocus = false;
        CallGuardState.updateMainUiVisibility();
        super.onStop();
        if (isChangingConfigurations()) {
            StayFocusedOverlayManager.syncState(getApplicationContext());
        } else {
            StayFocusedOverlayManager.enforceIfLocked(getApplicationContext());
        }
    }

    @Override
    public void onDestroy() {
        focusCheckHandler.removeCallbacks(recheckOverlayRunnable);
        if (activeInstance.get() == this) {
            activeInstance = new WeakReference<>(null);
        }
        CallGuardState.isMainUiResumed = false;
        CallGuardState.hasMainWindowFocus = false;
        CallGuardState.updateMainUiVisibility();
        if (!isChangingConfigurations() && !CallGuardState.isCallLocked) {
            StayFocusedOverlayManager.hideOverlay(getApplicationContext());
        }
        super.onDestroy();
    }

    private static boolean isDeviceKeyguardLocked(Context context) {
        if (context == null) return false;
        try {
            KeyguardManager km = (KeyguardManager) context.getSystemService(Context.KEYGUARD_SERVICE);
            return km != null && km.isKeyguardLocked();
        } catch (Throwable ignored) {
            return false;
        }
    }

    @SuppressWarnings("deprecation")
    public void syncCallWindowFlags() {
        try {
            if (CallGuardState.isCallLocked) {
                getWindow().addFlags(
                    WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED
                        | WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
                        | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                );
            } else {
                getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            }
        } catch (Throwable ignored) {}
    }

    public static void syncWindowFlagsForActiveActivity() {
        final MainActivity act = activeInstance.get();
        if (act == null || act.isFinishing() || act.isDestroyed()) return;
        try {
            act.runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    act.syncCallWindowFlags();
                }
            });
        } catch (Throwable ignored) {}
    }
}
