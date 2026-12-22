/*
 * Copyright 2026 MikotoNetwork
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package cn.ltingyuanfang.simunlockmoudle;

import android.app.ActionBar;
import android.app.Activity;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.ImageDecoder;
import android.graphics.Insets;
import android.graphics.RenderEffect;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.ResultReceiver;
import android.provider.MediaStore;
import android.telephony.TelephonyManager;
import android.text.InputType;
import android.text.TextUtils;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;

import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

import cn.ltingyuanfang.simunlockmoudle.core.IPinCryptoService;
import cn.ltingyuanfang.simunlockmoudle.core.PinCrypto;
import io.github.libxposed.service.XposedService;
import io.github.libxposed.service.XposedServiceHelper;

/**
 * 模块配置主界面
 */
public class MainActivity extends Activity {

    private static final String LAUNCHER_ALIAS_CLASS =
            "cn.ltingyuanfang.simunlockmoudle.MainActivityAlias";
    private static final String HOMEPAGE_URL = "https://sim.ltingyuanfang.cn/";
    private static final String GITHUB_URL = "https://github.com/MikotoNetwork/SIMUnlockMoudle";

    private static final int REQ_PICK_BG_IMAGE = 1001;
    private static final String UI_PREFS_NAME = "ui_prefs";
    private static final String KEY_BG_SCRIM_PERCENT = "bg_scrim_percent";
    private static final String KEY_BG_BLUR_RADIUS = "bg_blur_radius";
    private static final int DEFAULT_BG_SCRIM_PERCENT = 25;
    private static final int DEFAULT_BG_BLUR_RADIUS = 12;
    private static final String BG_IMAGE_FILE_NAME = "custom_bg.jpg";

    // 与 SimUnlockModule 保持一致
    private static final String ACTION_BIND_CRYPTO =
            "cn.ltingyuanfang.simunlockmoudle.ACTION_BIND_CRYPTO";
    private static final String EXTRA_TOKEN = "token";
    private static final String EXTRA_RECEIVER = "receiver";
    private static final String EXTRA_BINDER = "binder";
    private static final String PREF_CONTROL_TOKEN = "control_token";
    private static final String SYSTEMUI_PACKAGE = "com.android.systemui";
    private static final long ENCRYPT_TIMEOUT_MS = 5000L;

    private final ExecutorService ioExecutor = Executors.newSingleThreadExecutor();
    private final List<SlotRow> slotRows = new ArrayList<>();
    private final List<LinearLayout> cardLayouts = new ArrayList<>();

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private String controlToken;
    private IPinCryptoService cryptoService;

    private XposedService xposedService;

    private LinearLayout headerBox;
    private View statusDot;
    private TextView statusTitle;
    private TextView statusSubtitle;
    private Button saveButton;
    private TextView footerView;

    private ImageView bgImageView;
    private View bgScrimView;
    private TextView bgDescView;
    private TextView bgResetBtn;
    private LinearLayout bgScrimControlBox;
    private TextView bgScrimValueTv;
    private TextView bgBlurValueTv;
    private int bgScrimPercent = DEFAULT_BG_SCRIM_PERCENT;
    private int bgBlurRadius = DEFAULT_BG_BLUR_RADIUS;

    private boolean isDark;
    private int colorBg;
    private int colorCard;
    private int colorBorder;
    private int colorInputBg;
    private int colorTextPrimary;
    private int colorTextSecondary;
    private int colorAccent;
    private int colorSuccess;
    private int colorSuccessBg;
    private int colorWarning;
    private int colorDanger;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        initThemeColors();
        SharedPreferences uiPrefs = getSharedPreferences(UI_PREFS_NAME, MODE_PRIVATE);
        bgScrimPercent = uiPrefs.getInt(KEY_BG_SCRIM_PERCENT, DEFAULT_BG_SCRIM_PERCENT);
        bgBlurRadius = uiPrefs.getInt(KEY_BG_BLUR_RADIUS, DEFAULT_BG_BLUR_RADIUS);

        ActionBar actionBar = getActionBar();
        if (actionBar != null) {
            actionBar.hide();
        }

        setContentView(buildContentView());
        setupSystemBars();
        loadSavedBackgroundAsync();

