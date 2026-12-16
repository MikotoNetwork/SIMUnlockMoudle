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

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Binder;
import android.os.Bundle;
import android.os.Process;

public class PinDecryptProvider extends ContentProvider {

    public static final String AUTHORITY = "cn.ltingyuanfang.simunlockmoudle.pin";
    public static final String METHOD_DECRYPT = "decrypt";
    public static final String KEY_CIPHER = "cipher";
    public static final String KEY_PIN = "pin";

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public Bundle call(String method, String arg, Bundle extras) {
        if (!METHOD_DECRYPT.equals(method)) {
            return null;
        }
        if (!isAllowedCaller()) {
            throw new SecurityException("Caller not allowed: uid=" + Binder.getCallingUid());
        }

        String cipher = extras != null ? extras.getString(KEY_CIPHER) : null;
        Bundle out = new Bundle();
        try {
            String pin = PinCrypto.decrypt(cipher);
            out.putString(KEY_PIN, pin);
        } catch (Throwable t) {
            out.putString(KEY_PIN, null);
        }
        return out;
    }

    private boolean isAllowedCaller() {
    int uid = Binder.getCallingUid();
    if (uid == Process.myUid()) {
        return true;
    }
    if (uid == Process.SYSTEM_UID || uid == Process.PHONE_UID) {
        return true;
    }
    PackageManager pm = getContext().getPackageManager();
    String[] pkgs = pm.getPackagesForUid(uid);
    if (pkgs != null) {
        for (String p : pkgs) {
            if ("com.android.systemui".equals(p)
                    || "android".equals(p)
                    || "com.android.phone".equals(p)) {
                return true;
            }
        }
    }
    return false;
}
    @Override
    public Cursor query(Uri uri, String[] projection, String selection,
                        String[] selectionArgs, String sortOrder) {
        return null;
    }

    @Override
    public String getType(Uri uri) {
        return null;
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        return null;
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        return 0;
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection,
                      String[] selectionArgs) {
        return 0;
    }
}