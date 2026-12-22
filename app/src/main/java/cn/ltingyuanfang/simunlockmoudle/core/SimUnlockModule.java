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
import android.content.pm.PackageManager;
import android.os.Binder;
import android.os.Build;
import android.os.Bundle;
import android.os.RemoteException;
import android.os.ResultReceiver;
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
 * MainActivity 通过握手广播获取 AIDL Binder，PIN 明文只通过 Binder 传输。
 * 仅支持 v2 Android Keystore 密文，不再兼容旧版 Build.* + PBKDF2 密文。
 *@ ahuthor 猫薄荷与风
 @ version 3.0
 */
public class SimUnlockModule extends XposedModule {

    private static final String TAG = "SimAutoUnlock";

    // 与 MainActivity 保持一致
    private static final String ACTION_BIND_CRYPTO =
            "cn.ltingyuanfang.simunlockmoudle.ACTION_BIND_CRYPTO";
    private static final String EXTRA_TOKEN = "token";
    private static final String EXTRA_RECEIVER = "receiver";
    private static final String EXTRA_BINDER = "binder";
    private static final String PREF_CONTROL_TOKEN = "control_token";
    private static final String MODULE_PACKAGE = "cn.ltingyuanfang.simunlockmoudle";

    /**
     * 已真正向基带提交过 PIN 的卡槽。
     */
    private static final Set<Integer> ATTEMPTED_SLOTS = ConcurrentHashMap.newKeySet();

    /**
     * 正在处理中的卡槽，防止并发重复执行。
     */
    private static final Set<Integer> IN_FLIGHT_SLOTS = ConcurrentHashMap.newKeySet();

    private static final ConcurrentHashMap<Integer, Integer> DECRYPT_RETRY_COUNT =
            new ConcurrentHashMap<>();
    private static final int MAX_DECRYPT_RETRY = 6;
    private static final long DECRYPT_RETRY_DELAY_MS = 1500L;

    private static final ScheduledExecutorService EXECUTOR =
            Executors.newSingleThreadScheduledExecutor();

    private IPinCryptoService.Stub cryptoStub;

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
        initCryptoStub(context);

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

        // 3. AIDL 握手广播：只回传 Binder，不传 PIN
        IntentFilter bindFilter = new IntentFilter(ACTION_BIND_CRYPTO);
        BroadcastReceiver bindReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context ctx, Intent intent) {
                String token = intent.getStringExtra(EXTRA_TOKEN);
                SharedPreferences prefs =
                        SimUnlockModule.this.getRemotePreferences("sim_unlock");
                String savedToken = prefs.getString(PREF_CONTROL_TOKEN, null);
                if (savedToken == null || token == null || !savedToken.equals(token)) {
                    return;
                }

                ResultReceiver receiver = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                        ? intent.getParcelableExtra(EXTRA_RECEIVER, ResultReceiver.class)
                        : intent.getParcelableExtra(EXTRA_RECEIVER);
                if (receiver == null || cryptoStub == null) {
                    return;
                }

                Bundle data = new Bundle();
                data.putBinder(EXTRA_BINDER, cryptoStub.asBinder());
                receiver.send(0, data);
            }
        };
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.registerReceiver(bindReceiver, bindFilter, Context.RECEIVER_EXPORTED);
        } else {
            context.registerReceiver(bindReceiver, bindFilter);
        }

        // 4. 兜底：开机 3 秒后遍历全部卡槽检查一次
        EXECUTOR.schedule(
                () -> checkSlotsAndUnlock(context),
                3,
                TimeUnit.SECONDS
        );
    }

    private void initCryptoStub(Context context) {
        if (cryptoStub != null) {
            return;
        }
        cryptoStub = new IPinCryptoService.Stub() {
            @Override
            public String encryptPin(String token, int slot, String pin) throws RemoteException {
                int callingUid = Binder.getCallingUid();
                if (!isAllowedModuleUid(context, callingUid)) {
                    throw new SecurityException("Caller uid not allowed: " + callingUid);
                }

                SharedPreferences prefs =
                        SimUnlockModule.this.getRemotePreferences("sim_unlock");
                String savedToken = prefs.getString(PREF_CONTROL_TOKEN, null);
                if (savedToken == null || token == null || !savedToken.equals(token)) {
                    throw new SecurityException("token mismatch");
                }

                if (slot < 0 || pin == null || pin.length() < 4 || pin.length() > 8) {
                    throw new IllegalArgumentException("invalid pin or slot");
                }

                try {
                    return PinCrypto.encrypt(pin);
                } catch (Exception e) {
                    throw new RemoteException("encrypt failed: " + e.getMessage());
                }
            }
        };
    }

    private boolean isAllowedModuleUid(Context context, int uid) {
        try {
            PackageManager pm = context.getPackageManager();
            int moduleUid = pm.getPackageUid(MODULE_PACKAGE, 0);
            return uid == moduleUid;
        } catch (Throwable ignored) {
            return false;
        }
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

        if (encryptedPin == null || encryptedPin.isEmpty()) {
            IN_FLIGHT_SLOTS.remove(slotIndex);
            log(Log.INFO, TAG, "SIM slot " + slotIndex + " skipped (no PIN configured)");
            return;
        }

        // 只接受 v2 Keystore 密文，彻底移除旧版兼容
        if (!encryptedPin.startsWith(PinCrypto.V2_PREFIX)) {
            IN_FLIGHT_SLOTS.remove(slotIndex);
            log(Log.WARN, TAG,
                    "SIM slot " + slotIndex
                            + " has legacy/invalid ciphertext, please re-save PIN in module UI");
            return;
        }

        final String cipherText = encryptedPin;
        EXECUTOR.execute(() -> {
            try {
                String pin = decryptPin(cipherText);
                if (pin == null || pin.isEmpty()) {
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
                            "SIM slot " + slotIndex + " decrypt failed after retries");
                    return;
                }

                DECRYPT_RETRY_COUNT.remove(slotIndex);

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

                // 仅记录卡槽索引与状态码，严禁在日志中输出 PIN 或密文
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