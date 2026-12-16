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

import android.os.Build;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.security.keystore.StrongBoxUnavailableException;
import android.util.Base64;

import java.nio.charset.StandardCharsets;
import java.security.Key;
import java.security.KeyStore;
import java.security.SecureRandom;
import java.security.spec.KeySpec;
import java.util.Arrays;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * 基于 Android Keystore (TEE/StrongBox) 的 AES-256-GCM 加解密工具。
 *
 * 新密文格式：v2:Base64(iv[12] + ciphertext + tag[16])
 * 旧密文格式：Base64(salt[16] + iv[12] + ciphertext + tag[16])，仅用于迁移读取。
 *
 * 注意：Android Keystore 密钥按应用 UID 隔离。encrypt/decrypt 必须在同一 UID 下调用，
 * 否则会找不到密钥或解密失败。
 * @author 猫薄荷与风
 * @version 2.0
 */
public final class PinCrypto {

    private static final String ANDROID_KEYSTORE = "AndroidKeyStore";
    private static final String KEY_ALIAS = "sim_unlock_pin_aes_v2";
    private static final String TRANSFORMATION = "AES/GCM/NoPadding";
    private static final String V2_PREFIX = "v2:";
    private static final int TAG_BITS = 128;
    private static final int IV_LEN = 12;

    // ===== 旧格式兼容参数（仅 decryptLegacy 使用） =====
    private static final String KDF_ALGORITHM = "PBKDF2WithHmacSHA256";
    private static final int SALT_LEN = 16;
    private static final int LEGACY_IV_LEN = 12;
    private static final int KEY_BITS = 256;
    private static final int ITERATIONS = 100_000;
    private static final String APP_PEPPER = "c8e4b912-6f3a-4d7e-9a1b-5c2d8e4f7031";

    private PinCrypto() {}

    // ==================== 新方案：Keystore AES-GCM ====================

    public static String encrypt(String plainPin) throws Exception {
        if (plainPin == null) {
            plainPin = "";
        }
        SecretKey key = getOrCreateKey();

        Cipher cipher = Cipher.getInstance(TRANSFORMATION);
        // 不传 IV，让 Keystore 随机生成，避免 IV 重用
        cipher.init(Cipher.ENCRYPT_MODE, key);
        byte[] iv = cipher.getIV();
        if (iv == null || iv.length == 0) {
            throw new IllegalStateException("Keystore returned empty IV");
        }

        byte[] cipherBytes = cipher.doFinal(plainPin.getBytes(StandardCharsets.UTF_8));

        byte[] combined = new byte[iv.length + cipherBytes.length];
        System.arraycopy(iv, 0, combined, 0, iv.length);
        System.arraycopy(cipherBytes, 0, combined, iv.length, cipherBytes.length);

        return V2_PREFIX + Base64.encodeToString(combined, Base64.NO_WRAP);
    }

    public static String decrypt(String encoded) throws Exception {
        if (encoded == null || encoded.isEmpty()) {
            return "";
        }

        if (encoded.startsWith(V2_PREFIX)) {
            byte[] combined = Base64.decode(
                    encoded.substring(V2_PREFIX.length()), Base64.NO_WRAP);
            // 至少要有 IV + GCM tag
            if (combined.length < IV_LEN + 16) {
                return "";
            }

            byte[] iv = Arrays.copyOfRange(combined, 0, IV_LEN);
            byte[] cipherBytes = Arrays.copyOfRange(combined, IV_LEN, combined.length);

            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(
                    Cipher.DECRYPT_MODE,
                    getOrCreateKey(),
                    new GCMParameterSpec(TAG_BITS, iv)
            );
            return new String(cipher.doFinal(cipherBytes), StandardCharsets.UTF_8);
        }

        // 历史密文，兼容读取
        return decryptLegacy(encoded);
    }

