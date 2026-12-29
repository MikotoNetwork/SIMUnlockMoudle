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

import android.content.ComponentName;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.ImageDecoder;
import android.graphics.RenderEffect;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.ResultReceiver;
import android.provider.MediaStore;
import android.telephony.TelephonyManager;
import android.text.Editable;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;
import androidx.core.widget.NestedScrollView;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.chip.Chip;
import com.google.android.material.color.DynamicColors;
import com.google.android.material.divider.MaterialDivider;
import com.google.android.material.materialswitch.MaterialSwitch;
import com.google.android.material.slider.Slider;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;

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
 * 模块配置主界面（Material Design 3 / Material You + 内置文泉微米黑）
 * @author 猫薄荷与风
 *
 * @version 2.0
 * @see androidx.appcompat.app.AppCompatActivity
 * @since 2.0
 *
 */
public class MainActivity extends AppCompatActivity {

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

    private static final int BADGE_UNCONFIGURED = 0;
    private static final int BADGE_CONFIGURED = 1;
    private static final int BADGE_LEGACY = 2;

    private final ExecutorService ioExecutor = Executors.newSingleThreadExecutor();
    private final List<SlotRow> slotRows = new ArrayList<>();
    private final List<MaterialCardView> cardLayouts = new ArrayList<>();

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private String controlToken;
    private IPinCryptoService cryptoService;

    private XposedService xposedService;
    private Typeface appFont;
    private Typeface monoFont;

    private LinearLayout headerBox;
    private View statusDot;
    private TextView statusTitle;
    private TextView statusSubtitle;
    private MaterialButton saveButton;
    private TextView footerView;

    private ImageView bgImageView;
    private View bgScrimView;
    private TextView bgDescView;
    private MaterialButton bgResetBtn;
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
    private int colorOnPrimary;
    private int colorSuccess;
    private int colorSuccessBg;
    private int colorWarning;
    private int colorDanger;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        // Android 12+ Material You 动态取色
        DynamicColors.applyToActivityIfAvailable(this);
        super.onCreate(savedInstanceState);

        initThemeColors();
        // TODO ⚠️ 警告 这地方引用的实际字体为文泉微米黑，只是res/fonts下的xml并未改名 而是直接引向了温泉微米黑！
        appFont = getResources().getFont(R.font.noto_sans_sc);
        monoFont = getResources().getFont(R.font.noto_sans_sc);

        SharedPreferences uiPrefs = getSharedPreferences(UI_PREFS_NAME, MODE_PRIVATE);
        bgScrimPercent = uiPrefs.getInt(KEY_BG_SCRIM_PERCENT, DEFAULT_BG_SCRIM_PERCENT);
        bgBlurRadius = uiPrefs.getInt(KEY_BG_BLUR_RADIUS, DEFAULT_BG_BLUR_RADIUS);