        XposedServiceHelper.registerListener(new XposedServiceHelper.OnServiceListener() {
            @Override
            public void onServiceBind(@NonNull XposedService service) {
                xposedService = service;
                runOnUiThread(() -> {
                    if (!isFinishing() && !isDestroyed()) {
                        updateFrameworkStatus(true);
                        cleanupLegacyKeys();
                        refreshSlotBadges();
                        ensureControlToken();
                        cryptoService = null;
                        requestCryptoService(null, null);
                    }
                });
            }

            @Override
            public void onServiceDied(@NonNull XposedService service) {
                if (xposedService == service) {
                    xposedService = null;
                    cryptoService = null;
                    runOnUiThread(() -> {
                        if (!isFinishing() && !isDestroyed()) {
                            updateFrameworkStatus(false);
                        }
                    });
                }
            }
        });
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        mainHandler.removeCallbacksAndMessages(null);
        ioExecutor.shutdownNow();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_PICK_BG_IMAGE && resultCode == RESULT_OK && data != null) {
            Uri uri = data.getData();
            if (uri != null) {
                saveAndApplyBackground(uri);
            }
        }
    }

    private String ensureControlToken() {
        if (xposedService == null) {
            return null;
        }
        try {
            SharedPreferences prefs = xposedService.getRemotePreferences("sim_unlock");
            String token = prefs.getString(PREF_CONTROL_TOKEN, null);
            if (token == null || token.isEmpty()) {
                token = UUID.randomUUID().toString();
                prefs.edit().putString(PREF_CONTROL_TOKEN, token).commit();
            }
            controlToken = token;
            return token;
        } catch (Throwable t) {
            return null;
        }
    }

    private void cleanupLegacyKeys() {
        if (xposedService == null) {
            return;
        }
        try {
            SharedPreferences prefs = xposedService.getRemotePreferences("sim_unlock");
            if (prefs.contains("pin_enc")) {
                prefs.edit().remove("pin_enc").apply();
            }
        } catch (Throwable ignored) {
        }
    }

    private void requestCryptoService(Runnable onReady, Runnable onFailed) {
        if (xposedService == null) {
            if (onFailed != null) {
                onFailed.run();
            }
            return;
        }

        final String token = ensureControlToken();
        if (token == null) {
            if (onFailed != null) {
                onFailed.run();
            }
            return;
        }

        final AtomicBoolean done = new AtomicBoolean(false);
        ResultReceiver receiver = new ResultReceiver(mainHandler) {
            @Override
            protected void onReceiveResult(int resultCode, Bundle resultData) {
                if (!done.compareAndSet(false, true)) {
                    return;
                }
                IBinder binder = resultData != null
                        ? resultData.getBinder(EXTRA_BINDER)
                        : null;
                if (binder == null) {
                    cryptoService = null;
                    if (onFailed != null) {
                        onFailed.run();
                    }
                    return;
                }
                cryptoService = IPinCryptoService.Stub.asInterface(binder);
                if (onReady != null) {
                    onReady.run();
                }
            }
        };

        Intent intent = new Intent(ACTION_BIND_CRYPTO);
        intent.setPackage(SYSTEMUI_PACKAGE);
        intent.putExtra(EXTRA_TOKEN, token);
        intent.putExtra(EXTRA_RECEIVER, receiver);
        sendBroadcast(intent);

        mainHandler.postDelayed(() -> {
            if (done.compareAndSet(false, true)) {
                cryptoService = null;
                if (onFailed != null) {
                    onFailed.run();
                }
            }
        }, ENCRYPT_TIMEOUT_MS);
    }

    private void initThemeColors() {
        int nightMode = getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
        isDark = (nightMode == Configuration.UI_MODE_NIGHT_YES);
        colorBg = isDark ? 0xFF0F1115 : 0xFFF4F6FA;
        colorCard = isDark ? 0xFF1A1D24 : 0xFFFFFFFF;
        colorBorder = isDark ? 0xFF2B303B : 0xFFE3E8F0;
        colorInputBg = isDark ? 0xFF12151B : 0xFFF7F9FC;
        colorTextPrimary = isDark ? 0xFFF1F5F9 : 0xFF0F172A;
        colorTextSecondary = isDark ? 0xFF94A3B8 : 0xFF64748B;
        colorAccent = isDark ? 0xFF38BDF8 : 0xFF1A73E8;
        colorSuccess = isDark ? 0xFF34D399 : 0xFF10B981;
        colorSuccessBg = isDark ? 0x2610B981 : 0x1A10B981;
        colorWarning = isDark ? 0xFFFBBF24 : 0xFFD97706;
        colorDanger = isDark ? 0xFFF87171 : 0xFFDC2626;
    }

    @SuppressWarnings("deprecation")
    private void setupSystemBars() {
        try {
            Window window = getWindow();
            if (window == null) {
                return;
            }
            window.setDecorFitsSystemWindows(false);
            window.setStatusBarColor(Color.TRANSPARENT);
            window.setNavigationBarColor(Color.TRANSPARENT);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                window.setNavigationBarContrastEnforced(false);
            }
            WindowInsetsController controller = window.getInsetsController();
            if (controller != null) {
                int mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                        | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                controller.setSystemBarsAppearance(isDark ? 0 : mask, mask);
            }
        } catch (Throwable ignored) {
        }
    }

    private View buildContentView() {
        FrameLayout container = new FrameLayout(this);
        container.setBackgroundColor(colorBg);

        bgImageView = new ImageView(this);
        bgImageView.setScaleType(ImageView.ScaleType.CENTER_CROP);
        bgImageView.setVisibility(View.GONE);
        container.addView(bgImageView, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        bgScrimView = new View(this);
        bgScrimView.setVisibility(View.GONE);
        container.addView(bgScrimView, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        ScrollView scrollView = new ScrollView(this);
        scrollView.setBackgroundColor(Color.TRANSPARENT);
        scrollView.setFillViewport(true);
        scrollView.setClipToPadding(false);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        final int basePadH = dp(20);
        final int basePadTop = dp(20);
        final int basePadBottom = dp(28);
        root.setPadding(basePadH, basePadTop, basePadH, basePadBottom);
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            Insets sysBars = insets.getInsets(WindowInsets.Type.systemBars());
            v.setPadding(
                    basePadH + sysBars.left,
                    basePadTop + sysBars.top,
                    basePadH + sysBars.right,
                    basePadBottom + sysBars.bottom
            );
            return insets;
        });

        headerBox = new LinearLayout(this);
        headerBox.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams headerLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        headerLp.bottomMargin = dp(16);
        headerBox.setLayoutParams(headerLp);

        TextView title = new TextView(this);
        title.setText("SIM 自动解锁");
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 24);
        title.setTypeface(title.getTypeface(), Typeface.BOLD);
        title.setTextColor(colorTextPrimary);
        headerBox.addView(title);

        TextView subtitle = new TextView(this);
        subtitle.setText("LSPosed API 102 · Android Keystore / TEE 加密");
        subtitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        subtitle.setTextColor(colorTextSecondary);
        subtitle.setPadding(0, dp(6), 0, 0);
        headerBox.addView(subtitle);
        root.addView(headerBox);

        root.addView(buildStatusCard());

        int slotCount = detectSlotCount();
        for (int slot = 0; slot < slotCount; slot++) {
            root.addView(buildSlotCard(slot));
        }

        saveButton = new Button(this);
        saveButton.setText("加密保存配置");
        saveButton.setAllCaps(false);
        saveButton.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        saveButton.setTypeface(saveButton.getTypeface(), Typeface.BOLD);
        saveButton.setTextColor(Color.WHITE);
        saveButton.setBackground(createRippleDrawable(colorAccent, dp(14)));
        saveButton.setStateListAnimator(null);
        LinearLayout.LayoutParams btnLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(52));
        btnLp.topMargin = dp(4);
        btnLp.bottomMargin = dp(14);
        saveButton.setLayoutParams(btnLp);
        saveButton.setOnClickListener(v -> savePins());
        root.addView(saveButton);

        root.addView(buildLauncherIconCard());
        root.addView(buildBackgroundCard());
        root.addView(buildAboutCard());

        footerView = new TextView(this);
        footerView.setText("安全提示：PIN 码由 Android Keystore（TEE/StrongBox）保护并以 AES-256-GCM 加密存储，永不输出至日志；每次开机每个卡槽严格仅尝试解锁一次，以防误填触发 PUK 锁。");
        footerView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        footerView.setLineSpacing(dp(4), 1f);
        footerView.setTextColor(colorTextSecondary);
        root.addView(footerView);

        scrollView.addView(root);
        container.addView(scrollView, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        updateFrameworkStatus(false);
        updateBackgroundUiState(getBgImageFile().exists());
        return container;
    }

    private View buildStatusCard() {
        LinearLayout card = createCardLayout();
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);

        statusDot = new View(this);
        LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams(dp(10), dp(10));
        dotLp.rightMargin = dp(12);
        statusDot.setLayoutParams(dotLp);
        card.addView(statusDot);

        LinearLayout textBox = new LinearLayout(this);
        textBox.setOrientation(LinearLayout.VERTICAL);

        statusTitle = new TextView(this);
        statusTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        statusTitle.setTypeface(statusTitle.getTypeface(), Typeface.BOLD);
        statusTitle.setTextColor(colorTextPrimary);
        textBox.addView(statusTitle);

        statusSubtitle = new TextView(this);
        statusSubtitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        statusSubtitle.setTextColor(colorTextSecondary);
        statusSubtitle.setPadding(0, dp(4), 0, 0);
        textBox.addView(statusSubtitle);

        card.addView(textBox);
        return card;
    }

    private View buildSlotCard(int slotIndex) {
        LinearLayout card = createCardLayout();
        card.setOrientation(LinearLayout.VERTICAL);

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);

        TextView label = new TextView(this);
        label.setText("SIM " + (slotIndex + 1));
        label.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        label.setTypeface(label.getTypeface(), Typeface.BOLD);
        label.setTextColor(colorTextPrimary);
        header.addView(label);

        TextView badge = new TextView(this);
        badge.setText("未配置");
        badge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        badge.setPadding(dp(8), dp(4), dp(8), dp(4));
        LinearLayout.LayoutParams badgeLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        badgeLp.leftMargin = dp(8);
        badge.setLayoutParams(badgeLp);
        header.addView(badge);

        View spacer = new View(this);
        header.addView(spacer, new LinearLayout.LayoutParams(0, 1, 1f));

        TextView clearBtn = new TextView(this);
        clearBtn.setText("清除");
        clearBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        clearBtn.setTextColor(colorDanger);
        clearBtn.setPadding(dp(8), dp(4), dp(4), dp(4));
        clearBtn.setVisibility(View.GONE);
        clearBtn.setOnClickListener(v -> clearSlotPin(slotIndex));
        header.addView(clearBtn);

        card.addView(header);

        LinearLayout inputBox = new LinearLayout(this);
        inputBox.setOrientation(LinearLayout.HORIZONTAL);
        inputBox.setGravity(Gravity.CENTER_VERTICAL);
        inputBox.setBackground(createRoundedDrawable(colorInputBg, colorBorder, dp(1), dp(12)));
        inputBox.setPadding(dp(14), dp(4), dp(10), dp(4));
        LinearLayout.LayoutParams boxLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(48));
        boxLp.topMargin = dp(12);
        inputBox.setLayoutParams(boxLp);

        final Typeface appFont = getResources().getFont(R.font.noto_sans_sc);

        EditText input = new EditText(this);
        input.setHint("输入 4-8 位 PIN 码（留空跳过）");
        input.setHintTextColor(colorTextSecondary);
        input.setTextColor(colorTextPrimary);
        input.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        input.setBackground(null);
        input.setPadding(0, 0, 0, 0);
        input.setGravity(Gravity.CENTER_VERTICAL);
        input.setSingleLine(true);
        input.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_PASSWORD);
        input.setTypeface(appFont);
        inputBox.addView(input, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f));

        TextView toggleVis = new TextView(this);
        toggleVis.setText("显示");
        toggleVis.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        toggleVis.setTextColor(colorAccent);
        toggleVis.setPadding(dp(8), dp(6), dp(6), dp(6));
        final boolean[] visible = {false};
        toggleVis.setOnClickListener(v -> {
            visible[0] = !visible[0];
            input.setInputType(visible[0]
                    ? InputType.TYPE_CLASS_NUMBER
                    : (InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_PASSWORD));
            input.setTypeface(appFont);
            input.setSelection(input.getText().length());
            toggleVis.setText(visible[0] ? "隐藏" : "显示");
        });
        inputBox.addView(toggleVis);

        card.addView(inputBox);
        slotRows.add(new SlotRow(slotIndex, inputBox, input, badge, clearBtn));
        styleBadge(badge, false);
        return card;
    }

    private View buildLauncherIconCard() {
        LinearLayout card = createCardLayout();
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout textBox = new LinearLayout(this);
        textBox.setOrientation(LinearLayout.VERTICAL);

        TextView title = new TextView(this);
        title.setText("隐藏桌面图标");
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        title.setTypeface(title.getTypeface(), Typeface.BOLD);
        title.setTextColor(colorTextPrimary);
        textBox.addView(title);

        TextView desc = new TextView(this);
        desc.setText("隐藏后仍可在 LSPosed 管理器中点击模块打开本页");
        desc.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        desc.setLineSpacing(dp(3), 1f);
        desc.setTextColor(colorTextSecondary);
        desc.setPadding(0, dp(4), dp(12), 0);
        textBox.addView(desc);

        card.addView(textBox, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        Switch hideSwitch = new Switch(this);
        hideSwitch.setChecked(isLauncherIconHidden());
        hideSwitch.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (!setLauncherIconHidden(isChecked)) {
                buttonView.setChecked(!isChecked);
                Toast.makeText(this, "切换失败，请确认 Manifest 已声明 MainActivityAlias", Toast.LENGTH_LONG).show();
            } else {
                Toast.makeText(this, isChecked ? "已隐藏桌面图标" : "已恢复桌面图标", Toast.LENGTH_SHORT).show();
            }
        });
        card.addView(hideSwitch);

        return card;
    }

    private View buildBackgroundCard() {
        LinearLayout card = createCardLayout();
        card.setOrientation(LinearLayout.VERTICAL);

        LinearLayout topRow = new LinearLayout(this);
        topRow.setOrientation(LinearLayout.HORIZONTAL);
        topRow.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout textBox = new LinearLayout(this);
        textBox.setOrientation(LinearLayout.VERTICAL);

        TextView title = new TextView(this);
        title.setText("页面背景图片");
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        title.setTypeface(title.getTypeface(), Typeface.BOLD);
        title.setTextColor(colorTextPrimary);
        textBox.addView(title);

        bgDescView = new TextView(this);
        bgDescView.setText("从相册选择图片作为自定义背景");
        bgDescView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        bgDescView.setTextColor(colorTextSecondary);
        bgDescView.setPadding(0, dp(4), dp(8), 0);
        textBox.addView(bgDescView);

        topRow.addView(textBox, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        bgResetBtn = new TextView(this);
        bgResetBtn.setText("恢复默认");
        bgResetBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        bgResetBtn.setTextColor(colorDanger);
        bgResetBtn.setPadding(dp(8), dp(6), dp(8), dp(6));
        bgResetBtn.setBackground(createItemRippleDrawable(dp(8)));
        bgResetBtn.setVisibility(View.GONE);
        bgResetBtn.setOnClickListener(v -> clearCustomBackground());
        topRow.addView(bgResetBtn);

        TextView pickBtn = new TextView(this);
        pickBtn.setText("选择图片");
        pickBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        pickBtn.setTypeface(pickBtn.getTypeface(), Typeface.BOLD);
        pickBtn.setTextColor(colorAccent);
        pickBtn.setPadding(dp(10), dp(6), dp(10), dp(6));
        pickBtn.setBackground(createItemRippleDrawable(dp(8)));
        pickBtn.setOnClickListener(v -> launchImagePicker());
        LinearLayout.LayoutParams pickLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        pickLp.leftMargin = dp(4);
        pickBtn.setLayoutParams(pickLp);
        topRow.addView(pickBtn);

        card.addView(topRow);

        bgScrimControlBox = new LinearLayout(this);
        bgScrimControlBox.setOrientation(LinearLayout.VERTICAL);
        bgScrimControlBox.setVisibility(View.GONE);
        LinearLayout.LayoutParams scrimBoxLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        scrimBoxLp.topMargin = dp(12);
        bgScrimControlBox.setLayoutParams(scrimBoxLp);

        View divider = new View(this);
        divider.setBackgroundColor(colorBorder);
        LinearLayout.LayoutParams divLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(1));
        divLp.bottomMargin = dp(10);
        divider.setLayoutParams(divLp);
        bgScrimControlBox.addView(divider);

        LinearLayout blurLabelRow = new LinearLayout(this);
        blurLabelRow.setOrientation(LinearLayout.HORIZONTAL);
        blurLabelRow.setGravity(Gravity.CENTER_VERTICAL);

        TextView blurLabel = new TextView(this);
        blurLabel.setText("背景模糊度");
        blurLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        blurLabel.setTextColor(colorTextSecondary);
        blurLabelRow.addView(blurLabel, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        bgBlurValueTv = new TextView(this);
        bgBlurValueTv.setText(bgBlurRadius == 0 ? "关闭" : (bgBlurRadius + " dp"));
        bgBlurValueTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        bgBlurValueTv.setTextColor(colorTextPrimary);
        blurLabelRow.addView(bgBlurValueTv);
        bgScrimControlBox.addView(blurLabelRow);

        SeekBar blurSeekBar = new SeekBar(this);
        blurSeekBar.setMax(25);
        blurSeekBar.setProgress(bgBlurRadius);
        blurSeekBar.setProgressTintList(ColorStateList.valueOf(colorAccent));
        blurSeekBar.setThumbTintList(ColorStateList.valueOf(colorAccent));
        LinearLayout.LayoutParams blurSbLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        blurSbLp.topMargin = dp(6);
        blurSbLp.bottomMargin = dp(10);
        blurSeekBar.setLayoutParams(blurSbLp);
        blurSeekBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                bgBlurRadius = progress;
                bgBlurValueTv.setText(progress == 0 ? "关闭" : (progress + " dp"));
                applyBackgroundBlur();
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
                getSharedPreferences(UI_PREFS_NAME, MODE_PRIVATE)
                        .edit()
                        .putInt(KEY_BG_BLUR_RADIUS, bgBlurRadius)
                        .apply();
            }
        });
        bgScrimControlBox.addView(blurSeekBar);

        LinearLayout scrimLabelRow = new LinearLayout(this);
        scrimLabelRow.setOrientation(LinearLayout.HORIZONTAL);
        scrimLabelRow.setGravity(Gravity.CENTER_VERTICAL);

        TextView scrimLabel = new TextView(this);
        scrimLabel.setText("背景遮罩浓度");
        scrimLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        scrimLabel.setTextColor(colorTextSecondary);
        scrimLabelRow.addView(scrimLabel, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        bgScrimValueTv = new TextView(this);
        bgScrimValueTv.setText(bgScrimPercent + "%");
        bgScrimValueTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        bgScrimValueTv.setTextColor(colorTextPrimary);
        scrimLabelRow.addView(bgScrimValueTv);
        bgScrimControlBox.addView(scrimLabelRow);

        SeekBar scrimSeekBar = new SeekBar(this);
        scrimSeekBar.setMax(85);
        scrimSeekBar.setProgress(bgScrimPercent);
        scrimSeekBar.setProgressTintList(ColorStateList.valueOf(colorAccent));
        scrimSeekBar.setThumbTintList(ColorStateList.valueOf(colorAccent));
        LinearLayout.LayoutParams sbLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        sbLp.topMargin = dp(6);
        scrimSeekBar.setLayoutParams(sbLp);
        scrimSeekBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                bgScrimPercent = progress;
                bgScrimValueTv.setText(progress + "%");
                applyScrimAlpha();
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
                getSharedPreferences(UI_PREFS_NAME, MODE_PRIVATE)
                        .edit()
                        .putInt(KEY_BG_SCRIM_PERCENT, bgScrimPercent)
                        .apply();
            }
        });
        bgScrimControlBox.addView(scrimSeekBar);

        card.addView(bgScrimControlBox);
        return card;
    }

    private File getBgImageFile() {
        return new File(getFilesDir(), BG_IMAGE_FILE_NAME);
    }

    private void launchImagePicker() {
        try {
            Intent intent = new Intent(MediaStore.ACTION_PICK_IMAGES);
            intent.setType("image/*");
            startActivityForResult(intent, REQ_PICK_BG_IMAGE);
        } catch (Throwable ignored) {
            try {
                Intent fallback = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                fallback.addCategory(Intent.CATEGORY_OPENABLE);
                fallback.setType("image/*");
                startActivityForResult(fallback, REQ_PICK_BG_IMAGE);
            } catch (Throwable e) {
                Toast.makeText(this, "无法打开系统相册", Toast.LENGTH_SHORT).show();
            }
        }
    }

    private void saveAndApplyBackground(Uri uri) {
        final DisplayMetrics dm = getResources().getDisplayMetrics();
        final int maxDim = Math.max(1920, Math.max(dm.widthPixels, dm.heightPixels));

        ioExecutor.execute(() -> {
            try {
                ImageDecoder.Source source = ImageDecoder.createSource(getContentResolver(), uri);
                Bitmap bitmap = ImageDecoder.decodeBitmap(source, (decoder, info, src) -> {
                    decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
                    int srcW = info.getSize().getWidth();
                    int srcH = info.getSize().getHeight();
                    if (srcW > maxDim || srcH > maxDim) {
                        float scale = (float) maxDim / Math.max(srcW, srcH);
                        decoder.setTargetSize(
                                Math.max(1, Math.round(srcW * scale)),
                                Math.max(1, Math.round(srcH * scale))
                        );
                    }
                });

                File targetFile = getBgImageFile();
                File tempFile = new File(getFilesDir(), BG_IMAGE_FILE_NAME + ".tmp");
                try (FileOutputStream fos = new FileOutputStream(tempFile)) {
                    bitmap.compress(Bitmap.CompressFormat.JPEG, 90, fos);
                    fos.flush();
                }
                if (targetFile.exists()) {
                    //noinspection ResultOfMethodCallIgnored
                    targetFile.delete();
                }
                if (!tempFile.renameTo(targetFile)) {
                    throw new IllegalStateException("重命名背景缓存文件失败");
                }

                runOnUiThread(() -> {
                    if (!isFinishing() && !isDestroyed()) {
                        bgImageView.setImageBitmap(bitmap);
                        updateBackgroundUiState(true);
                        Toast.makeText(this, "已更新背景图片", Toast.LENGTH_SHORT).show();
                    }
                });
            } catch (Throwable t) {
                runOnUiThread(() -> {
                    if (!isFinishing() && !isDestroyed()) {
                        Toast.makeText(this, "图片加载失败，请重试", Toast.LENGTH_SHORT).show();
                    }
                });
            }
        });
    }

    private void loadSavedBackgroundAsync() {
        File bgFile = getBgImageFile();
        if (!bgFile.exists()) {
            return;
        }
        ioExecutor.execute(() -> {
            try {
                Bitmap bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(bgFile));
                runOnUiThread(() -> {
                    if (!isFinishing() && !isDestroyed()) {
                        bgImageView.setImageBitmap(bitmap);
                        updateBackgroundUiState(true);
                    }
                });
            } catch (Throwable ignored) {
                runOnUiThread(() -> {
                    if (!isFinishing() && !isDestroyed()) {
                        updateBackgroundUiState(false);
                    }
                });
            }
        });
    }

    private void clearCustomBackground() {
        bgImageView.setImageDrawable(null);
        bgImageView.setRenderEffect(null);
        updateBackgroundUiState(false);
        ioExecutor.execute(() -> {
            File bgFile = getBgImageFile();
            if (bgFile.exists()) {
                //noinspection ResultOfMethodCallIgnored
                bgFile.delete();
            }
        });
        Toast.makeText(this, "已恢复默认背景", Toast.LENGTH_SHORT).show();
    }

    private void updateBackgroundUiState(boolean hasCustomBg) {
        bgImageView.setVisibility(hasCustomBg ? View.VISIBLE : View.GONE);
        bgScrimView.setVisibility(hasCustomBg ? View.VISIBLE : View.GONE);
        bgResetBtn.setVisibility(hasCustomBg ? View.VISIBLE : View.GONE);
        bgScrimControlBox.setVisibility(hasCustomBg ? View.VISIBLE : View.GONE);
        bgDescView.setText(hasCustomBg ? "已应用自定义相册背景" : "从相册选择图片作为自定义背景");
        applyBackgroundBlur();
        applyScrimAlpha();
        applyCardBackgrounds(hasCustomBg);
    }

    private void applyBackgroundBlur() {
        if (bgBlurRadius <= 0 || bgImageView.getVisibility() != View.VISIBLE) {
            bgImageView.setRenderEffect(null);
        } else {
            float radiusPx = Math.max(1f, dp(bgBlurRadius));
            bgImageView.setRenderEffect(
                    RenderEffect.createBlurEffect(radiusPx, radiusPx, Shader.TileMode.MIRROR));
        }
    }

    private void applyScrimAlpha() {
        int alpha = Math.round(bgScrimPercent * 2.55f);
        int baseColor = isDark ? 0x000000 : 0xFFFFFF;
        bgScrimView.setBackgroundColor(withAlpha(baseColor, alpha));
    }

    private void applyCardBackgrounds(boolean hasCustomBg) {
        int cardFill = hasCustomBg
                ? withAlpha(colorCard, isDark ? 0xD6 : 0xDE)
                : colorCard;
        int borderStroke = hasCustomBg
                ? withAlpha(colorBorder, isDark ? 0xB3 : 0xB3)
                : colorBorder;

        for (LinearLayout card : cardLayouts) {
            card.setBackground(createRoundedDrawable(cardFill, borderStroke, dp(1), dp(16)));
        }

        int inputFill = hasCustomBg
                ? withAlpha(colorInputBg, isDark ? 0xB3 : 0xCC)
                : colorInputBg;
        for (SlotRow row : slotRows) {
            row.inputBox.setBackground(createRoundedDrawable(inputFill, borderStroke, dp(1), dp(12)));
        }

        if (hasCustomBg) {
            headerBox.setBackground(createRoundedDrawable(cardFill, borderStroke, dp(1), dp(16)));
            headerBox.setPadding(dp(16), dp(14), dp(16), dp(14));
            ((LinearLayout.LayoutParams) headerBox.getLayoutParams()).bottomMargin = dp(12);

            footerView.setBackground(createRoundedDrawable(cardFill, borderStroke, dp(1), dp(14)));
            footerView.setPadding(dp(14), dp(12), dp(14), dp(12));
        } else {
            headerBox.setBackground(null);
            headerBox.setPadding(0, dp(4), 0, dp(4));
            ((LinearLayout.LayoutParams) headerBox.getLayoutParams()).bottomMargin = dp(16);

            footerView.setBackground(null);
            footerView.setPadding(dp(4), dp(4), dp(4), 0);
        }
    }

    private int withAlpha(int color, int alpha) {
        return (color & 0x00FFFFFF) | ((alpha & 0xFF) << 24);
    }

    private View buildAboutCard() {
        LinearLayout card = createCardLayout();
        card.setOrientation(LinearLayout.VERTICAL);

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);

        TextView title = new TextView(this);
        title.setText("关于模块");
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        title.setTypeface(title.getTypeface(), Typeface.BOLD);
        title.setTextColor(colorTextPrimary);
        header.addView(title);

        TextView versionBadge = new TextView(this);
        versionBadge.setText(getAppVersionName());
        versionBadge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        versionBadge.setTextColor(colorTextSecondary);
        versionBadge.setBackground(createRoundedDrawable(colorInputBg, colorBorder, dp(1), dp(6)));
        versionBadge.setPadding(dp(8), dp(4), dp(8), dp(4));
        LinearLayout.LayoutParams verLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        verLp.leftMargin = dp(8);
        versionBadge.setLayoutParams(verLp);
        header.addView(versionBadge);

        card.addView(header);

        TextView meta = new TextView(this);
        meta.setText("开发者：猫薄荷与风 · MikotoNetwork\n开源协议：Apache 2.0\n内置字体：Noto Sans SC (SIL OFL 1.1)");
        meta.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        meta.setLineSpacing(dp(4), 1f);
        meta.setTextColor(colorTextSecondary);
        meta.setPadding(0, dp(8), 0, dp(12));
        card.addView(meta);

        View divider = new View(this);
        divider.setBackgroundColor(colorBorder);
        LinearLayout.LayoutParams divLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(1));
        divLp.bottomMargin = dp(6);
        divider.setLayoutParams(divLp);
        card.addView(divider);

        card.addView(createLinkRow("项目主页", "sim.ltingyuanfang.cn ↗", HOMEPAGE_URL));
        card.addView(createLinkRow("GitHub 仓库", "SIMUnlockMoudle ↗", GITHUB_URL));

        return card;
    }

    private View createLinkRow(String label, String displayUrl, String targetUrl) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(6), dp(10), dp(6), dp(10));
        row.setBackground(createItemRippleDrawable(dp(10)));
        row.setClickable(true);
        row.setFocusable(true);
        row.setOnClickListener(v -> openUrl(targetUrl));

        TextView labelTv = new TextView(this);
        labelTv.setText(label);
        labelTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        labelTv.setTextColor(colorTextPrimary);
        labelTv.setSingleLine(true);
        row.addView(labelTv, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        TextView urlTv = new TextView(this);
        urlTv.setText(displayUrl);
        urlTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        urlTv.setTextColor(colorAccent);
        urlTv.setSingleLine(true);
        urlTv.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        urlTv.setGravity(Gravity.END);
        LinearLayout.LayoutParams urlLp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        urlLp.leftMargin = dp(12);
        row.addView(urlTv, urlLp);

        return row;
    }

    private void openUrl(String url) {
        try {
            Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
            startActivity(intent);
        } catch (Throwable t) {
            Toast.makeText(this, "无法打开链接：" + url, Toast.LENGTH_SHORT).show();
        }
    }

    @SuppressWarnings("deprecation")
    private String getAppVersionName() {
        try {
            PackageInfo info = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                    ? getPackageManager().getPackageInfo(getPackageName(), PackageManager.PackageInfoFlags.of(0))
                    : getPackageManager().getPackageInfo(getPackageName(), 0);
            if (info != null && info.versionName != null && !info.versionName.isEmpty()) {
                return "v" + info.versionName;
            }
        } catch (Throwable ignored) {
        }
        return "v1.0";
    }

    private boolean isLauncherIconHidden() {
        try {
            ComponentName alias = new ComponentName(this, LAUNCHER_ALIAS_CLASS);
            int state = getPackageManager().getComponentEnabledSetting(alias);
            return state == PackageManager.COMPONENT_ENABLED_STATE_DISABLED;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private boolean setLauncherIconHidden(boolean hidden) {
        try {
            ComponentName alias = new ComponentName(this, LAUNCHER_ALIAS_CLASS);
            int newState = hidden
                    ? PackageManager.COMPONENT_ENABLED_STATE_DISABLED
                    : PackageManager.COMPONENT_ENABLED_STATE_ENABLED;
            getPackageManager().setComponentEnabledSetting(
                    alias, newState, PackageManager.DONT_KILL_APP);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private void updateFrameworkStatus(boolean active) {
        try {
            if (active && xposedService != null) {
                statusDot.setBackground(createCircleDrawable(colorSuccess));
                statusTitle.setText("模块已激活");
                String info = "API " + xposedService.getApiVersion() + " · 检测到 " + slotRows.size() + " 个卡槽";
                try {
                    String fwName = xposedService.getFrameworkName();
                    if (fwName != null && !fwName.isEmpty()) {
                        info = fwName + " · " + info;
                    }
                } catch (Throwable ignored) {
                }
                statusSubtitle.setText(info);
                saveButton.setEnabled(true);
                saveButton.setAlpha(1f);
            } else {
                statusDot.setBackground(createCircleDrawable(colorWarning));
                statusTitle.setText("模块未激活");
                statusSubtitle.setText("请在 LSPosed 管理器中启用本模块并勾选「系统界面」");
                saveButton.setEnabled(false);
                saveButton.setAlpha(0.55f);
            }
        } catch (Throwable ignored) {
        }
    }

    private void refreshSlotBadges() {
        if (xposedService == null) {
            return;
        }
        try {
            SharedPreferences prefs = xposedService.getRemotePreferences("sim_unlock");
            for (SlotRow row : slotRows) {
                String cipher = prefs.getString("pin_enc_slot_" + row.slotIndex, null);
                boolean valid = cipher != null && cipher.startsWith(PinCrypto.V2_PREFIX);
                boolean legacy = cipher != null && !cipher.isEmpty() && !valid;

                row.configured = valid;

                if (legacy) {
                    row.badge.setText("旧版需重存");
                    row.badge.setTextColor(colorWarning);
                    row.badge.setBackground(createRoundedDrawable(
                            withAlpha(colorWarning, isDark ? 0x26 : 0x1A),
                            Color.TRANSPARENT, 0, dp(6)));
                    row.clearBtn.setVisibility(View.VISIBLE);
                    row.input.setHint("旧版密文已失效，请输入 PIN 重新保存");
                } else {
                    styleBadge(row.badge, valid);
                    row.clearBtn.setVisibility(valid ? View.VISIBLE : View.GONE);
                    row.input.setHint(valid
                            ? "已加密保护（输入新 PIN 可覆盖）"
                            : "输入 4-8 位 PIN 码（留空跳过）");
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private void styleBadge(TextView badge, boolean configured) {
        if (configured) {
            badge.setText("已加密保存");
            badge.setTextColor(colorSuccess);
            badge.setBackground(createRoundedDrawable(colorSuccessBg, Color.TRANSPARENT, 0, dp(6)));
        } else {
            badge.setText("未配置");
            badge.setTextColor(colorTextSecondary);
            badge.setBackground(createRoundedDrawable(colorInputBg, colorBorder, dp(1), dp(6)));
        }
    }

    private void clearSlotPin(int slotIndex) {
        if (xposedService == null) {
            return;
        }
        try {
            SharedPreferences prefs = xposedService.getRemotePreferences("sim_unlock");
            prefs.edit().remove("pin_enc_slot_" + slotIndex).apply();
            for (SlotRow row : slotRows) {
                if (row.slotIndex == slotIndex) {
                    row.input.setText("");
                    break;
                }
            }
            refreshSlotBadges();
            Toast.makeText(this, "已清除 SIM " + (slotIndex + 1) + " 配置", Toast.LENGTH_SHORT).show();
        } catch (Throwable t) {
            Toast.makeText(this, "清除失败", Toast.LENGTH_SHORT).show();
        }
    }

    private void savePins() {
        final XposedService service = xposedService;
        if (service == null) {
            Toast.makeText(this, "模块未激活", Toast.LENGTH_SHORT).show();
            return;
        }

        final List<Integer> slotIndices = new ArrayList<>();
        final List<String> pins = new ArrayList<>();

        for (SlotRow row : slotRows) {
            String pin = row.input.getText().toString().trim();
            if (pin.isEmpty()) {
                continue;
            }
            if (pin.length() < 4 || pin.length() > 8) {
                Toast.makeText(
                        this,
                        "SIM " + (row.slotIndex + 1) + " PIN 长度应为 4-8 位",
                        Toast.LENGTH_SHORT
                ).show();
                return;
            }
            slotIndices.add(row.slotIndex);
            pins.add(pin);
        }

        if (pins.isEmpty()) {
            Toast.makeText(this, "未输入新的 PIN 码", Toast.LENGTH_SHORT).show();
            return;
        }

        final String token = ensureControlToken();
        if (token == null) {
            Toast.makeText(this, "无法初始化控制令牌", Toast.LENGTH_SHORT).show();
            return;
        }

        saveButton.setEnabled(false);
        saveButton.setAlpha(0.55f);

        Runnable doEncrypt = () -> ioExecutor.execute(() -> {
            try {
                IPinCryptoService svc = cryptoService;
                if (svc == null) {
                    throw new IllegalStateException("AIDL 服务未绑定");
                }

                SharedPreferences prefs = service.getRemotePreferences("sim_unlock");
                SharedPreferences.Editor editor = prefs.edit();
                int updated = 0;

                for (int i = 0; i < slotIndices.size(); i++) {
                    int slot = slotIndices.get(i);
                    String pin = pins.get(i);
                    String cipher = svc.encryptPin(token, slot, pin);
                    if (cipher == null || !cipher.startsWith(PinCrypto.V2_PREFIX)) {
                        throw new IllegalStateException("加密返回格式无效");
                    }
                    editor.putString("pin_enc_slot_" + slot, cipher);
                    updated++;
                }
                editor.commit();

                final int finalUpdated = updated;
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) {
                        return;
                    }
                    for (SlotRow row : slotRows) {
                        if (slotIndices.contains(row.slotIndex)) {
                            row.input.setText("");
                        }
                    }
                    refreshSlotBadges();
                    updateFrameworkStatus(xposedService != null);
                    Toast.makeText(
                            MainActivity.this,
                            "已加密保存（共更新 " + finalUpdated + " 张卡）",
                            Toast.LENGTH_SHORT
                    ).show();
                });
            } catch (Throwable t) {
                cryptoService = null;
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) {
                        return;
                    }
                    updateFrameworkStatus(xposedService != null);
                    Toast.makeText(
                            MainActivity.this,
                            "加密保存失败：" + (t.getMessage() != null
                                    ? t.getMessage()
                                    : t.getClass().getSimpleName()),
                            Toast.LENGTH_LONG
                    ).show();
                });
            }
        });

        if (cryptoService != null) {
            doEncrypt.run();
        } else {
            requestCryptoService(doEncrypt, () -> runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) {
                    return;
                }
                updateFrameworkStatus(xposedService != null);
                Toast.makeText(
                        MainActivity.this,
                        "连接 SystemUI 加密服务超时，请确认模块已激活并勾选「系统界面」",
                        Toast.LENGTH_LONG
                ).show();
            }));
        }
    }

    private int detectSlotCount() {
        try {
            TelephonyManager tm = getSystemService(TelephonyManager.class);
            if (tm == null) {
                return 1;
            }
            int count = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
                    ? tm.getActiveModemCount()
                    : tm.getPhoneCount();
            return Math.max(1, count);
        } catch (Throwable ignored) {
            return 1;
        }
    }

    private LinearLayout createCardLayout() {
        LinearLayout card = new LinearLayout(this);
        card.setBackground(createRoundedDrawable(colorCard, colorBorder, dp(1), dp(16)));
        card.setPadding(dp(16), dp(16), dp(16), dp(16));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(12);
        card.setLayoutParams(lp);
        cardLayouts.add(card);
        return card;
    }

    private GradientDrawable createRoundedDrawable(int fillColor, int strokeColor, int strokeWidth, int radiusPx) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fillColor);
        d.setCornerRadius(radiusPx);
        if (strokeWidth > 0) {
            d.setStroke(strokeWidth, strokeColor);
        }
        return d;
    }

    private GradientDrawable createCircleDrawable(int color) {
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.OVAL);
        d.setColor(color);
        return d;
    }

    private RippleDrawable createRippleDrawable(int fillColor, int radiusPx) {
        GradientDrawable content = createRoundedDrawable(fillColor, Color.TRANSPARENT, 0, radiusPx);
        return new RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), content, content);
    }

    private RippleDrawable createItemRippleDrawable(int radiusPx) {
        int rippleColor = isDark ? 0x1AFFFFFF : 0x14000000;
        GradientDrawable mask = createRoundedDrawable(Color.WHITE, Color.TRANSPARENT, 0, radiusPx);
        return new RippleDrawable(ColorStateList.valueOf(rippleColor), null, mask);
    }

    private int dp(int value) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, value, getResources().getDisplayMetrics()));
    }

    private static final class SlotRow {
        final int slotIndex;
        final LinearLayout inputBox;
        final EditText input;
        final TextView badge;
        final TextView clearBtn;
        boolean configured;

        SlotRow(int slotIndex, LinearLayout inputBox, EditText input, TextView badge, TextView clearBtn) {
            this.slotIndex = slotIndex;
            this.inputBox = inputBox;
            this.input = input;
            this.badge = badge;
            this.clearBtn = clearBtn;
        }
    }
}