package dev.novelinlay;

import com.intellij.credentialStore.CredentialAttributes;
import com.intellij.credentialStore.Credentials;
import com.intellij.ide.passwordSafe.PasswordSafe;
import com.intellij.openapi.application.ApplicationManager;
import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.URI;
import java.util.List;

/** Secure IDE credential storage and proxy-aware HTTP connection opener for Z-Library. */
final class ZlibCredentials {
    private static final String ACCOUNT_SLOT = "session";
    private static final CredentialAttributes ATTRIBUTES =
            new CredentialAttributes("dev.novelinlay.zlib", ACCOUNT_SLOT);

    private ZlibCredentials() { }

    static String encodePayload(String userId, String userKey) {
        if (userId == null || userId.isBlank() || userKey == null || userKey.isBlank()) {
            throw new IllegalArgumentException("Z-Library 凭据不能为空。");
        }
        return userId.strip() + ":" + userKey.strip();
    }

    static ZlibSource.Session decodePayload(String domain, String payload) {
        if (payload == null || payload.isBlank()) return null;
        int sep = payload.indexOf(':');
        if (sep <= 0 || sep >= payload.length() - 1) return null;
        String userId = payload.substring(0, sep).strip();
        String userKey = payload.substring(sep + 1).strip();
        if (userId.isEmpty() || userKey.isEmpty()) return null;
        return new ZlibSource.Session(domain, userId, userKey);
    }

    static ZlibSource.Session loadSession(String domain) {
        if (ApplicationManager.getApplication() == null) return null;
        Credentials creds = PasswordSafe.getInstance().get(ATTRIBUTES);
        if (creds == null) return null;
        return decodePayload(domain, creds.getPasswordAsString());
    }

    static void save(String userId, String userKey) {
        if (ApplicationManager.getApplication() == null) return;
        PasswordSafe.getInstance().set(ATTRIBUTES, new Credentials(ACCOUNT_SLOT, encodePayload(userId, userKey)));
    }

    static void clear() {
        if (ApplicationManager.getApplication() == null) return;
        PasswordSafe.getInstance().set(ATTRIBUTES, null);
    }

    static HttpURLConnection openConnection(URI uri) throws IOException {
        ProxySelector selector = ProxySelector.getDefault();
        if (selector != null) {
            List<Proxy> proxies = selector.select(uri);
            if (proxies != null && !proxies.isEmpty()) {
                return (HttpURLConnection) uri.toURL().openConnection(proxies.getFirst());
            }
        }
        return (HttpURLConnection) uri.toURL().openConnection();
    }
}
