#ifndef FP_ECH_BRIDGE_H
#define FP_ECH_BRIDGE_H

#include <stddef.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

/// Minimal TLS server used by the loopback CONNECT verification proxy.
/// The certificate and private key are DER encoded and supplied by Swift.
void *fp_tls_server_new(const uint8_t *cert_der, size_t cert_len,
                        const uint8_t *key_der, size_t key_len,
                        char *error, size_t error_len);
void fp_tls_server_free(void *server);
void *fp_tls_server_accept(void *server, int fd, int timeout_ms,
                           char *error, size_t error_len);
void fp_tls_conn_free(void *conn);
int fp_tls_conn_read(void *conn, uint8_t *buffer, int capacity,
                     char *error, size_t error_len);
int fp_tls_conn_write(void *conn, const uint8_t *buffer, int length,
                      char *error, size_t error_len);

void fp_wk_set_ech_proxy(void *store, uint16_t port, const char *target_host);
void fp_wk_clear_ech_proxy(void *store);

typedef struct FpEchResponse {
    uint8_t *data;
    size_t length;
    int error_code;
    char error[512];
} FpEchResponse;

/// Performs one blocking TLS 1.3 + ECH HTTPS request to the given IPv4 edge.
/// The caller supplies a complete HTTP/1.1 request (including Host and
/// Connection: close). Certificate verification uses the system trust store and
/// the true host; ECH rejection fails closed without falling back to plaintext
/// SNI. The returned response bytes are the raw decrypted HTTP/1.1 response.
int fp_ech_https_request(const char *ip, int port, const char *host,
                         const uint8_t *request, size_t request_len,
                         const uint8_t *ech_config, size_t ech_config_len,
                         int timeout_ms, size_t max_bytes,
                         FpEchResponse *out);

/// Performs one blocking HTTPS (TLS 1.2/1.3, no ECH) request to a pinned IPv4
/// endpoint for DoH bootstrap. SNI and certificate verification still use the
/// real DoH hostname, so DNS poisoning cannot redirect the bootstrap endpoint.
int fp_tls_https_request(const char *ip, int port, const char *host,
                         const uint8_t *request, size_t request_len,
                         int timeout_ms, size_t max_bytes,
                         FpEchResponse *out);

const char *fp_ech_error_string(const FpEchResponse *out);
void fp_ech_free(FpEchResponse *out);

#ifdef __cplusplus
}
#endif

#endif
