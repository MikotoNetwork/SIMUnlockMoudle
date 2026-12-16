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
package cn.ltingyuanfang.simunlockmoudle.core;

import android.annotation.SuppressLint;
import android.app.Application;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.os.Build;
import android.telephony.SubscriptionInfo;
import android.telephony.SubscriptionManager;
import android.telephony.TelephonyManager;
import android.util.Log;

import androidx.annotation.NonNull;

import java.lang.reflect.Method;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import io.github.libxposed.api.XposedModule;

/**
 * LSPosed API 102 模块入口。
 *
 * 加密/解密统一在 SystemUI 注入进程执行，Keystore 密钥归属 SystemUI UID。
 * MainActivity 通过显式广播请求加密，避免 Direct Boot 下访问模块 App Provider。
 */
public class SimUnlockModule extends XposedModule {

    private static final String TAG = "SimAutoUnlock";

    // 与 MainActivity 保持一致
    private static final String ACTION_ENCRYPT_PIN =
            "cn.ltingyuanfang.simunlockmoudle.ACTION_ENCRYPT_PIN";
    private static final String ACTION_ENCRYPT_RESULT =
            "cn.ltingyuanfang.simunlockmoudle.ACTION_ENCRYPT_RESULT";
    private static final String EXTRA_TOKEN = "token";
    private static final String EXTRA_REQUEST_ID = "request_id";
    private static final String EXTRA_SLOT = "slot";
    private static final String EXTRA_PIN = "pin";
    private static final String EXTRA_SUCCESS = "success";
    private static final String EXTRA_ERROR = "error";
    private static final String PREF_CONTROL_TOKEN = "control_token";
    private static final String MODULE_PACKAGE = "cn.ltingyuanfang.simunlockmoudle";

    /**
     * 已真正向基带提交过 PIN 的卡槽。
     * 不能提前加入，否则一次失败会导致永远不再尝试。
     */
    private static final Set<Integer> ATTEMPTED_SLOTS = ConcurrentHashMap.newKeySet();

    /**
     * 正在处理中的卡槽，防止广播和兜底任务并发重复执行。
     */
    private static final Set<Integer> IN_FLIGHT_SLOTS = ConcurrentHashMap.newKeySet();

    private static final ConcurrentHashMap<Integer, Integer> DECRYPT_RETRY_COUNT =
            new ConcurrentHashMap<>();
    private static final int MAX_DECRYPT_RETRY = 6;
    private static final long DECRYPT_RETRY_DELAY_MS = 1500L;

    private static final ScheduledExecutorService EXECUTOR =
            Executors.newSingleThreadScheduledExecutor();

    @Override
    public void onPackageReady(@NonNull PackageReadyParam param) {
        if (!"com.android.systemui".equals(param.getPackageName()) || !param.isFirstPackage()) {
            return;
        }
        try {
            Method onCreate = Application.class.getDeclaredMethod("onCreate");
            hook(onCreate)
                    .setExceptionMode(ExceptionMode.PROTECTIVE)
                    .intercept(chain -> {
                        Object res = chain.proceed();
                        if (chain.getThisObject() instanceof Application app) {
                            initInSystemUi(app);
                        }
                        return res;
                    });
            log(Log.INFO, TAG, "Hooked SystemUI Application.onCreate");
        } catch (Throwable t) {
            log(Log.ERROR, TAG, "Hook failed", t);
        }
    }

