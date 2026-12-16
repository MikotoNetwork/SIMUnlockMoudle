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
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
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
 * LSPosed API 102 模块入口
 * 支持单卡/双卡独立配置，每卡槽每次开机仅允许真正向基带发送一次 PIN。
 */
public class SimUnlockModule extends XposedModule {

    private static final String TAG = "SimAutoUnlock";

    /**
     * 已真正向基带提交过 PIN 的卡槽。
     * 注意：不能提前加入，否则 Direct Boot 阶段 Provider 暂不可用时会导致永久不重试。
     */
    private static final Set<Integer> ATTEMPTED_SLOTS = ConcurrentHashMap.newKeySet();

    /**
     * v2 密文跨进程解密失败时的重试计数。
     */
    private static final ConcurrentHashMap<Integer, Integer> DECRYPT_RETRY_COUNT =
            new ConcurrentHashMap<>();

    private static final int MAX_DECRYPT_RETRY = 6;
    private static final long DECRYPT_RETRY_DELAY_MS = 1500L;

    private static final ScheduledExecutorService EXECUTOR =
            Executors.newSingleThreadScheduledExecutor();

    // 与 PinDecryptProvider 保持一致
    private static final String PIN_PROVIDER_AUTHORITY =
            "cn.ltingyuanfang.simunlockmoudle.pin";
    private static final String PIN_PROVIDER_METHOD_DECRYPT = "decrypt";
    private static final String PIN_PROVIDER_KEY_CIPHER = "cipher";
    private static final String PIN_PROVIDER_KEY_PIN = "pin";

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

        // 2. 用户解锁广播：Direct Boot 阶段 Provider 不可用时，解锁后再试一次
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

        // 3. 兜底：若广播在注册前已发出，开机 3 秒后遍历全部卡槽检查一次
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
            if (ATTEMPTED_SLOTS.contains(slot)) {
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
        // 已经真正向基带提交过 PIN，跳过
        if (ATTEMPTED_SLOTS.contains(slotIndex)) {
            return;
        }

        SharedPreferences prefs = getRemotePreferences("sim_unlock");
        String encryptedPin = prefs.getString("pin_enc_slot_" + slotIndex, null);
        // 兼容旧版单卡键名
        if ((encryptedPin == null || encryptedPin.isEmpty()) && slotIndex == 0) {
            encryptedPin = prefs.getString("pin_enc", null);
        }
        if (encryptedPin == null || encryptedPin.isEmpty()) {
            log(Log.INFO, TAG, "SIM slot " + slotIndex + " skipped (no PIN configured)");
            return;
        }

        final String cipherText = encryptedPin;
        EXECUTOR.execute(() -> {
            try {
                String pin = decryptPin(context, cipherText);
                if (pin == null || pin.isEmpty()) {
                    // 解密失败时不能提前标记 ATTEMPTED_SLOTS。
                    // 如果是 v2 密文，通常是 Direct Boot 阶段 Provider 尚不可见，
                    // 这里做有限次延迟重试；用户解锁后 USER_UNLOCKED 广播也会再次触发。
                    if (!PinCrypto.isLegacyCiphertext(cipherText)) {
                        int retry = DECRYPT_RETRY_COUNT.getOrDefault(slotIndex, 0);
                        if (retry < MAX_DECRYPT_RETRY) {
                            DECRYPT_RETRY_COUNT.put(slotIndex, retry + 1);
                            EXECUTOR.schedule(
                                    () -> tryUnlockSlot(context, slotIndex, subId),
                                    DECRYPT_RETRY_DELAY_MS,
                                    TimeUnit.MILLISECONDS
                            );
                        } else {
                            log(Log.WARN, TAG,
                                    "SIM slot " + slotIndex + " decrypt failed after retries");
                        }
                    }
                    return;
                }

                DECRYPT_RETRY_COUNT.remove(slotIndex);

                // 真正拿到明文 PIN 后，再原子占位，保证向基带最多提交一次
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

                // 仅记录卡槽索引与状态码，严禁在日志中输出 PIN 或密文
                log(Log.INFO, TAG,
                        "SIM slot " + slotIndex
                                + " unlock attempted, resultType=" + resultType);
            } catch (Throwable t) {
                log(Log.ERROR, TAG,
                        "SIM slot " + slotIndex + " unlock error", t);
            }
        });
    }

    /**
     * 解密 PIN。
     *
     * 新格式（v2:）必须由模块 App 进程通过 PinDecryptProvider 解密，
     * 因为 Android Keystore 密钥按 UID 隔离，SystemUI 进程无法访问模块 App 的密钥。
     *
     * 旧格式不依赖 UID，可以在当前进程兼容解密，用于历史密文迁移。
     */
    private String decryptPin(Context context, String cipherText) {
        if (cipherText == null || cipherText.isEmpty()) {
            return "";
        }

        boolean legacy = PinCrypto.isLegacyCiphertext(cipherText);

        // 1. 优先请求模块 App 进程使用其 TEE/Keystore 密钥解密
        try {
            Bundle extras = new Bundle();
            extras.putString(PIN_PROVIDER_KEY_CIPHER, cipherText);
            Bundle result = context.getContentResolver().call(
                    Uri.parse("content://" + PIN_PROVIDER_AUTHORITY),
                    PIN_PROVIDER_METHOD_DECRYPT,
                    null,
                    extras
            );
            if (result != null) {
                String pin = result.getString(PIN_PROVIDER_KEY_PIN);
                if (pin != null) {
                    return pin;
                }
            }
        } catch (Throwable t) {
            log(Log.ERROR, TAG, "remote decrypt failed: " + t.getMessage());
        }

        // 2. 兼容旧格式：旧格式不依赖 UID，可在当前进程解密
        if (legacy) {
            try {
                return PinCrypto.decrypt(cipherText);
            } catch (Throwable t) {
                log(Log.ERROR, TAG, "legacy decrypt failed", t);
            }
        }

        return "";
    }
}