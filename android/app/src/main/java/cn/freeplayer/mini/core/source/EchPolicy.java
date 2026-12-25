package cn.freeplayer.mini.core.source;

import org.conscrypt.DomainEncryptionMode;
import org.conscrypt.NetworkSecurityPolicy;
import org.conscrypt.metrics.CertificateTransparencyVerificationReason;

/** Forces Conscrypt's ECH handshake path for the dedicated ECH client. */
 public final class EchPolicy implements NetworkSecurityPolicy {
    @Override
    public boolean isCertificateTransparencyVerificationRequired(String hostname) {
        return false;
    }

    @Override
    public CertificateTransparencyVerificationReason getCertificateTransparencyVerificationReason(String hostname) {
        return CertificateTransparencyVerificationReason.UNKNOWN;
    }

    @Override
    public DomainEncryptionMode getDomainEncryptionMode(String hostname) {
        return DomainEncryptionMode.REQUIRED;
    }
}