    @SuppressLint("UnspecifiedRegisterReceiverFlag")
    private void initInSystemUi(Context context) {
        // 1. SIM 状态变化广播
        IntentFilter simFilter = new IntentFilter("android.intent.action.SIM_STATE_CHANGED");
        BroadcastReceiver simReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context ctx, Intent intent) {
                if (!"PIN_REQUIRED".equals(intent.getStringExtra("ss"))) {
                    return;
                }
                int subId = intent.getIntExtra(
                        "subscription",
                        SubscriptionManager.INVALID_SUBSCRIPTION_ID
                );
                int slot = extractSlotIndex(intent, subId);
                if (slot >= 0) {
                    tryUnlockSlot(ctx, slot, subId);
                } else {
                    checkSlotsAndUnlock(ctx);
                }
            }
        };
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.registerReceiver(simReceiver, simFilter, Context.RECEIVER_EXPORTED);
        } else {
            context.registerReceiver(simReceiver, simFilter);
        }

        // 2. 用户解锁广播：清空重试计数并补查一次
        IntentFilter unlockFilter = new IntentFilter(Intent.ACTION_USER_UNLOCKED);
        BroadcastReceiver unlockReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context ctx, Intent intent) {
                DECRYPT_RETRY_COUNT.clear();
                checkSlotsAndUnlock(ctx);
            }
        };
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.registerReceiver(unlockReceiver, unlockFilter, Context.RECEIVER_EXPORTED);
        } else {
            context.registerReceiver(unlockReceiver, unlockFilter);
        }

        // 3. 接收 MainActivity 的加密保存请求
        IntentFilter encryptFilter = new IntentFilter(ACTION_ENCRYPT_PIN);
        BroadcastReceiver encryptReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context ctx, Intent intent) {
                final String token = intent.getStringExtra(EXTRA_TOKEN);
                final String requestId = intent.getStringExtra(EXTRA_REQUEST_ID);
                final int slot = intent.getIntExtra(EXTRA_SLOT, -1);
                final String pin = intent.getStringExtra(EXTRA_PIN);
                if (requestId == null || slot < 0 || pin == null) {
                    return;
                }
                final Context appCtx = ctx.getApplicationContext();

                EXECUTOR.execute(() -> {
                    boolean success = false;
                    String error = null;
                    try {
                        SharedPreferences prefs =
                                SimUnlockModule.this.getRemotePreferences("sim_unlock");
                        String savedToken = prefs.getString(PREF_CONTROL_TOKEN, null);

                        if (savedToken == null || token == null || !savedToken.equals(token)) {
                            error = "token mismatch";
                        } else if (pin.length() < 4 || pin.length() > 8) {
                            error = "invalid pin length";
                        } else {
                            // 在 SystemUI UID 下生成/使用 Keystore 密钥
                            String encrypted = PinCrypto.encrypt(pin);
                            SharedPreferences.Editor editor = prefs.edit();
                            editor.putString("pin_enc_slot_" + slot, encrypted);
                            if (slot == 0) {
                                editor.remove("pin_enc");
                            }
                            editor.commit();
                            success = true;
                        }
                    } catch (Throwable t) {
                        error = t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName();
                        log(Log.ERROR, TAG, "encrypt pin failed", t);
                    }

                    Intent result = new Intent(ACTION_ENCRYPT_RESULT);
                    result.setPackage(MODULE_PACKAGE);
                    result.addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES);
                    result.putExtra(EXTRA_TOKEN, token);
                    result.putExtra(EXTRA_REQUEST_ID, requestId);
                    result.putExtra(EXTRA_SLOT, slot);
                    result.putExtra(EXTRA_SUCCESS, success);
                    if (error != null) {
                        result.putExtra(EXTRA_ERROR, error);
                    }
                    appCtx.sendBroadcast(result);
                });
            }
        };
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.registerReceiver(encryptReceiver, encryptFilter, Context.RECEIVER_EXPORTED);
        } else {
            context.registerReceiver(encryptReceiver, encryptFilter);
        }

        // 4. 兜底：若广播在注册前已发出，开机 3 秒后遍历全部卡槽检查一次
        EXECUTOR.schedule(
                () -> checkSlotsAndUnlock(context),
                3,
                TimeUnit.SECONDS
        );
    }

    private int extractSlotIndex(Intent intent, int subId) {
        int slot = intent.getIntExtra("android.telephony.extra.SLOT_INDEX", -1);
        if (slot < 0) {
            slot = intent.getIntExtra("phone", -1);
        }
        if (slot < 0) {
            slot = intent.getIntExtra("slot", -1);
        }
        if (slot < 0
                && subId != SubscriptionManager.INVALID_SUBSCRIPTION_ID
                && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            slot = SubscriptionManager.getSlotIndex(subId);
        }
        return slot;
    }

    @SuppressLint("MissingPermission")
    private void checkSlotsAndUnlock(Context context) {
        TelephonyManager tm = context.getSystemService(TelephonyManager.class);
        if (tm == null) {
            return;
        }
        int count = getSlotCount(tm);
        for (int slot = 0; slot < count; slot++) {
            if (ATTEMPTED_SLOTS.contains(slot) || IN_FLIGHT_SLOTS.contains(slot)) {
                continue;
            }
            if (tm.getSimState(slot) == TelephonyManager.SIM_STATE_PIN_REQUIRED) {
                int subId = resolveSubId(context, slot);
                tryUnlockSlot(context, slot, subId);
            }
        }
    }

    private int getSlotCount(TelephonyManager tm) {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
                ? tm.getActiveModemCount()
                : tm.getPhoneCount();
    }

    @SuppressLint("MissingPermission")
    private int resolveSubId(Context context, int slotIndex) {
        SubscriptionManager sm = context.getSystemService(SubscriptionManager.class);
        if (sm != null) {
            SubscriptionInfo info = sm.getActiveSubscriptionInfoForSimSlotIndex(slotIndex);
            if (info != null) {
                return info.getSubscriptionId();
            }
        }
        return SubscriptionManager.INVALID_SUBSCRIPTION_ID;
    }

    @SuppressLint("MissingPermission")
    private void tryUnlockSlot(Context context, int slotIndex, int subId) {
        if (ATTEMPTED_SLOTS.contains(slotIndex)) {
            return;
        }
        if (!IN_FLIGHT_SLOTS.add(slotIndex)) {
            return;
        }

        SharedPreferences prefs = getRemotePreferences("sim_unlock");
        String encryptedPin = prefs.getString("pin_enc_slot_" + slotIndex, null);
        if ((encryptedPin == null || encryptedPin.isEmpty()) && slotIndex == 0) {
            encryptedPin = prefs.getString("pin_enc", null);
        }
        if (encryptedPin == null || encryptedPin.isEmpty()) {
            IN_FLIGHT_SLOTS.remove(slotIndex);
            log(Log.INFO, TAG, "SIM slot " + slotIndex + " skipped (no PIN configured)");
            return;
        }

        final String cipherText = encryptedPin;
        EXECUTOR.execute(() -> {
            try {
                String pin = decryptPin(cipherText);
                if (pin == null || pin.isEmpty()) {
                    boolean legacy = PinCrypto.isLegacyCiphertext(cipherText);
                    if (!legacy) {
                        int retry = DECRYPT_RETRY_COUNT.getOrDefault(slotIndex, 0);
                        if (retry < MAX_DECRYPT_RETRY) {
                            DECRYPT_RETRY_COUNT.put(slotIndex, retry + 1);
                            EXECUTOR.schedule(
                                    () -> {
                                        IN_FLIGHT_SLOTS.remove(slotIndex);
                                        tryUnlockSlot(context, slotIndex, subId);
                                    },
                                    DECRYPT_RETRY_DELAY_MS,
                                    TimeUnit.MILLISECONDS
                            );
                            return;
                        }
                        log(Log.WARN, TAG,
                                "SIM slot " + slotIndex + " decrypt failed after retries; "
                                        + "if this v2 ciphertext was created by old module UID, "
                                        + "please re-save PIN in module UI");
                    }
                    return;
                }

                DECRYPT_RETRY_COUNT.remove(slotIndex);

                // 旧格式密文首次解密成功后，用 SystemUI UID 的新密钥迁移写回
                if (PinCrypto.isLegacyCiphertext(cipherText)) {
                    try {
                        SharedPreferences migratePrefs = getRemotePreferences("sim_unlock");
                        SharedPreferences.Editor editor = migratePrefs.edit();
                        editor.putString(
                                "pin_enc_slot_" + slotIndex,
                                PinCrypto.encrypt(pin)
                        );
                        if (slotIndex == 0) {
                            editor.remove("pin_enc");
                        }
                        editor.apply();
                        log(Log.INFO, TAG, "SIM slot " + slotIndex + " legacy PIN migrated");
                    } catch (Throwable t) {
                        log(Log.WARN, TAG, "migrate legacy pin failed", t);
                    }
                }

                // 真正拿到明文 PIN 后才占位，保证向基带最多提交一次
                if (!ATTEMPTED_SLOTS.add(slotIndex)) {
                    return;
                }

                TelephonyManager tm = context.getSystemService(TelephonyManager.class);
                if (tm == null) {
                    return;
                }
                int resolvedSubId = (subId != SubscriptionManager.INVALID_SUBSCRIPTION_ID)
                        ? subId
                        : resolveSubId(context, slotIndex);
                TelephonyManager targetTm =
                        (resolvedSubId != SubscriptionManager.INVALID_SUBSCRIPTION_ID)
                                ? tm.createForSubscriptionId(resolvedSubId)
                                : tm;

                Method supplyPin = TelephonyManager.class.getMethod(
                        "supplyIccLockPin", String.class);
                Object pinResult = getInvoker(supplyPin).invoke(targetTm, pin);
                int resultType = (int) pinResult.getClass()
                        .getMethod("getResult")
                        .invoke(pinResult);

                log(Log.INFO, TAG,
                        "SIM slot " + slotIndex
                                + " unlock attempted, resultType=" + resultType);
            } catch (Throwable t) {
                log(Log.ERROR, TAG,
                        "SIM slot " + slotIndex + " unlock error", t);
            } finally {
                IN_FLIGHT_SLOTS.remove(slotIndex);
            }
        });
    }

    private String decryptPin(String cipherText) {
        if (cipherText == null || cipherText.isEmpty()) {
            return "";
        }
        try {
            return PinCrypto.decrypt(cipherText);
        } catch (Throwable t) {
            log(Log.ERROR, TAG, "decrypt failed: " + t.getMessage());
            return "";
        }
    }
}