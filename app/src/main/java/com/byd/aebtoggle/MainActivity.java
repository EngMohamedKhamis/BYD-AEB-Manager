package com.byd.aebtoggle;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.View;
import android.util.Log;
import android.util.TypedValue;
import android.widget.Button;
import android.widget.RadioGroup;
import android.widget.CheckBox;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import com.byd.aebtoggle.core.LinkStatus;
import com.byd.aebtoggle.core.Mode;
import com.byd.aebtoggle.core.ProvisioningReport;
import com.byd.aebtoggle.core.Snapshot;
import com.byd.aebtoggle.core.StatusView;

import java.util.TimeZone;
import java.util.concurrent.atomic.AtomicBoolean;

public class MainActivity extends Activity {

    private static final AtomicBoolean GRANT_IN_FLIGHT = new AtomicBoolean(false);

    private TextView tvStatus;
    private View vStatusDot;
    private CheckBox cbStartOnBoot, cbFloating;
    private RadioGroup rgProtection;
    private Button btnDisableNow;
    private Button btnGrant;
    private Handler statusHandler = new Handler(Looper.getMainLooper());
    private boolean isVisible = false;
    private AebSettings settings;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);
        settings = new AebSettings(this);
        initViews();
        settings.ensureDefaults();
        loadSettings();
        rgProtection.setOnCheckedChangeListener((group, checkedId) -> {
            saveSettings();
            syncService();
            updateProtectionPillColors();
        });
        handleFirstRun();
    }

    /** S3: the in-memory event log with Copy (to the clipboard, by the owner's tap) and Clear. Nothing is written to a file. */
    private void showEventLog() {
        Snapshot s = StateStore.current();
        String header = getString(R.string.log_header, BuildConfig.VERSION_NAME, BuildConfig.GIT_SHA,
                s.phase, s.power.name(), s.aeb.name(), s.link.name(), Mode.label(settings.mode()));
        String boot = settings.lastBootRecord();
        if (!boot.isEmpty()) {
            header += "\nlast boot: " + boot;
        }
        String body = StateStore.log().dump(TimeZone.getDefault());
        final String text = header + "\n\n" + (body.isEmpty() ? getString(R.string.log_empty) : body);

        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTypeface(Typeface.MONOSPACE);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        tv.setTextIsSelectable(true);
        int pad = (int) (16 * getResources().getDisplayMetrics().density);
        tv.setPadding(pad, pad, pad, pad);
        final ScrollView scroll = new ScrollView(this);
        scroll.addView(tv);
        scroll.post(() -> scroll.fullScroll(View.FOCUS_DOWN)); // newest at the bottom

        new AlertDialog.Builder(this)
                .setTitle(getString(R.string.log_title, StateStore.log().size()))
                .setView(scroll)
                .setPositiveButton(R.string.log_copy, (d, w) -> {
                    ClipboardManager cm = getSystemService(ClipboardManager.class);
                    if (cm != null) {
                        cm.setPrimaryClip(ClipData.newPlainText("AEB event log", text));
                        Toast.makeText(this, R.string.log_copied, Toast.LENGTH_SHORT).show();
                    }
                })
                .setNeutralButton(R.string.log_clear, (d, w) -> {
                    StateStore.log().clear();
                    Toast.makeText(this, R.string.log_cleared, Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton(R.string.log_close, null)
                .show();
    }

    private void handleFirstRun() {
        if (settings.consumeFirstRun()) {
            triggerGrantPermission(350L);
        }
    }

    private void initViews() {
        tvStatus = findViewById(R.id.status_label);
        vStatusDot = findViewById(R.id.status_dot);
        cbStartOnBoot = findViewById(R.id.cb_boot);
        cbFloating = findViewById(R.id.cb_floating);
        rgProtection = findViewById(R.id.rg_protection);
        btnDisableNow = findViewById(R.id.btn_disable_now);

        // S3: long press on the status text or the orb opens the event log (no layout change needed)
        View.OnLongClickListener openLog = v -> {
            showEventLog();
            return true;
        };
        tvStatus.setOnLongClickListener(openLog);
        vStatusDot.setOnLongClickListener(openLog);

        btnDisableNow.setOnClickListener(v -> {
            saveSettings();
            // S2: the write runs on the engine's thread (never overlapping an automatic write).
            // The AEB reading is NOT changed here; the engine's next read confirms it (H02 fix).
            boolean queued = StateStore.requestDisableNow(status -> {
                if (isFinishing() || isDestroyed()) return;
                if (status == LinkStatus.SUCCESS) {
                    Toast.makeText(this, R.string.toast_disable_sent, Toast.LENGTH_SHORT).show();
                } else {
                    Toast.makeText(this, getString(R.string.toast_disable_failed, status.name()), Toast.LENGTH_SHORT).show();
                }
                render();
            });
            if (queued) {
                Toast.makeText(this, R.string.toast_disabling, Toast.LENGTH_SHORT).show();
            } else {
                Toast.makeText(this, R.string.toast_service_not_running, Toast.LENGTH_SHORT).show();
                syncService();
            }
        });

        View.OnClickListener settingsListener = v -> {
            saveSettings();
            syncService();
            updateUIStates();
        };

        cbStartOnBoot.setOnClickListener(settingsListener);
        cbFloating.setOnClickListener(v -> {
            if (cbFloating.isChecked() && !Settings.canDrawOverlays(this)) {
                if (!GRANT_IN_FLIGHT.compareAndSet(false, true)) {
                    cbFloating.setChecked(settings.showFloating());
                    return;
                }
                updateUIStates();
                Toast.makeText(this, R.string.toast_granting_hud, Toast.LENGTH_SHORT).show();
                new Thread(() -> {
                    boolean authorized = false;
                    try {
                        authorized = AdbHelper.grantSelfPermissions();
                    } finally {
                        GRANT_IN_FLIGHT.set(false);
                    }
                    final boolean authResult = authorized;
                    runOnUiThread(() -> {
                        syncService();
                        if (authResult) {
                            StateStore.notifyPermissionGranted();
                        }
                        if (isFinishing() || isDestroyed()) return;
                        updateUIStates();
                        // Poll for up to 5 s (same as triggerGrantPermission)
                        final int[] attempts = {0};
                        final Handler h = new Handler(Looper.getMainLooper());
                        h.post(new Runnable() {
                            @Override
                            public void run() {
                                if (isFinishing() || isDestroyed()) return;
                                if (Settings.canDrawOverlays(MainActivity.this)) {
                                    saveSettings();
                                    syncService();
                                } else if (attempts[0] < 10) {
                                    attempts[0]++;
                                    h.postDelayed(this, 500);
                                } else {
                                    // Still not granted after 5 s — open system settings
                                    Intent intent = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                            Uri.parse("package:" + getPackageName()));
                                    startActivity(intent);
                                }
                            }
                        });
                    });
                }).start();
            } else {
                saveSettings();
                syncService();
            }
        });

        btnGrant = findViewById(R.id.btn_grant_permissions);
        btnGrant.setOnClickListener(v -> triggerGrantPermission());

        updateUIStates();
    }

    private void triggerGrantPermission() {
        triggerGrantPermission(0L);
    }

    private void triggerGrantPermission(final long initialDelayMs) {
        if (!GRANT_IN_FLIGHT.compareAndSet(false, true)) {
            return;
        }
        updateUIStates();
        Toast.makeText(this, R.string.toast_granting, Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            if (initialDelayMs > 0L) {
                try {
                    Thread.sleep(initialDelayMs);
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
            }
            // S6: one result per capability (same commands as before), logged and shown as a checklist
            final ProvisioningReport report = new ProvisioningReport();
            boolean authorized = false;
            boolean allDelivered = false;
            try {
                authorized = AdbHelper.grantSelfPermissions(report);
                allDelivered = report.allDelivered();
                StateStore.event("grant permission: " + (authorized ? "car accepted the key" : "not authorized"));
                for (String line : report.lines()) StateStore.event("grant: " + line);
            } finally {
                GRANT_IN_FLIGHT.set(false);
            }
            final boolean authResult = authorized;
            final boolean allOk = allDelivered;
            final boolean autoStartNeedsManual = authResult
                    && report.outcome(ProvisioningReport.Capability.AUTO_START) != ProvisioningReport.Outcome.DELIVERED;
            runOnUiThread(() -> {
                syncService();
                if (authResult) {
                    StateStore.notifyPermissionGranted();
                }
                if (isFinishing() || isDestroyed()) return;
                if (authResult) {
                    if (allOk) {
                        Toast.makeText(this, R.string.toast_granted, Toast.LENGTH_SHORT).show();
                    } else if (autoStartNeedsManual) {
                        Toast.makeText(this, getString(R.string.toast_autostart, BuildConfig.APP_DISPLAY_NAME), Toast.LENGTH_LONG).show();
                    }
                    updateUIStates();
                    if (!allOk) {
                        showProvisioningResult(report, true); // only show checklist dialog when something needs attention
                    }

                    // v18.8: Force-poll permission for 5 seconds to kickstart HUD immediately
                    final int[] attempts = {0};
                    final Handler h = new Handler(Looper.getMainLooper());
                    h.post(new Runnable() {
                        @Override
                        public void run() {
                            if (isFinishing() || isDestroyed()) return;
                            if (Settings.canDrawOverlays(MainActivity.this)) {
                                Log.d("AEB_Toggle", "HUD Permission detected! Kickstarting service.");
                                syncService();
                                updateUIStates();
                            } else if (attempts[0] < 10) {
                                attempts[0]++;
                                h.postDelayed(this, 500);
                            }
                        }
                    });
                } else {
                    Toast.makeText(this, R.string.toast_unauthorized, Toast.LENGTH_LONG).show();
                    updateUIStates();
                    showProvisioningResult(report, false);
                }
            });
        }).start();
    }

    /** S6: the checklist of what "Grant Permission" achieved. No layout change: a plain dialog. */
    private void showProvisioningResult(ProvisioningReport report, boolean authorized) {
        StringBuilder text = new StringBuilder();
        if (!authorized) text.append(getString(R.string.prov_not_authorized)).append("\n\n");
        for (String line : report.lines()) text.append(line).append('\n');
        text.append('\n').append(getString(R.string.prov_overlay_now,
                getString(Settings.canDrawOverlays(this) ? R.string.prov_granted : R.string.prov_missing)));
        text.append("\n\n").append(getString(R.string.prov_note));

        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTypeface(Typeface.MONOSPACE);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        int pad = (int) (16 * getResources().getDisplayMetrics().density);
        tv.setPadding(pad, pad, pad, pad);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(tv);

        AlertDialog.Builder b = new AlertDialog.Builder(this)
                .setTitle(R.string.prov_title)
                .setView(scroll);
        if (authorized) {
            if (report.outcome(ProvisioningReport.Capability.AUTO_START) == ProvisioningReport.Outcome.DELIVERED) {
                b.setPositiveButton(R.string.prov_close, null);
                b.setNegativeButton(R.string.prov_autostart_manual_btn, (d, w) -> openAutoStartSettings());
            } else {
                b.setPositiveButton(R.string.prov_next, (d, w) -> openAutoStartSettings());
                b.setNegativeButton(R.string.prov_close, null);
            }
        } else {
            b.setPositiveButton(R.string.prov_close, null);
        }
        b.show();
    }

    private void updateUIStates() {
        StatusView view = currentView();
        boolean isAuthorized = view.authorized; // a reading exists and the last call succeeded

        View row2 = findViewById(R.id.row_toggles);
        View row3 = findViewById(R.id.row_protection);
        if (btnGrant == null) btnGrant = findViewById(R.id.btn_grant_permissions);

        if (row3 != null) {
            row3.setAlpha(1.0f);
            setViewGroupEnabled(row3, true);
        }
        updateProtectionPillColors();


        if (!isAuthorized) {
            if (row2 != null) { row2.setAlpha(1.0f); setViewGroupEnabled(row2, true); }
            btnGrant.setText(R.string.btn_grant);
            btnGrant.setAlpha(1.0f);
            btnGrant.setEnabled(true);
            btnGrant.setBackgroundTintList(android.content.res.ColorStateList.valueOf(getColor(R.color.grant_active)));
            if (btnGrant.getAnimation() == null) {
                android.view.animation.Animation glow = android.view.animation.AnimationUtils.loadAnimation(this, R.anim.glow_pulse);
                btnGrant.startAnimation(glow);
            }
        } else {
            // UNLOCKED STATE
            btnGrant.clearAnimation();
            if (row2 != null) { row2.setAlpha(1.0f); setViewGroupEnabled(row2, true); }
            btnGrant.setText(R.string.btn_grant);
            btnGrant.setAlpha(0.5f);
            btnGrant.setEnabled(true);
            btnGrant.setBackgroundTintList(android.content.res.ColorStateList.valueOf(getColor(R.color.grant_idle)));
        }

        boolean grantBusy = GRANT_IN_FLIGHT.get();
        if (btnGrant != null) {
            btnGrant.setEnabled(!grantBusy);
        }
        if (cbFloating != null) {
            cbFloating.setEnabled(!grantBusy);
            if (cbFloating.getParent() instanceof View) {
                ((View) cbFloating.getParent()).setEnabled(!grantBusy);
            }
        }
    }

    /** Dynamically colors the 3 protection pills based on selection. */
    private void updateProtectionPillColors() {
        android.widget.RadioButton rbNo    = findViewById(R.id.rb_no_action);
        android.widget.RadioButton rbOnce  = findViewById(R.id.rb_once_on_start);
        android.widget.RadioButton rbAuto  = findViewById(R.id.rb_auto_disable);
        if (rbNo == null || rbOnce == null || rbAuto == null) return;

        // Reset all to neutral and clear any prior tint (pill_no_action applies a ColorStateList tint to rbNo)
        rbNo.setBackgroundTintList(null);
        rbOnce.setBackgroundTintList(null);
        rbAuto.setBackgroundTintList(null);
        rbNo.setBackgroundResource(R.drawable.segmented_pill_bg);
        rbOnce.setBackgroundResource(R.drawable.segmented_pill_bg);
        rbAuto.setBackgroundResource(R.drawable.segmented_pill_bg);

        int checked = rgProtection.getCheckedRadioButtonId();
        if (checked == R.id.rb_no_action) {
            rbNo.setBackgroundTintList(android.content.res.ColorStateList.valueOf(getColor(R.color.pill_no_action)));   // Gray
        } else if (checked == R.id.rb_once_on_start) {
            rbOnce.setBackgroundResource(R.drawable.segmented_pill_blue_bg);                      // Blue
        } else if (checked == R.id.rb_auto_disable) {
            rbAuto.setBackgroundResource(R.drawable.segmented_pill_green_bg);                     // Green
        }
    }

    private void setViewGroupEnabled(View view, boolean enabled) {
        view.setEnabled(enabled);
        if (view instanceof android.view.ViewGroup) {
            android.view.ViewGroup group = (android.view.ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                setViewGroupEnabled(group.getChildAt(i), enabled);
            }
        }
    }

    private void syncService() {
        Context appCtx = getApplicationContext();
        Intent serviceIntent = new Intent(appCtx, AebService.class);
        serviceIntent.putExtra(AebService.EXTRA_START_SOURCE, "ui");
        appCtx.startForegroundService(serviceIntent); // minSdk 31
    }

    /**
     * Opens the BYD AppStartManagement screen.
     * The user MUST toggle our app OFF to allow it to auto-start on ignition.
     */
    private void openAutoStartSettings() {
        try {
            Intent intent = new Intent();
            intent.setAction("android.intent.action.MAIN");
            intent.setClassName("com.byd.appstartmanagement", "com.byd.appstartmanagement.frame.AppStartManagement");
            startActivity(intent);
            Toast.makeText(this, getString(R.string.toast_autostart, BuildConfig.APP_DISPLAY_NAME), Toast.LENGTH_LONG).show();
        } catch (Exception e) {
            try {
                // Fallback to general settings
                startActivity(new Intent(Settings.ACTION_SETTINGS));
                Toast.makeText(this, getString(R.string.toast_autostart_manual, BuildConfig.APP_DISPLAY_NAME), Toast.LENGTH_LONG).show();
            } catch (Exception e2) {
                e2.printStackTrace();
            }
        }
    }

    // S2: the 1 s timer only re-evaluates staleness (age text, "unverified"); new snapshots arrive via the listener.
    private Runnable statusRunnable = new Runnable() {
        @Override
        public void run() {
            if (!isVisible) return;
            render();
            statusHandler.postDelayed(this, 1000); // no socket usage
        }
    };

    private final StateStore.Listener snapshotListener = snapshot -> {
        if (isVisible) render();
    };

    /** The single render path: everything on the status card comes from the latest engine snapshot. */
    private void render() {
        updateStatusUI(currentView());
        updateUIStates();
    }

    private static StatusView currentView() {
        Snapshot s = StateStore.current();
        return StatusView.of(s, SystemClock.elapsedRealtime());
    }

    private void updateStatusUI(StatusView v) {
        TextView tvSub = findViewById(R.id.status_subtext);
        int neutral = getColor(R.color.status_neutral);

        switch (v.kind) {
            case OFF:
                tvStatus.setText(R.string.status_aeb_off);
                tvStatus.setTextColor(getColor(R.color.status_off));
                vStatusDot.setBackgroundResource(R.drawable.status_orb_green);
                tvSub.setText(getString(R.string.sub_last_read, v.ageSeconds));
                tvSub.setTextColor(neutral);
                break;
            case ON:
                tvStatus.setText(R.string.status_aeb_on);
                tvStatus.setTextColor(getColor(R.color.status_on));
                vStatusDot.setBackgroundResource(R.drawable.status_orb_red);
                tvSub.setText(getString(R.string.sub_last_read, v.ageSeconds));
                tvSub.setTextColor(neutral);
                break;
            case UNVERIFIED_OFF:
            case UNVERIFIED_ON:
                // D7: the last reading is shown, but neutral, until a fresh read confirms it
                tvStatus.setText(v.kind == StatusView.Kind.UNVERIFIED_ON ? R.string.status_aeb_on : R.string.status_aeb_off);
                tvStatus.setTextColor(neutral);
                vStatusDot.setBackgroundResource(R.drawable.status_orb_gray);
                if (v.ageSeconds >= 0) tvSub.setText(getString(R.string.sub_unverified, v.ageSeconds));
                else tvSub.setText(R.string.sub_unverified_no_age);
                tvSub.setTextColor(neutral);
                break;
            case NEEDS_PERMISSION:
                showConnecting(tvSub, R.string.sub_permission_required, getColor(R.color.status_attention));
                break;
            case TIMEOUT:
                showConnecting(tvSub, R.string.sub_timeout, getColor(R.color.status_error));
                break;
            case UNREACHABLE:
                showConnecting(tvSub, R.string.sub_unreachable, getColor(R.color.status_error));
                break;
            default:
                showConnecting(tvSub, R.string.sub_waiting, neutral);
                break;
        }

        // S5 (D6): a reported problem replaces the sub line; the main text keeps the last reading
        if (v.attention == StatusView.Attention.DEGRADED) {
            tvSub.setText(R.string.sub_attention_degraded);
            tvSub.setTextColor(getColor(R.color.status_attention));
        } else if (v.attention == StatusView.Attention.LAST_CALL_FAILED) {
            tvSub.setText(getString(R.string.sub_attention_failed, v.link.name()));
            tvSub.setTextColor(getColor(R.color.status_attention));
        }

        if (v.canDisableNow) {
            btnDisableNow.setBackgroundTintList(null); // Restore original Green
            btnDisableNow.setAlpha(1.0f);
            btnDisableNow.setEnabled(true);
        } else {
            btnDisableNow.setBackgroundTintList(android.content.res.ColorStateList.valueOf(getColor(R.color.button_disabled))); // Grayed
            btnDisableNow.setAlpha(0.5f);
            btnDisableNow.setEnabled(false);
        }
        tvSub.setVisibility(View.VISIBLE);
    }

    private void showConnecting(TextView tvSub, int subText, int subColor) {
        tvStatus.setText(R.string.status_connecting);
        tvStatus.setTextColor(getColor(R.color.status_neutral));
        vStatusDot.setBackgroundResource(R.drawable.status_orb_gray);
        tvSub.setText(subText);
        tvSub.setTextColor(subColor);
    }

    @Override
    protected void onResume() {
        super.onResume();
        isVisible = true;
        StateStore.addListener(snapshotListener);
        statusHandler.removeCallbacks(statusRunnable);
        statusHandler.post(statusRunnable);
        if (!GRANT_IN_FLIGHT.get()) {
            syncService();
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        isVisible = false;
        StateStore.removeListener(snapshotListener);
        statusHandler.removeCallbacks(statusRunnable);
        if (btnGrant != null) btnGrant.clearAnimation();
        saveSettings();
    }

    private void loadSettings() {
        cbStartOnBoot.setChecked(settings.startOnBoot());
        cbFloating.setChecked(settings.showFloating());

        // ── Migration: old 2-key system → new single protection_mode ──
        settings.migrateLegacy();

        int mode = settings.mode(); // same rule as the service: missing = Once on Start, invalid = No Action
        if      (mode == 0) rgProtection.check(R.id.rb_no_action);
        else if (mode == 1) rgProtection.check(R.id.rb_once_on_start);
        else                rgProtection.check(R.id.rb_auto_disable);

        updateProtectionPillColors();
        updateUIStates();
    }

    private void saveSettings() {
        try {
            int checkedId = rgProtection.getCheckedRadioButtonId();
            int mode;
            if      (checkedId == R.id.rb_no_action)      mode = 0;
            else if (checkedId == R.id.rb_once_on_start)  mode = 1;
            else if (checkedId == R.id.rb_auto_disable)   mode = 2;
            else    mode = settings.mode(); // M07: preserve the current effective mode

            settings.save(cbStartOnBoot.isChecked(), cbFloating.isChecked(), mode);
        } catch (Exception e) {}
    }

    public void onCardClick(View view) {
        if (view instanceof android.view.ViewGroup) {
            android.view.ViewGroup group = (android.view.ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                View child = group.getChildAt(i);
                if (child instanceof CheckBox) {
                    if (child.isEnabled()) {
                        child.performClick();
                    }
                    break;
                }
            }
        }
    }
}