        if (getSupportActionBar() != null) {
            getSupportActionBar().hide();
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

    private int resolveThemeColor(int attrRes, int fallback) {
        TypedValue tv = new TypedValue();
        if (getTheme().resolveAttribute(attrRes, tv, true)) {
            if (tv.type >= TypedValue.TYPE_FIRST_COLOR_INT
                    && tv.type <= TypedValue.TYPE_LAST_COLOR_INT) {
                return tv.data;
            }
            if (tv.resourceId != 0) {
                return ContextCompat.getColor(this, tv.resourceId);
            }
        }
        return fallback;
    }

    private void initThemeColors() {
        int nightMode = getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
        isDark = (nightMode == Configuration.UI_MODE_NIGHT_YES);

        colorBg = resolveThemeColor(
                com.google.android.material.R.attr.colorSurface,
                isDark ? 0xFF131318 : 0xFFFEF7FF
        );
        colorCard = resolveThemeColor(
                com.google.android.material.R.attr.colorSurfaceContainer,
                isDark ? 0xFF1D1B20 : 0xFFF7F2FA
        );
        colorInputBg = resolveThemeColor(
                com.google.android.material.R.attr.colorSurfaceContainerHighest,
                isDark ? 0xFF2B2930 : 0xFFECE6F0
        );
        colorBorder = resolveThemeColor(
                com.google.android.material.R.attr.colorOutlineVariant,
                isDark ? 0xFF49454F : 0xFFCAC4D0
        );
        colorTextPrimary = resolveThemeColor(
                com.google.android.material.R.attr.colorOnSurface,
                isDark ? 0xFFE6E0E9 : 0xFF1D1B20
        );
        colorTextSecondary = resolveThemeColor(
                com.google.android.material.R.attr.colorOnSurfaceVariant,
                isDark ? 0xFFCAC4D0 : 0xFF49454F
        );
        colorAccent = resolveThemeColor(
                com.google.android.material.R.attr.colorPrimary,
                isDark ? 0xFFD0BCFF : 0xFF6750A4
        );
        colorOnPrimary = resolveThemeColor(
                com.google.android.material.R.attr.colorOnPrimary,
                isDark ? 0xFF381E72 : 0xFFFFFFFF
        );
        colorDanger = resolveThemeColor(
                com.google.android.material.R.attr.colorError,
                isDark ? 0xFFF2B8B5 : 0xFFB3261E
        );

        colorSuccess = isDark ? 0xFF6DD58C : 0xFF146C2E;
        colorSuccessBg = withAlpha(colorSuccess, isDark ? 0x26 : 0x1A);
        colorWarning = isDark ? 0xFFF8C974 : 0xFF8F5000;
    }

    private void setupSystemBars() {
        try {
            Window window = getWindow();
            if (window == null) {
                return;
            }
            WindowCompat.setDecorFitsSystemWindows(window, false);
            window.setStatusBarColor(Color.TRANSPARENT);
            window.setNavigationBarColor(Color.TRANSPARENT);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                window.setNavigationBarContrastEnforced(false);
            }
            WindowInsetsControllerCompat controller =
                    WindowCompat.getInsetsController(window, window.getDecorView());
            if (controller != null) {
                controller.setAppearanceLightStatusBars(!isDark);
                controller.setAppearanceLightNavigationBars(!isDark);
            }
        } catch (Throwable ignored) {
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

        NestedScrollView scrollView = new NestedScrollView(this);
        scrollView.setBackgroundColor(Color.TRANSPARENT);
        scrollView.setFillViewport(true);
        scrollView.setClipToPadding(false);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        final int basePadH = dp(16);
        final int basePadTop = dp(20);
        final int basePadBottom = dp(28);
        root.setPadding(basePadH, basePadTop, basePadH, basePadBottom);
        ViewCompat.setOnApplyWindowInsetsListener(root, (v, insets) -> {
            Insets sysBars = insets.getInsets(WindowInsetsCompat.Type.systemBars());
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
        title.setText(R.string.app_name);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 28);
        title.setTypeface(appFont, Typeface.BOLD);
        title.setTextColor(colorTextPrimary);
        headerBox.addView(title);

        TextView subtitle = new TextView(this);
        subtitle.setText(R.string.module_description);
        subtitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        subtitle.setTypeface(appFont);
        subtitle.setTextColor(colorTextSecondary);
        subtitle.setPadding(0, dp(6), 0, 0);
        headerBox.addView(subtitle);
        root.addView(headerBox);

        root.addView(buildStatusCard());

        int slotCount = detectSlotCount();
        for (int slot = 0; slot < slotCount; slot++) {
            root.addView(buildSlotCard(slot));
        }

        saveButton = new MaterialButton(this);
        saveButton.setText(R.string.encrypted_bt);
        saveButton.setAllCaps(false);
        saveButton.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        saveButton.setTypeface(appFont, Typeface.BOLD);
        saveButton.setTextColor(colorOnPrimary);
        saveButton.setBackgroundTintList(ColorStateList.valueOf(colorAccent));
        saveButton.setCornerRadius(dp(16));
        saveButton.setGravity(Gravity.CENTER);
        saveButton.setInsetTop(0);
        saveButton.setInsetBottom(0);
        saveButton.setPadding(dp(16), 0, dp(16), 0);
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
        footerView.setText(R.string.enc_tips);
        footerView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        footerView.setTypeface(appFont);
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

    private MaterialCardView createCardLayout() {
        MaterialCardView card = new MaterialCardView(this);
        card.setCardBackgroundColor(colorCard);
        card.setStrokeColor(colorBorder);
        card.setStrokeWidth(dp(1));
        card.setRadius(dp(16));
        card.setCardElevation(0f);
        card.setContentPadding(dp(16), dp(16), dp(16), dp(16));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(12);
        card.setLayoutParams(lp);
        cardLayouts.add(card);
        return card;
    }

    private Chip createCompactChip(String text) {
        Chip chip = new Chip(this);
        chip.setEnsureMinTouchTargetSize(false);
        chip.setCheckable(false);
        chip.setClickable(false);
        chip.setFocusable(false);
        chip.setText(text);
        chip.setTypeface(appFont);
        chip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        chip.setChipMinHeight(dp(24));
        chip.setTextStartPadding(dp(8));
        chip.setTextEndPadding(dp(8));
        chip.setChipStartPadding(0);
        chip.setChipEndPadding(0);
        chip.setChipIconVisible(false);
        chip.setCloseIconVisible(false);
        chip.setChipStrokeWidth(dp(1));
        return chip;
    }

    private View buildStatusCard() {
        MaterialCardView card = createCardLayout();

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);

        statusDot = new View(this);
        LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams(dp(10), dp(10));
        dotLp.rightMargin = dp(12);
        dotLp.gravity = Gravity.CENTER_VERTICAL;
        statusDot.setLayoutParams(dotLp);
        row.addView(statusDot);

        LinearLayout textBox = new LinearLayout(this);
        textBox.setOrientation(LinearLayout.VERTICAL);

        statusTitle = new TextView(this);
        statusTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        statusTitle.setTypeface(appFont, Typeface.BOLD);
        statusTitle.setTextColor(colorTextPrimary);
        textBox.addView(statusTitle);

        statusSubtitle = new TextView(this);
        statusSubtitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        statusSubtitle.setTypeface(monoFont);
        statusSubtitle.setTextColor(colorTextSecondary);
        statusSubtitle.setPadding(0, dp(4), 0, 0);
        textBox.addView(statusSubtitle);

        row.addView(textBox);
        card.addView(row, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT));
        return card;
    }

    private View buildSlotCard(int slotIndex) {
        MaterialCardView card = createCardLayout();
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setMinimumHeight(dp(32));

        TextView label = new TextView(this);
        label.setText("SIM " + (slotIndex + 1));
        label.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        label.setTypeface(monoFont, Typeface.BOLD);
        label.setTextColor(colorTextPrimary);
        LinearLayout.LayoutParams labelLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        labelLp.gravity = Gravity.CENTER_VERTICAL;
        header.addView(label, labelLp);

        Chip badge = createCompactChip(getString(R.string.not_configured));
        LinearLayout.LayoutParams badgeLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        badgeLp.leftMargin = dp(8);
        badgeLp.gravity = Gravity.CENTER_VERTICAL;
        header.addView(badge, badgeLp);

        View spacer = new View(this);
        header.addView(spacer, new LinearLayout.LayoutParams(0, 1, 1f));

        MaterialButton clearBtn = new MaterialButton(
                this, null, com.google.android.material.R.attr.borderlessButtonStyle);
        clearBtn.setText(R.string.clean);
        clearBtn.setAllCaps(false);
        clearBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        clearBtn.setTypeface(appFont);
        clearBtn.setTextColor(colorDanger);
        clearBtn.setInsetTop(0);
        clearBtn.setInsetBottom(0);
        clearBtn.setMinWidth(0);
        clearBtn.setMinHeight(dp(32));
        clearBtn.setPadding(dp(8), 0, dp(8), 0);
        clearBtn.setGravity(Gravity.CENTER);
        clearBtn.setVisibility(View.GONE);
        clearBtn.setOnClickListener(v -> clearSlotPin(slotIndex));
        LinearLayout.LayoutParams clearLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, dp(32));
        clearLp.gravity = Gravity.CENTER_VERTICAL;
        header.addView(clearBtn, clearLp);

        content.addView(header);

        TextInputLayout inputLayout = new TextInputLayout(this);
        inputLayout.setBoxBackgroundMode(TextInputLayout.BOX_BACKGROUND_OUTLINE);
        inputLayout.setBoxCornerRadii(dp(12), dp(12), dp(12), dp(12));
        inputLayout.setHint(R.string.edit_hint);
        inputLayout.setEndIconMode(TextInputLayout.END_ICON_PASSWORD_TOGGLE);
        inputLayout.setBoxBackgroundColor(colorInputBg);
        inputLayout.setTypeface(appFont);
        LinearLayout.LayoutParams boxLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        boxLp.topMargin = dp(12);
        inputLayout.setLayoutParams(boxLp);

        TextInputEditText input = new TextInputEditText(inputLayout.getContext());
        // PIN 输入框使用等宽微米黑，确保明文显示时 1 / l / I 可区分
        input.setTypeface(monoFont);
        input.setTextColor(colorTextPrimary);
        input.setHintTextColor(colorTextSecondary);
        input.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        input.setSingleLine(true);
        input.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_PASSWORD);
        input.setFilters(new InputFilter[]{
                new InputFilter.LengthFilter(8),
                (source, start, end, dest, dstart, dend) -> {
                    for (int i = start; i < end; i++) {
                        if (!Character.isDigit(source.charAt(i))) {
                            return "";
                        }
                    }
                    return null;
                }
        });
        input.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                inputLayout.setError(null);
            }
        });
        inputLayout.addView(input, new TextInputLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        content.addView(inputLayout);
        slotRows.add(new SlotRow(slotIndex, inputLayout, input, badge, clearBtn));
        styleBadge(badge, BADGE_UNCONFIGURED);

        card.addView(content, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT));
        return card;
    }

    private View buildLauncherIconCard() {
        MaterialCardView card = createCardLayout();
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout textBox = new LinearLayout(this);
        textBox.setOrientation(LinearLayout.VERTICAL);

        TextView title = new TextView(this);
        title.setText(R.string.hide_desktop_icons);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        title.setTypeface(appFont, Typeface.BOLD);
        title.setTextColor(colorTextPrimary);
        textBox.addView(title);

        TextView desc = new TextView(this);
        desc.setText(R.string.hide_tips);
        desc.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        desc.setTypeface(appFont);
        desc.setLineSpacing(dp(3), 1f);
        desc.setTextColor(colorTextSecondary);
        desc.setPadding(0, dp(4), dp(12), 0);
        textBox.addView(desc);

        row.addView(textBox, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        MaterialSwitch hideSwitch = new MaterialSwitch(this);
        hideSwitch.setTypeface(appFont);
        hideSwitch.setChecked(isLauncherIconHidden());
        hideSwitch.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (!setLauncherIconHidden(isChecked)) {
                buttonView.setChecked(!isChecked);
                Toast.makeText(this, R.string.switch_failed, Toast.LENGTH_LONG).show();
            } else {
                Toast.makeText(
                        this,
<<<<<<< HEAD
                        isChecked ? getString(R.string.desktop_icons_have_been_hidden)
=======
                        isChecked
                                ? getString(R.string.desktop_icons_have_been_hidden)
>>>>>>> 46c88c7420de6e60e2130e4dd440823c01a96cf2
                                : getString(R.string.desktop_icons_have_been_restored),
                        Toast.LENGTH_SHORT
                ).show();
            }
        });
        row.addView(hideSwitch);

        card.addView(row, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT));
        return card;
    }

    private View buildBackgroundCard() {
        MaterialCardView card = createCardLayout();
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);

        LinearLayout topRow = new LinearLayout(this);
        topRow.setOrientation(LinearLayout.HORIZONTAL);
        topRow.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout textBox = new LinearLayout(this);
        textBox.setOrientation(LinearLayout.VERTICAL);

        TextView title = new TextView(this);
        title.setText(R.string.page_background_image);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        title.setTypeface(appFont, Typeface.BOLD);
        title.setTextColor(colorTextPrimary);
        textBox.addView(title);

        bgDescView = new TextView(this);
        bgDescView.setText(R.string.Select_a_picture_from_the_photo_album_as_a_custom_background);
        bgDescView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        bgDescView.setTypeface(appFont);
        bgDescView.setTextColor(colorTextSecondary);
        bgDescView.setPadding(0, dp(4), dp(8), 0);
        textBox.addView(bgDescView);

        topRow.addView(textBox, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        bgResetBtn = new MaterialButton(
                this, null, com.google.android.material.R.attr.borderlessButtonStyle);
        bgResetBtn.setText(R.string.restore_defaults);
        bgResetBtn.setAllCaps(false);
        bgResetBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        bgResetBtn.setTypeface(appFont);
        bgResetBtn.setTextColor(colorDanger);
        bgResetBtn.setInsetTop(0);
        bgResetBtn.setInsetBottom(0);
        bgResetBtn.setMinWidth(0);
        bgResetBtn.setMinHeight(dp(36));
        bgResetBtn.setPadding(dp(8), 0, dp(8), 0);
        bgResetBtn.setGravity(Gravity.CENTER);
        bgResetBtn.setVisibility(View.GONE);
        bgResetBtn.setOnClickListener(v -> clearCustomBackground());
        topRow.addView(bgResetBtn);

        MaterialButton pickBtn = new MaterialButton(
                this, null, com.google.android.material.R.attr.borderlessButtonStyle);
        pickBtn.setText(R.string.select_image);
        pickBtn.setAllCaps(false);
        pickBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        pickBtn.setTypeface(appFont, Typeface.BOLD);
        pickBtn.setTextColor(colorAccent);
        pickBtn.setInsetTop(0);
        pickBtn.setInsetBottom(0);
        pickBtn.setMinWidth(0);
        pickBtn.setMinHeight(dp(36));
        pickBtn.setPadding(dp(8), 0, dp(8), 0);
        pickBtn.setGravity(Gravity.CENTER);
        pickBtn.setOnClickListener(v -> launchImagePicker());
        topRow.addView(pickBtn);

        content.addView(topRow);

        bgScrimControlBox = new LinearLayout(this);
        bgScrimControlBox.setOrientation(LinearLayout.VERTICAL);
        bgScrimControlBox.setVisibility(View.GONE);
        LinearLayout.LayoutParams scrimBoxLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        scrimBoxLp.topMargin = dp(12);
        bgScrimControlBox.setLayoutParams(scrimBoxLp);

        MaterialDivider divider = new MaterialDivider(this);
        divider.setDividerColor(colorBorder);
        divider.setDividerInsetStart(0);
        divider.setDividerInsetEnd(0);
        LinearLayout.LayoutParams divLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        divLp.bottomMargin = dp(10);
        divider.setLayoutParams(divLp);
        bgScrimControlBox.addView(divider);

        LinearLayout blurLabelRow = new LinearLayout(this);
        blurLabelRow.setOrientation(LinearLayout.HORIZONTAL);
        blurLabelRow.setGravity(Gravity.CENTER_VERTICAL);

        TextView blurLabel = new TextView(this);
        blurLabel.setText(R.string.background_blur_level);
        blurLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        blurLabel.setTypeface(appFont);
        blurLabel.setTextColor(colorTextSecondary);
        blurLabelRow.addView(blurLabel, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        bgBlurValueTv = new TextView(this);
        bgBlurValueTv.setText(bgBlurRadius == 0 ? getString(R.string.close) : (bgBlurRadius + " dp"));
        bgBlurValueTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        bgBlurValueTv.setTypeface(monoFont);
        bgBlurValueTv.setTextColor(colorTextPrimary);
        blurLabelRow.addView(bgBlurValueTv);
        bgScrimControlBox.addView(blurLabelRow);

        Slider blurSlider = new Slider(this);
        blurSlider.setValueFrom(0f);
        blurSlider.setValueTo(25f);
        blurSlider.setStepSize(1f);
        blurSlider.setValue(bgBlurRadius);
        blurSlider.setTickVisible(false);
        blurSlider.addOnChangeListener((slider, value, fromUser) -> {
            bgBlurRadius = Math.round(value);
            bgBlurValueTv.setText(bgBlurRadius == 0 ? getString(R.string.close) : (bgBlurRadius + " dp"));
            applyBackgroundBlur();
        });
        blurSlider.addOnSliderTouchListener(new Slider.OnSliderTouchListener() {
            @Override
            public void onStartTrackingTouch(@NonNull Slider slider) {
            }

            @Override
            public void onStopTrackingTouch(@NonNull Slider slider) {
                getSharedPreferences(UI_PREFS_NAME, MODE_PRIVATE)
                        .edit()
                        .putInt(KEY_BG_BLUR_RADIUS, bgBlurRadius)
                        .apply();
            }
        });
        bgScrimControlBox.addView(blurSlider);

        LinearLayout scrimLabelRow = new LinearLayout(this);
        scrimLabelRow.setOrientation(LinearLayout.HORIZONTAL);
        scrimLabelRow.setGravity(Gravity.CENTER_VERTICAL);

        TextView scrimLabel = new TextView(this);
        scrimLabel.setText(R.string.background_mask_opacity);
        scrimLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        scrimLabel.setTypeface(appFont);
        scrimLabel.setTextColor(colorTextSecondary);
        scrimLabelRow.addView(scrimLabel, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        bgScrimValueTv = new TextView(this);
        bgScrimValueTv.setText(bgScrimPercent + "%");
        bgScrimValueTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        bgScrimValueTv.setTypeface(monoFont);
        bgScrimValueTv.setTextColor(colorTextPrimary);
        scrimLabelRow.addView(bgScrimValueTv);
        bgScrimControlBox.addView(scrimLabelRow);

        Slider scrimSlider = new Slider(this);
        scrimSlider.setValueFrom(0f);
        scrimSlider.setValueTo(85f);
        scrimSlider.setStepSize(1f);
        scrimSlider.setValue(bgScrimPercent);
        scrimSlider.setTickVisible(false);
        scrimSlider.addOnChangeListener((slider, value, fromUser) -> {
            bgScrimPercent = Math.round(value);
            bgScrimValueTv.setText(bgScrimPercent + "%");
            applyScrimAlpha();
        });
        scrimSlider.addOnSliderTouchListener(new Slider.OnSliderTouchListener() {
            @Override
            public void onStartTrackingTouch(@NonNull Slider slider) {
            }

            @Override
            public void onStopTrackingTouch(@NonNull Slider slider) {
                getSharedPreferences(UI_PREFS_NAME, MODE_PRIVATE)
                        .edit()
                        .putInt(KEY_BG_SCRIM_PERCENT, bgScrimPercent)
                        .apply();
            }
        });
        bgScrimControlBox.addView(scrimSlider);

        content.addView(bgScrimControlBox);
        card.addView(content, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT));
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
                Toast.makeText(this, R.string.unable_to_open_the_system_photo_album, Toast.LENGTH_SHORT).show();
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
                    throw new IllegalStateException(getString(R.string.failed_to_rename_background_cache_file));
                }

                runOnUiThread(() -> {
                    if (!isFinishing() && !isDestroyed()) {
                        bgImageView.setImageBitmap(bitmap);
                        updateBackgroundUiState(true);
                        Toast.makeText(this, R.string.background_image_has_been_updated, Toast.LENGTH_SHORT).show();
                    }
                });
            } catch (Throwable t) {
                runOnUiThread(() -> {
                    if (!isFinishing() && !isDestroyed()) {
                        Toast.makeText(this, R.string.image_failed_to_load_please_try_again, Toast.LENGTH_SHORT).show();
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
        Toast.makeText(this, R.string.the_default_background_has_been_restored, Toast.LENGTH_SHORT).show();
    }

    private void updateBackgroundUiState(boolean hasCustomBg) {
        bgImageView.setVisibility(hasCustomBg ? View.VISIBLE : View.GONE);
        bgScrimView.setVisibility(hasCustomBg ? View.VISIBLE : View.GONE);
        bgResetBtn.setVisibility(hasCustomBg ? View.VISIBLE : View.GONE);
        bgScrimControlBox.setVisibility(hasCustomBg ? View.VISIBLE : View.GONE);
<<<<<<< HEAD
        bgDescView.setText(hasCustomBg
                ? getString(R.string.custom_album_background_applied)
                : getString(R.string.Select_a_picture_from_the_photo_album_as_a_custom_background));
=======
        bgDescView.setText(
                hasCustomBg
                        ? getString(R.string.custom_album_background_applied)
                        : getString(R.string.select_a_picture_from_the_photo_album_as_a_custom_background)
        );
>>>>>>> 46c88c7420de6e60e2130e4dd440823c01a96cf2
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
        bgScrimView.setBackgroundColor(withAlpha(colorBg, alpha));
    }

    private void applyCardBackgrounds(boolean hasCustomBg) {
        int cardFill = hasCustomBg
                ? withAlpha(colorCard, isDark ? 0xD9 : 0xE0)
                : colorCard;
        int borderStroke = hasCustomBg
                ? withAlpha(colorBorder, isDark ? 0xB3 : 0x99)
                : colorBorder;

        for (MaterialCardView card : cardLayouts) {
            card.setCardBackgroundColor(cardFill);
            card.setStrokeColor(borderStroke);
            card.setStrokeWidth(dp(1));
        }

        int inputFill = hasCustomBg
                ? withAlpha(colorInputBg, isDark ? 0xB3 : 0xCC)
                : colorInputBg;
        for (SlotRow row : slotRows) {
            row.inputLayout.setBoxBackgroundColor(inputFill);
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
        MaterialCardView card = createCardLayout();
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);

        TextView title = new TextView(this);
        title.setText(R.string.about_the_module);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        title.setTypeface(appFont, Typeface.BOLD);
        title.setTextColor(colorTextPrimary);
        header.addView(title);

        Chip versionBadge = createCompactChip(getAppVersionName());
        versionBadge.setTypeface(monoFont);
        versionBadge.setTextColor(colorTextSecondary);
        versionBadge.setChipBackgroundColor(ColorStateList.valueOf(colorInputBg));
        versionBadge.setChipStrokeColor(ColorStateList.valueOf(colorBorder));
        LinearLayout.LayoutParams verLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        verLp.leftMargin = dp(8);
        verLp.gravity = Gravity.CENTER_VERTICAL;
        header.addView(versionBadge, verLp);

        content.addView(header);

        TextView meta = new TextView(this);
        meta.setText(R.string.about_the_moudle_info);
        meta.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        meta.setTypeface(appFont);
        meta.setLineSpacing(dp(4), 1f);
        meta.setTextColor(colorTextSecondary);
        meta.setPadding(0, dp(8), 0, dp(12));
        content.addView(meta);

        MaterialDivider divider = new MaterialDivider(this);
        divider.setDividerColor(colorBorder);
        divider.setDividerInsetStart(0);
        divider.setDividerInsetEnd(0);
        LinearLayout.LayoutParams divLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        divLp.bottomMargin = dp(6);
        divider.setLayoutParams(divLp);
        content.addView(divider);

        content.addView(createLinkRow(getString(R.string.project_homepage), "sim.ltingyuanfang.cn ↗", HOMEPAGE_URL));
        content.addView(createLinkRow(getString(R.string.github_repository), "SIMUnlockMoudle ↗", GITHUB_URL));

        card.addView(content, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT));
        return card;
    }

    private View createLinkRow(String label, String displayUrl, String targetUrl) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(8), dp(12), dp(8), dp(12));
        TypedValue outValue = new TypedValue();
        if (getTheme().resolveAttribute(android.R.attr.selectableItemBackground, outValue, true)) {
            row.setBackgroundResource(outValue.resourceId);
        }
        row.setClickable(true);
        row.setFocusable(true);
        row.setOnClickListener(v -> openUrl(targetUrl));

        TextView labelTv = new TextView(this);
        labelTv.setText(label);
        labelTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        labelTv.setTypeface(appFont);
        labelTv.setTextColor(colorTextPrimary);
        labelTv.setSingleLine(true);
        row.addView(labelTv, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        TextView urlTv = new TextView(this);
        urlTv.setText(displayUrl);
        urlTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        urlTv.setTypeface(monoFont);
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
            Toast.makeText(this, getString(R.string.unable_to_open_the_link) + url, Toast.LENGTH_SHORT).show();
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
                statusTitle.setText(R.string.module_has_been_activated);
                String info = "API " + xposedService.getApiVersion()
<<<<<<< HEAD
                        + " · " + getString(R.string.detected) + slotRows.size()
=======
                        + " ·  " + getString(R.string.detected)
                        + slotRows.size()
>>>>>>> 46c88c7420de6e60e2130e4dd440823c01a96cf2
                        + getString(R.string.a_card_slot);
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
                statusTitle.setText(R.string.not_activated);
                statusSubtitle.setText(R.string.not_activated_info);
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
                    styleBadge(row.badge, BADGE_LEGACY);
                    row.clearBtn.setVisibility(View.VISIBLE);
                    row.inputLayout.setHint(R.string.old);
                } else if (valid) {
                    styleBadge(row.badge, BADGE_CONFIGURED);
                    row.clearBtn.setVisibility(View.VISIBLE);
                    row.inputLayout.setHint(R.string.saved);
                } else {
                    styleBadge(row.badge, BADGE_UNCONFIGURED);
                    row.clearBtn.setVisibility(View.GONE);
                    row.inputLayout.setHint(R.string.edit_hint);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private void styleBadge(Chip chip, int state) {
        if (state == BADGE_CONFIGURED) {
            chip.setText(R.string.saved_with_encryption);
            chip.setTextColor(colorSuccess);
            chip.setChipBackgroundColor(ColorStateList.valueOf(colorSuccessBg));
            chip.setChipStrokeColor(ColorStateList.valueOf(Color.TRANSPARENT));
            chip.setChipStrokeWidth(0);
        } else if (state == BADGE_LEGACY) {
            chip.setText(R.string.old_version_needs_to_be_saved_again);
            chip.setTextColor(colorWarning);
            chip.setChipBackgroundColor(ColorStateList.valueOf(
                    withAlpha(colorWarning, isDark ? 0x26 : 0x1A)));
            chip.setChipStrokeColor(ColorStateList.valueOf(Color.TRANSPARENT));
            chip.setChipStrokeWidth(0);
        } else {
            chip.setText(R.string.not_configured);
            chip.setTextColor(colorTextSecondary);
            chip.setChipBackgroundColor(ColorStateList.valueOf(colorInputBg));
            chip.setChipStrokeColor(ColorStateList.valueOf(colorBorder));
            chip.setChipStrokeWidth(dp(1));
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
                    row.inputLayout.setError(null);
                    break;
                }
            }
            refreshSlotBadges();
            Toast.makeText(
                    this,
                    getString(R.string.sim_cleared) + (slotIndex + 1) + getString(R.string.configuration),
                    Toast.LENGTH_SHORT
            ).show();
        } catch (Throwable t) {
            Toast.makeText(this, R.string.clear_failed, Toast.LENGTH_SHORT).show();
        }
    }

    private void savePins() {
        final XposedService service = xposedService;
        if (service == null) {
            Toast.makeText(this, R.string.not_activated, Toast.LENGTH_SHORT).show();
            return;
        }

        final List<Integer> slotIndices = new ArrayList<>();
        final List<String> pins = new ArrayList<>();

        for (SlotRow row : slotRows) {
            row.inputLayout.setError(null);
            String pin = row.input.getText() != null ? row.input.getText().toString().trim() : "";
            if (pin.isEmpty()) {
                continue;
            }
<<<<<<< HEAD
            if (pin.length() < 4 || pin.length() > 8 || !pin.matches("\\d{4,8}")) {
=======
            if (pin.length() < 4 || pin.length() > 8) {
>>>>>>> 46c88c7420de6e60e2130e4dd440823c01a96cf2
                row.inputLayout.setError(getString(R.string.The_PIN_length_should_be_4_to_8_digits));
                row.input.requestFocus();
                Toast.makeText(
                        this,
                        "SIM " + (row.slotIndex + 1) + getString(R.string.The_PIN_length_should_be_4_to_8_digits),
                        Toast.LENGTH_SHORT
                ).show();
                return;
            }
            slotIndices.add(row.slotIndex);
            pins.add(pin);
        }

        if (pins.isEmpty()) {
            Toast.makeText(this, R.string.no_input, Toast.LENGTH_SHORT).show();
            return;
        }

        final String token = ensureControlToken();
        if (token == null) {
            Toast.makeText(this, R.string.init_error, Toast.LENGTH_SHORT).show();
            return;
        }

        saveButton.setEnabled(false);
        saveButton.setAlpha(0.55f);

        Runnable doEncrypt = () -> ioExecutor.execute(() -> {
            try {
                IPinCryptoService svc = cryptoService;
                if (svc == null) {
                    throw new IllegalStateException(getString(R.string.service_not_bound));
                }

                SharedPreferences prefs = service.getRemotePreferences("sim_unlock");
                SharedPreferences.Editor editor = prefs.edit();
                int updated = 0;

                for (int i = 0; i < slotIndices.size(); i++) {
                    int slot = slotIndices.get(i);
                    String pin = pins.get(i);
                    String cipher = svc.encryptPin(token, slot, pin);
                    if (cipher == null || !cipher.startsWith(PinCrypto.V2_PREFIX)) {
                        throw new IllegalStateException(getString(R.string.invalid_encrypted_return_format));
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
                            row.inputLayout.setError(null);
                        }
                    }
                    refreshSlotBadges();
                    updateFrameworkStatus(xposedService != null);
                    Toast.makeText(
                            MainActivity.this,
<<<<<<< HEAD
                            getString(R.string.save_success) + finalUpdated + getString(R.string.card) + "）",
=======
                            getString(R.string.save_success) + finalUpdated + getString(R.string.card) + " ）",
>>>>>>> 46c88c7420de6e60e2130e4dd440823c01a96cf2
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
                            getString(R.string.save_error) + (t.getMessage() != null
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
                        MainActivity.this, R.string.connection_timed_out,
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

    private int dp(int value) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, value, getResources().getDisplayMetrics()));
    }

    private static final class SlotRow {
        final int slotIndex;
        final TextInputLayout inputLayout;
        final TextInputEditText input;
        final Chip badge;
        final MaterialButton clearBtn;
        boolean configured;

        SlotRow(int slotIndex, TextInputLayout inputLayout, TextInputEditText input,
                Chip badge, MaterialButton clearBtn) {
            this.slotIndex = slotIndex;
            this.inputLayout = inputLayout;
            this.input = input;
            this.badge = badge;
            this.clearBtn = clearBtn;
        }
    }
}