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
    private static final CredentialAttributes ATTRIBUTES =
            new CredentialAttributes("dev.novelinlay.zlib", "session");

    private ZlibCredentials() { }

    static Credentials load() {
        if (ApplicationManager.getApplication() == null) return null;
        return PasswordSafe.getInstance().get(ATTRIBUTES);
    }

    static ZlibSource.Session loadSession(String domain) {
        Credentials creds = load();
        if (creds == null) return null;
        String userId = creds.getUserName();
        String userKey = creds.getPasswordAsString();
        if (userId == null || userId.isBlank() || userKey == null || userKey.isBlank()) return null;
        return new ZlibSource.Session(domain, userId.strip(), userKey.strip());
    }

    static void save(String userId, String userKey) {
        if (ApplicationManager.getApplication() == null) return;
        PasswordSafe.getInstance().set(ATTRIBUTES, new Credentials(userId.strip(), userKey.strip()));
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