    /**
     * 判断是否为旧版密文，供调用方决定是否需要迁移重写。
     */
    public static boolean isLegacyCiphertext(String encoded) {
        return encoded != null
                && !encoded.isEmpty()
                && !encoded.startsWith(V2_PREFIX);
    }

    private static synchronized SecretKey getOrCreateKey() throws Exception {
        KeyStore ks = KeyStore.getInstance(ANDROID_KEYSTORE);
        ks.load(null);

        if (ks.containsAlias(KEY_ALIAS)) {
            Key key = ks.getKey(KEY_ALIAS, null);
            if (key instanceof SecretKey) {
                return (SecretKey) key;
            }
        }

        return generateKey();
    }

    private static SecretKey generateKey() throws Exception {
        KeyGenParameterSpec.Builder builder = new KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT
        )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                // 强制每次加密由 Keystore 随机生成 IV
                .setRandomizedEncryptionRequired(true)
                // 不要开：后台/系统进程解密时无法完成用户认证
                .setUserAuthenticationRequired(false);

        // 优先 StrongBox，失败回退普通 Keystore/TEE
        try {
            builder.setIsStrongBoxBacked(true);
            return generateWithSpec(builder.build());
        } catch (StrongBoxUnavailableException e) {
            builder.setIsStrongBoxBacked(false);
            return generateWithSpec(builder.build());
        } catch (Exception e) {
            // 某些设备会抛 ProviderException 包装 StrongBoxUnavailableException
            builder.setIsStrongBoxBacked(false);
            return generateWithSpec(builder.build());
        }
    }

    private static SecretKey generateWithSpec(KeyGenParameterSpec spec) throws Exception {
        KeyGenerator kg = KeyGenerator.getInstance(
                KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE);
        kg.init(spec);
        return kg.generateKey();
    }

    // ==================== 旧格式兼容解密 ====================

    private static String decryptLegacy(String encoded) throws Exception {
        byte[] combined = Base64.decode(encoded, Base64.NO_WRAP);
        if (combined.length <= SALT_LEN + LEGACY_IV_LEN) {
            return "";
        }

        byte[] salt = new byte[SALT_LEN];
        byte[] iv = new byte[LEGACY_IV_LEN];
        byte[] cipherBytes = new byte[combined.length - SALT_LEN - LEGACY_IV_LEN];

        System.arraycopy(combined, 0, salt, 0, SALT_LEN);
        System.arraycopy(combined, SALT_LEN, iv, 0, LEGACY_IV_LEN);
        System.arraycopy(
                combined, SALT_LEN + LEGACY_IV_LEN,
                cipherBytes, 0, cipherBytes.length
        );

        Cipher cipher = Cipher.getInstance(TRANSFORMATION);
        cipher.init(
                Cipher.DECRYPT_MODE,
                deriveKeyLegacy(salt),
                new GCMParameterSpec(TAG_BITS, iv)
        );
        return new String(cipher.doFinal(cipherBytes), StandardCharsets.UTF_8);
    }

    private static SecretKeySpec deriveKeyLegacy(byte[] salt) throws Exception {
        char[] seed = buildDeviceSeed();
        try {
            KeySpec spec = new PBEKeySpec(seed, salt, ITERATIONS, KEY_BITS);
            byte[] keyBytes = SecretKeyFactory.getInstance(KDF_ALGORITHM)
                    .generateSecret(spec)
                    .getEncoded();
            return new SecretKeySpec(keyBytes, "AES");
        } finally {
            Arrays.fill(seed, '\0');
        }
    }

    private static char[] buildDeviceSeed() {
        String abis = Build.SUPPORTED_ABIS != null
                ? String.join(",", Build.SUPPORTED_ABIS)
                : "";
        String raw = String.join("|",
                APP_PEPPER,
                Build.MANUFACTURER,
                Build.BRAND,
                Build.MODEL,
                Build.DEVICE,
                Build.BOARD,
                Build.HARDWARE,
                Build.PRODUCT,
                abis);
        return raw.toCharArray();
    }
}