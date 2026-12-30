package com.scholartools.mobile;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;

import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.Base64;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/**
 * 账号密码加密保存：AES-256-GCM 密钥生成并保存在 Android Keystore（不可导出），
 * SharedPreferences 里只存密文。应用禁止备份，卸载后需重新输入。
 *
 * 保存三类数据：账号（学号，两套认证通用）、校园网密码（Dr.COM）、VPN 认证密码（Panabit）。
 */
final class CampusCredentialStore {

    private static final String KEYSTORE = "AndroidKeyStore";
    private static final String KEY_ALIAS = "campus_login_credentials";
    private static final String TRANSFORMATION = "AES/GCM/NoPadding";
    private static final int IV_SIZE = 12;

    private final SharedPreferences prefs;

    CampusCredentialStore(Context context) {
        prefs = context.getApplicationContext().getSharedPreferences("campus_credentials", Context.MODE_PRIVATE);
    }

    /** 保存账号 + 校园网密码 */
    void saveCampus(String account, String password) {
        try {
            prefs.edit()
                    .putString("account", encrypt(account))
                    .putString("password", encrypt(password))
                    .apply();
        } catch (Exception ignored) {
            // 保存失败不影响本次登录
        }
    }

    /** 保存账号 + VPN 认证（Panabit）密码，账号与校园网共用 */
    void saveVpn(String account, String password) {
        try {
            prefs.edit()
                    .putString("account", encrypt(account))
                    .putString("vpn_password", encrypt(password))
                    .apply();
        } catch (Exception ignored) {
        }
    }

    /** 返回 [账号, 校园网密码]；未保存或解密失败时返回 null */
    String[] loadCampus() {
        String account = prefs.getString("account", null);
        String password = prefs.getString("password", null);
        if (account == null || password == null) {
            return null;
        }
        try {
            return new String[]{decrypt(account), decrypt(password)};
        } catch (Exception e) {
            clear();
            return null;
        }
    }

    /** 已保存的账号（学号），没有返回 null */
    String loadAccount() {
        String account = prefs.getString("account", null);
        if (account == null) {
            return null;
        }
        try {
            return decrypt(account);
        } catch (Exception e) {
            clear();
            return null;
        }
    }

    /** VPN 认证（Panabit）密码，没有返回 null */
    String loadVpnPassword() {
        String vpn = prefs.getString("vpn_password", null);
        if (vpn == null) {
            return null;
        }
        try {
            return decrypt(vpn);
        } catch (Exception e) {
            return null;
        }
    }

    void clear() {
        prefs.edit().clear().apply();
    }

    private SecretKey secretKey() throws Exception {
        KeyStore keyStore = KeyStore.getInstance(KEYSTORE);
        keyStore.load(null);
        SecretKey existing = (SecretKey) keyStore.getKey(KEY_ALIAS, null);
        if (existing != null) {
            return existing;
        }
        KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE);
        generator.init(new KeyGenParameterSpec.Builder(KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build());
        return generator.generateKey();
    }

    /** 密文格式：Base64(12 字节 IV + GCM 密文) */
    private String encrypt(String plain) throws Exception {
        Cipher cipher = Cipher.getInstance(TRANSFORMATION);
        cipher.init(Cipher.ENCRYPT_MODE, secretKey());
        byte[] iv = cipher.getIV();
        byte[] ct = cipher.doFinal(plain.getBytes(StandardCharsets.UTF_8));
        byte[] sealed = new byte[iv.length + ct.length];
        System.arraycopy(iv, 0, sealed, 0, iv.length);
        System.arraycopy(ct, 0, sealed, iv.length, ct.length);
        return Base64.getEncoder().encodeToString(sealed);
    }

    private String decrypt(String stored) throws Exception {
        byte[] sealed = Base64.getDecoder().decode(stored);
        Cipher cipher = Cipher.getInstance(TRANSFORMATION);
        cipher.init(Cipher.DECRYPT_MODE, secretKey(), new GCMParameterSpec(128, sealed, 0, IV_SIZE));
        return new String(cipher.doFinal(sealed, IV_SIZE, sealed.length - IV_SIZE), StandardCharsets.UTF_8);
    }
}
