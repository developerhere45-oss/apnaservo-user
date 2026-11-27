package com.fixmate.app.util;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.text.TextUtils;
import android.util.Base64;

import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.security.SecureRandom;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

public final class SecurePrefs {
    private static final String ANDROID_KEYSTORE = "AndroidKeyStore";
    private static final String KEY_ALIAS = "apnaservo_user_local_data_v1";
    private static final String TRANSFORMATION = "AES/GCM/NoPadding";
    private static final String ENCRYPTED_PREFIX = "enc:v1:";
    private static final int GCM_TAG_BITS = 128;
    private static final int IV_BYTES = 12;

    private final SharedPreferences preferences;
    private final android.util.LruCache<String, String> decoded = new android.util.LruCache<>(32);

    public SecurePrefs(Context context, String name) {
        preferences = context.getApplicationContext().getSharedPreferences(name, Context.MODE_PRIVATE);
    }

    public String getString(String key, String fallback) {
        return read(key, fallback, true);
    }

    public void warmRead(String key) {
        read(key, null, false);
    }

    private String read(String key, String fallback, boolean repair) {
        String stored = preferences.getString(key, null);
        if (stored == null) {
            return fallback;
        }
        if (!stored.startsWith(ENCRYPTED_PREFIX)) {
            if (repair) putString(key, stored);
            return stored;
        }
        try {
            String cached = decoded.get(stored);
            if (cached != null) return cached;
            byte[] packed = Base64.decode(stored.substring(ENCRYPTED_PREFIX.length()), Base64.NO_WRAP);
            if (packed.length <= IV_BYTES) {
                if (repair) remove(key);
                return fallback;
            }
            byte[] iv = new byte[IV_BYTES];
            byte[] cipherText = new byte[packed.length - IV_BYTES];
            System.arraycopy(packed, 0, iv, 0, IV_BYTES);
            System.arraycopy(packed, IV_BYTES, cipherText, 0, cipherText.length);
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.DECRYPT_MODE, secretKey(), new GCMParameterSpec(GCM_TAG_BITS, iv));
            String value = new String(cipher.doFinal(cipherText), StandardCharsets.UTF_8);
            decoded.put(stored, value);
            return value;
        } catch (Exception ignored) {
            if (repair) remove(key);
            return fallback;
        }
    }

    public void putString(String key, String value) {
        if (TextUtils.isEmpty(key)) {
            return;
        }
        if (value == null) {
            remove(key);
            return;
        }
        try {
            String previous = preferences.getString(key, null);
            if (previous != null && value.equals(decoded.get(previous))) return;
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            // Android Keystore requires a provider-generated IV when randomized
            // encryption is enabled. A caller-supplied IV rejects every write.
            cipher.init(Cipher.ENCRYPT_MODE, secretKey());
            byte[] iv = cipher.getIV();
            byte[] cipherText = cipher.doFinal(value.getBytes(StandardCharsets.UTF_8));
            byte[] packed = new byte[iv.length + cipherText.length];
            System.arraycopy(iv, 0, packed, 0, iv.length);
            System.arraycopy(cipherText, 0, packed, iv.length, cipherText.length);
            String encoded = ENCRYPTED_PREFIX + Base64.encodeToString(packed, Base64.NO_WRAP);
            preferences.edit().putString(key, encoded).apply();
            decoded.put(encoded, value);
        } catch (Exception ignored) {
            remove(key);
        }
    }

    public void remove(String key) {
        preferences.edit().remove(key).apply();
    }

    public void clear() {
        decoded.evictAll();
        preferences.edit().clear().apply();
    }

    private SecretKey secretKey() throws Exception {
        KeyStore keyStore = KeyStore.getInstance(ANDROID_KEYSTORE);
        keyStore.load(null);
        if (!keyStore.containsAlias(KEY_ALIAS)) {
            KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE);
            generator.init(new KeyGenParameterSpec.Builder(
                    KEY_ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setRandomizedEncryptionRequired(true)
                    .build());
            generator.generateKey();
        }
        return (SecretKey) keyStore.getKey(KEY_ALIAS, null);
    }
}
