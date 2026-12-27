#ifndef FP_ECH_BRIDGE_H
#define FP_ECH_BRIDGE_H

#include <stddef.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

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

const char *fp_ech_error_string(const FpEchResponse *out);
void fp_ech_free(FpEchResponse *out);

#ifdef __cplusplus
}
#endif

#endif
