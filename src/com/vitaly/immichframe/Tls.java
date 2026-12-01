package com.vitaly.immichframe;

import android.content.Context;
import android.util.Log;

import java.io.InputStream;
import java.net.Socket;
import java.security.KeyStore;
import java.security.SecureRandom;
import java.security.cert.CertificateException;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;

import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509TrustManager;

/**
 * TLS support for a 2013 device.
 *
 * Android 4.2 ships a CA store frozen at 2012: no ISRG Root X1, so every Let's Encrypt
 * certificate fails with "Trust anchor for certification path not found", and its default
 * protocols negotiate TLS 1.0 only.
 *
 * What this does: trusts the anchors bundled in assets/trust/*.pem IN ADDITION to whatever
 * the platform already trusts (so old certificates keep working), and forces TLS 1.2.
 * It never accepts an unverified certificate - a host that is not chained to a known anchor
 * still fails, which is the point.
 */
public final class Tls {

    private static final String TAG = "ImmichFrame";
    private static final String DIR = "trust";

    private static SSLSocketFactory factory;
    private static String problem;

    private Tls() {
    }

    /** Call once at startup; safe to call repeatedly. */
    public static synchronized void init(Context ctx) {
        if (factory != null || ctx == null) {
            return;
        }
        try {
            KeyStore anchors = KeyStore.getInstance(KeyStore.getDefaultType());
            anchors.load(null, null);
            CertificateFactory cf = CertificateFactory.getInstance("X.509");

            String[] files = ctx.getAssets().list(DIR);
            int loaded = 0;
            if (files != null) {
                for (String f : files) {
                    if (!f.endsWith(".pem") && !f.endsWith(".crt")) {
                        continue;
                    }
                    InputStream in = ctx.getAssets().open(DIR + "/" + f);
                    try {
                        for (java.security.cert.Certificate cert : cf.generateCertificates(in)) {
                            anchors.setCertificateEntry("bundled-" + loaded, cert);
                            loaded++;
                        }
                    } finally {
                        in.close();
                    }
                }
            }
            if (loaded == 0) {
                problem = "no bundled anchors found in assets/" + DIR;
                Log.w(TAG, problem);
                return;
            }

            TrustManagerFactory bundledTmf = TrustManagerFactory.getInstance("X509");
            bundledTmf.init(anchors);
            TrustManagerFactory platformTmf = TrustManagerFactory.getInstance("X509");
            platformTmf.init((KeyStore) null);

            X509TrustManager bundled = firstX509(bundledTmf.getTrustManagers());
            X509TrustManager platform = firstX509(platformTmf.getTrustManagers());
            if (bundled == null) {
                problem = "bundled trust manager unavailable";
                Log.w(TAG, problem);
                return;
            }

            SSLContext sc = SSLContext.getInstance("TLS");
            sc.init(null, new TrustManager[]{new Either(bundled, platform)}, new SecureRandom());
            factory = new Tls12(sc.getSocketFactory());
            Log.i(TAG, "TLS ready, " + loaded + " bundled anchor(s) + platform store");
        } catch (Exception e) {
            problem = "TLS setup failed: " + e;
            Log.w(TAG, problem);
            factory = null;
        }
    }

    /** Applies the factory to an https connection; leaves http untouched. */
    public static void apply(HttpsURLConnection c) {
        SSLSocketFactory f = factory;
        if (f != null) {
            c.setSSLSocketFactory(f);
        }
    }

    /** Human-readable reason https is not usable, or null. */
    public static String problem() {
        return problem;
    }

    private static X509TrustManager firstX509(TrustManager[] tms) {
        if (tms != null) {
            for (TrustManager tm : tms) {
                if (tm instanceof X509TrustManager) {
                    return (X509TrustManager) tm;
                }
            }
        }
        return null;
    }

    /** Accepts a chain only if the bundled anchors or the platform store vouch for it. */
    private static final class Either implements X509TrustManager {
        private final X509TrustManager bundled;
        private final X509TrustManager platform;

        Either(X509TrustManager bundled, X509TrustManager platform) {
            this.bundled = bundled;
            this.platform = platform;
        }

        public void checkClientTrusted(X509Certificate[] chain, String authType)
                throws CertificateException {
            bundled.checkClientTrusted(chain, authType);
        }

        public void checkServerTrusted(X509Certificate[] chain, String authType)
                throws CertificateException {
            try {
                bundled.checkServerTrusted(chain, authType);
            } catch (CertificateException e) {
                if (platform == null) {
                    throw e;
                }
                platform.checkServerTrusted(chain, authType);
            }
        }

        public X509Certificate[] getAcceptedIssuers() {
            List<X509Certificate> all = new ArrayList<X509Certificate>();
            if (bundled.getAcceptedIssuers() != null) {
                all.addAll(Arrays.asList(bundled.getAcceptedIssuers()));
            }
            if (platform != null && platform.getAcceptedIssuers() != null) {
                all.addAll(Arrays.asList(platform.getAcceptedIssuers()));
            }
            return all.toArray(new X509Certificate[all.size()]);
        }
    }

    /** Forces TLS 1.2 where the device supports it, without disabling what it does not. */
    private static final class Tls12 extends SSLSocketFactory {
        private final SSLSocketFactory d;

        Tls12(SSLSocketFactory delegate) {
            this.d = delegate;
        }

        private Socket tune(Socket s) {
            if (s instanceof SSLSocket) {
                SSLSocket ss = (SSLSocket) s;
                LinkedHashSet<String> ok = new LinkedHashSet<String>(
                        Arrays.asList(ss.getSupportedProtocols()));
                List<String> want = new ArrayList<String>();
                for (String p : new String[]{"TLSv1.2", "TLSv1.1", "TLSv1"}) {
                    if (ok.contains(p)) {
                        want.add(p);
                    }
                }
                if (!want.isEmpty()) {
                    ss.setEnabledProtocols(want.toArray(new String[want.size()]));
                }
            }
            return s;
        }

        public String[] getDefaultCipherSuites() {
            return d.getDefaultCipherSuites();
        }

        public String[] getSupportedCipherSuites() {
            return d.getSupportedCipherSuites();
        }

        public Socket createSocket(Socket s, String host, int port, boolean autoClose)
                throws java.io.IOException {
            return tune(d.createSocket(s, host, port, autoClose));
        }

        public Socket createSocket(String host, int port) throws java.io.IOException {
            return tune(d.createSocket(host, port));
        }

        public Socket createSocket(String host, int port, java.net.InetAddress localHost,
                                   int localPort) throws java.io.IOException {
            return tune(d.createSocket(host, port, localHost, localPort));
        }

        public Socket createSocket(java.net.InetAddress host, int port)
                throws java.io.IOException {
            return tune(d.createSocket(host, port));
        }

        public Socket createSocket(java.net.InetAddress address, int port,
                                   java.net.InetAddress localAddress, int localPort)
                throws java.io.IOException {
            return tune(d.createSocket(address, port, localAddress, localPort));
        }
    }
}
