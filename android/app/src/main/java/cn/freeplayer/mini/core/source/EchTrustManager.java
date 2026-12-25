package cn.freeplayer.mini.core.source;

import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;

import javax.net.ssl.X509TrustManager;

import org.conscrypt.NetworkSecurityPolicy;

/**
 * Wraps the platform trust manager. BoringSSL reports the TLS 1.3
 * authentication type as "GENERIC"; platform PKIX validators expect the real
 * key exchange name, so normalize it from the leaf key algorithm. The public
 * getNetworkSecurityPolicy() method is read by Conscrypt reflectively.
 */
public final class EchTrustManager implements X509TrustManager {
    private final X509TrustManager inner;
    private final EchPolicy policy = new EchPolicy();

    EchTrustManager(X509TrustManager inner) {
        this.inner = inner;
    }

    public NetworkSecurityPolicy getNetworkSecurityPolicy() {
        return policy;
    }

    @Override
    public X509Certificate[] getAcceptedIssuers() {
        return inner.getAcceptedIssuers();
    }

    @Override
    public void checkClientTrusted(X509Certificate[] chain, String authType) throws CertificateException {
        inner.checkClientTrusted(chain, normalize(chain, authType));
    }

    @Override
    public void checkServerTrusted(X509Certificate[] chain, String authType) throws CertificateException {
        inner.checkServerTrusted(chain, normalize(chain, authType));
    }

    private static String normalize(X509Certificate[] chain, String authType) {
        if (authType == null || !authType.equalsIgnoreCase("GENERIC")) return authType;
        if (chain == null || chain.length == 0 || chain[0] == null) return "ECDHE_ECDSA";
        String algorithm = chain[0].getPublicKey() == null ? "" : chain[0].getPublicKey().getAlgorithm();
        return "EC".equalsIgnoreCase(algorithm) ? "ECDHE_ECDSA" : "ECDHE_RSA";
    }
}
