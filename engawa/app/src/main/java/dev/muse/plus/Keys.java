package dev.muse.plus;

import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

final class Keys {
    private static final String ALIAS = "muse-api-v1";
    private static final String KEYSTORE = "AndroidKeyStore";
    private static SecretKey key() throws Exception {
        KeyStore store = KeyStore.getInstance(KEYSTORE);
        store.load(null);
        if (store.containsAlias(ALIAS)) return (SecretKey) store.getKey(ALIAS, null);
        KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE);
        generator.init(new KeyGenParameterSpec.Builder(ALIAS,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build());
        return generator.generateKey();
    }
    static String endpointBinding(Store store) {
        String provider = store.text("provider", "openai");
        String endpoint = provider.equals("deepseek") ? "https://api.deepseek.com"
                : store.text("cloudUrl", "https://api.openai.com/v1").strip();
        return provider + "\n" + endpoint;
    }
    static synchronized void save(Store store, String value) throws Exception {
        save(store,value,endpointBinding(store));
    }
    static synchronized void save(Store store,String value,String binding)throws Exception{
        if (value.isBlank()) {
            store.prefs.edit().remove("encryptedKey").remove("keyEndpoint").apply();
            return;
        }
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, key());
        store.prefs.edit().putString("encryptedKey", Base64.encodeToString(cipher.getIV(), Base64.NO_WRAP) + ":"
                + Base64.encodeToString(cipher.doFinal(value.getBytes(StandardCharsets.UTF_8)), Base64.NO_WRAP))
                .putString("keyEndpoint", binding).apply();
    }
    static synchronized String read(Store store, String binding) throws Exception {
        String data = store.text("encryptedKey", "");
        if (data.isEmpty()) return "";
        if (!store.text("keyEndpoint", "").equals(binding)) {
            throw new IllegalArgumentException("接続先を変更しました。この接続先の API キーを設定してください");
        }
        String[] parts = data.split(":", 2);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, key(), new GCMParameterSpec(128, Base64.decode(parts[0], Base64.NO_WRAP)));
        return new String(cipher.doFinal(Base64.decode(parts[1], Base64.NO_WRAP)), StandardCharsets.UTF_8);
    }
    static synchronized void clear() throws Exception {
        KeyStore store = KeyStore.getInstance(KEYSTORE);
        store.load(null);
        store.deleteEntry(ALIAS);
    }
}
