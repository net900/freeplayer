#include "FPEchBridge.h"

#include <arpa/inet.h>
#include <errno.h>
#include <fcntl.h>
#include <netinet/in.h>
#include <poll.h>
#include <stdbool.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/socket.h>
#include <sys/time.h>
#include <unistd.h>

#include <CoreFoundation/CoreFoundation.h>
#include <Security/Security.h>

// The SwiftNIO SSL package vendors BoringSSL with the CNIOBoringSSL prefix.
// We only declare the C ABI subset needed by this bridge so the app does not
// depend on BoringSSL headers being exposed by the package product.
typedef struct ssl_ctx_st SSL_CTX;
typedef struct ssl_st SSL;
typedef struct ssl_method_st SSL_METHOD;
typedef struct crypto_buffer_st CRYPTO_BUFFER;
typedef struct stack_st OPENSSL_STACK;

typedef enum {
    fp_ssl_verify_ok = 0,
    fp_ssl_verify_invalid = 1,
    fp_ssl_verify_retry = 2,
} fp_ssl_verify_result_t;

extern const SSL_METHOD *CNIOBoringSSL_TLS_method(void);
extern SSL_CTX *CNIOBoringSSL_SSL_CTX_new(const SSL_METHOD *method);
extern void CNIOBoringSSL_SSL_CTX_free(SSL_CTX *ctx);
extern SSL *CNIOBoringSSL_SSL_new(SSL_CTX *ctx);
extern void CNIOBoringSSL_SSL_free(SSL *ssl);
extern int CNIOBoringSSL_SSL_set_min_proto_version(SSL *ssl, uint16_t version);
extern int CNIOBoringSSL_SSL_set_max_proto_version(SSL *ssl, uint16_t version);
extern int CNIOBoringSSL_SSL_CTX_set_min_proto_version(SSL_CTX *ctx, uint16_t version);
extern int CNIOBoringSSL_SSL_CTX_set_max_proto_version(SSL_CTX *ctx, uint16_t version);
extern void CNIOBoringSSL_SSL_set_custom_verify(
    SSL *ssl, int mode,
    fp_ssl_verify_result_t (*callback)(SSL *ssl, uint8_t *out_alert));
extern int CNIOBoringSSL_SSL_set1_ech_config_list(
    SSL *ssl, const uint8_t *ech_config_list, size_t ech_config_list_len);
extern void CNIOBoringSSL_SSL_set_reject_unusable_ech_config(SSL *ssl, int enable);
extern void CNIOBoringSSL_SSL_get0_ech_name_override(
    const SSL *ssl, const char **out_name, size_t *out_name_len);
extern int CNIOBoringSSL_SSL_set_tlsext_host_name(SSL *ssl, const char *name);
extern int CNIOBoringSSL_SSL_set_alpn_protos(
    SSL *ssl, const uint8_t *protos, size_t protos_len);
extern int CNIOBoringSSL_SSL_set_fd(SSL *ssl, int fd);
extern int CNIOBoringSSL_SSL_connect(SSL *ssl);
extern int CNIOBoringSSL_SSL_read(SSL *ssl, void *buf, int num);
extern int CNIOBoringSSL_SSL_write(SSL *ssl, const void *buf, int num);
extern void CNIOBoringSSL_SSL_shutdown(SSL *ssl);
extern int CNIOBoringSSL_SSL_get_error(const SSL *ssl, int ret_code);
extern const OPENSSL_STACK *CNIOBoringSSL_SSL_get0_peer_certificates(const SSL *ssl);
extern size_t CNIOBoringSSL_OPENSSL_sk_num(const OPENSSL_STACK *sk);
extern void *CNIOBoringSSL_OPENSSL_sk_value(const OPENSSL_STACK *sk, size_t i);
extern const uint8_t *CNIOBoringSSL_CRYPTO_BUFFER_data(const CRYPTO_BUFFER *buf);
extern size_t CNIOBoringSSL_CRYPTO_BUFFER_len(const CRYPTO_BUFFER *buf);
extern uint32_t CNIOBoringSSL_ERR_get_error(void);
extern void CNIOBoringSSL_ERR_error_string_n(uint32_t packed_error, char *buf, size_t len);
extern void CNIOBoringSSL_ERR_clear_error(void);

#define FP_SSL_VERIFY_PEER 0x01
#define FP_TLS1_2_VERSION 0x0303
#define FP_TLS1_3_VERSION 0x0304
#define FP_SSL_ERROR_SSL 1
#define FP_SSL_ERROR_WANT_READ 2
#define FP_SSL_ERROR_WANT_WRITE 3
#define FP_SSL_ERROR_SYSCALL 5
#define FP_SSL_ERROR_ZERO_RETURN 6
#define FP_SSL_AD_BAD_CERTIFICATE 42

static _Thread_local const char *fp_verify_host = NULL;

static void fp_set_error(FpEchResponse *out, int code, const char *message) {
    if (!out) return;
    out->error_code = code;
    if (message) {
        strncpy(out->error, message, sizeof(out->error) - 1);
        out->error[sizeof(out->error) - 1] = '\0';
    } else {
        out->error[0] = '\0';
    }
}

static void fp_take_ssl_error(FpEchResponse *out, const char *prefix, int code) {
    char detail[384];
    detail[0] = '\0';
    uint32_t packed = CNIOBoringSSL_ERR_get_error();
    if (packed != 0) {
        char buffer[256];
        buffer[0] = '\0';
        CNIOBoringSSL_ERR_error_string_n(packed, buffer, sizeof(buffer));
        snprintf(detail, sizeof(detail), ": %s", buffer);
        while (CNIOBoringSSL_ERR_get_error() != 0) {}
    }
    char message[512];
    snprintf(message, sizeof(message), "%s%s", prefix, detail);
    fp_set_error(out, code, message);
}

static fp_ssl_verify_result_t fp_verify_callback(SSL *ssl, uint8_t *out_alert) {
    const char *override_name = NULL;
    size_t override_len = 0;
    CNIOBoringSSL_SSL_get0_ech_name_override(ssl, &override_name, &override_len);
    if (override_len > 0 || fp_verify_host == NULL || fp_verify_host[0] == '\0') {
        if (out_alert) *out_alert = FP_SSL_AD_BAD_CERTIFICATE;
        return fp_ssl_verify_invalid;
    }
    const OPENSSL_STACK *chain = CNIOBoringSSL_SSL_get0_peer_certificates(ssl);
    if (!chain) {
        if (out_alert) *out_alert = FP_SSL_AD_BAD_CERTIFICATE;
        return fp_ssl_verify_invalid;
    }
    size_t count = CNIOBoringSSL_OPENSSL_sk_num(chain);
    if (count == 0 || count > 32) {
        if (out_alert) *out_alert = FP_SSL_AD_BAD_CERTIFICATE;
        return fp_ssl_verify_invalid;
    }
    CFMutableArrayRef certs = CFArrayCreateMutable(kCFAllocatorDefault, 0, &kCFTypeArrayCallBacks);
    if (!certs) {
        if (out_alert) *out_alert = FP_SSL_AD_BAD_CERTIFICATE;
        return fp_ssl_verify_invalid;
    }
    for (size_t i = 0; i < count; i++) {
        const CRYPTO_BUFFER *buffer = (const CRYPTO_BUFFER *)CNIOBoringSSL_OPENSSL_sk_value(chain, i);
        if (!buffer) continue;
        const uint8_t *bytes = CNIOBoringSSL_CRYPTO_BUFFER_data(buffer);
        size_t length = CNIOBoringSSL_CRYPTO_BUFFER_len(buffer);
        if (!bytes || length == 0) continue;
        CFDataRef data = CFDataCreate(kCFAllocatorDefault, bytes, (CFIndex)length);
        if (!data) continue;
        SecCertificateRef cert = SecCertificateCreateWithData(kCFAllocatorDefault, data);
        CFRelease(data);
        if (cert) {
            CFArrayAppendValue(certs, cert);
            CFRelease(cert);
        }
    }
    if (CFArrayGetCount(certs) == 0) {
        CFRelease(certs);
        if (out_alert) *out_alert = FP_SSL_AD_BAD_CERTIFICATE;
        return fp_ssl_verify_invalid;
    }
    CFStringRef host = CFStringCreateWithCString(kCFAllocatorDefault, fp_verify_host, kCFStringEncodingUTF8);
    SecPolicyRef policy = host ? SecPolicyCreateSSL(true, host) : NULL;
    if (host) CFRelease(host);
    SecTrustRef trust = NULL;
    OSStatus createStatus = errSecParam;
    if (policy) {
        createStatus = SecTrustCreateWithCertificates(certs, policy, &trust);
        CFRelease(policy);
    }
    CFRelease(certs);
    if (createStatus != errSecSuccess || !trust) {
        if (out_alert) *out_alert = FP_SSL_AD_BAD_CERTIFICATE;
        return fp_ssl_verify_invalid;
    }
    CFErrorRef error = NULL;
    bool trusted = SecTrustEvaluateWithError(trust, &error);
    if (error) CFRelease(error);
    CFRelease(trust);
    if (!trusted) {
        if (out_alert) *out_alert = FP_SSL_AD_BAD_CERTIFICATE;
        return fp_ssl_verify_invalid;
    }
    return fp_ssl_verify_ok;
}

static int fp_connect_ipv4(const char *ip, int port, int timeout_ms, FpEchResponse *out) {
    int fd = socket(AF_INET, SOCK_STREAM, 0);
    if (fd < 0) {
        fp_set_error(out, 1, "socket() failed");
        return -1;
    }
    int one = 1;
    setsockopt(fd, SOL_SOCKET, SO_NOSIGPIPE, &one, sizeof(one));
    struct sockaddr_in address;
    memset(&address, 0, sizeof(address));
    address.sin_family = AF_INET;
    address.sin_port = htons((uint16_t)port);
    if (inet_pton(AF_INET, ip, &address.sin_addr) != 1) {
        close(fd);
        fp_set_error(out, 1, "invalid IPv4 address");
        return -1;
    }
    int flags = fcntl(fd, F_GETFL, 0);
    if (flags >= 0) fcntl(fd, F_SETFL, flags | O_NONBLOCK);
    int rc = connect(fd, (struct sockaddr *)&address, sizeof(address));
    if (rc < 0 && errno != EINPROGRESS) {
        close(fd);
        fp_set_error(out, 1, "TCP connect failed");
        return -1;
    }
    if (rc < 0) {
        struct pollfd pfd;
        memset(&pfd, 0, sizeof(pfd));
        pfd.fd = fd;
        pfd.events = POLLOUT;
        int ready = poll(&pfd, 1, timeout_ms);
        if (ready <= 0) {
            close(fd);
            fp_set_error(out, 5, ready == 0 ? "TCP connect timed out" : "TCP poll failed");
            return -1;
        }
        int so_error = 0;
        socklen_t len = sizeof(so_error);
        if (getsockopt(fd, SOL_SOCKET, SO_ERROR, &so_error, &len) != 0 || so_error != 0) {
            close(fd);
            fp_set_error(out, 1, "TCP connect failed");
            return -1;
        }
    }
    if (flags >= 0) fcntl(fd, F_SETFL, flags);
    struct timeval tv;
    int timeout = timeout_ms > 0 ? timeout_ms : 30000;
    tv.tv_sec = timeout / 1000;
    tv.tv_usec = (timeout % 1000) * 1000;
    setsockopt(fd, SOL_SOCKET, SO_RCVTIMEO, &tv, sizeof(tv));
    setsockopt(fd, SOL_SOCKET, SO_SNDTIMEO, &tv, sizeof(tv));
    return fd;
}

static int fp_append(uint8_t **buffer, size_t *capacity, size_t *length,
                     const uint8_t *data, size_t count, size_t limit) {
    if (count > limit - *length) return 0;
    if (*length + count > *capacity) {
        size_t next = *capacity * 2;
        if (next < *length + count) next = *length + count;
        if (next > limit) next = limit;
        uint8_t *grown = (uint8_t *)realloc(*buffer, next);
        if (!grown) return 0;
        *buffer = grown;
        *capacity = next;
    }
    memcpy(*buffer + *length, data, count);
    *length += count;
    return 1;
}

static int fp_https_request_impl(const char *ip, int port, const char *host,
                                 const uint8_t *request, size_t request_len,
                                 const uint8_t *ech_config, size_t ech_config_len,
                                 int use_ech, int timeout_ms, size_t max_bytes,
                                 FpEchResponse *out) {
    if (!out) return 1;
    memset(out, 0, sizeof(*out));
    if (!ip || !ip[0] || !host || !host[0] || !request || request_len == 0 ||
        (use_ech && (!ech_config || ech_config_len == 0)) ||
        port <= 0 || port > 65535 || max_bytes == 0) {
        fp_set_error(out, 2, use_ech ? "invalid ECH request parameters" : "invalid TLS request parameters");
        return 1;
    }
    int fd = fp_connect_ipv4(ip, port, timeout_ms, out);
    if (fd < 0) return 1;
    SSL_CTX *ctx = NULL;
    SSL *ssl = NULL;
    int result = 1;

    CNIOBoringSSL_ERR_clear_error();
    ctx = CNIOBoringSSL_SSL_CTX_new(CNIOBoringSSL_TLS_method());
    if (!ctx) {
        fp_take_ssl_error(out, "TLS context failed", 2);
        goto cleanup;
    }
    ssl = CNIOBoringSSL_SSL_new(ctx);
    if (!ssl) {
        fp_take_ssl_error(out, "TLS session failed", 2);
        goto cleanup;
    }
    if (use_ech) {
        if (!CNIOBoringSSL_SSL_set_min_proto_version(ssl, FP_TLS1_3_VERSION) ||
            !CNIOBoringSSL_SSL_set_max_proto_version(ssl, FP_TLS1_3_VERSION)) {
            fp_take_ssl_error(out, "TLS 1.3 setup failed", 2);
            goto cleanup;
        }
    } else {
        if (!CNIOBoringSSL_SSL_set_min_proto_version(ssl, FP_TLS1_2_VERSION) ||
            !CNIOBoringSSL_SSL_set_max_proto_version(ssl, FP_TLS1_3_VERSION)) {
            fp_take_ssl_error(out, "TLS version setup failed", 2);
            goto cleanup;
        }
    }
    CNIOBoringSSL_SSL_set_custom_verify(ssl, FP_SSL_VERIFY_PEER, fp_verify_callback);
    if (use_ech) {
        CNIOBoringSSL_SSL_set_reject_unusable_ech_config(ssl, 1);
        if (CNIOBoringSSL_SSL_set1_ech_config_list(ssl, ech_config, ech_config_len) != 1) {
            fp_take_ssl_error(out, "ECH config rejected", 2);
            goto cleanup;
        }
    }
    if (CNIOBoringSSL_SSL_set_tlsext_host_name(ssl, host) != 1) {
        fp_take_ssl_error(out, "SNI setup failed", 2);
        goto cleanup;
    }
    static const uint8_t alpn[] = {8, 'h', 't', 't', 'p', '/', '1', '.', '1'};
    if (CNIOBoringSSL_SSL_set_alpn_protos(ssl, alpn, sizeof(alpn)) != 0) {
        fp_take_ssl_error(out, "ALPN setup failed", 2);
        goto cleanup;
    }
    if (CNIOBoringSSL_SSL_set_fd(ssl, fd) != 1) {
        fp_take_ssl_error(out, "TLS socket setup failed", 2);
        goto cleanup;
    }
    fp_verify_host = host;
    int handshake = CNIOBoringSSL_SSL_connect(ssl);
    fp_verify_host = NULL;
    if (handshake != 1) {
        fp_take_ssl_error(out, "ECH handshake failed or rejected", 2);
        goto cleanup;
    }

    size_t written = 0;
    while (written < request_len) {
        int remaining = (int)((request_len - written) > 16384 ? 16384 : (request_len - written));
        int moved = CNIOBoringSSL_SSL_write(ssl, request + written, remaining);
        if (moved <= 0) {
            fp_take_ssl_error(out, "TLS write failed", 4);
            goto cleanup;
        }
        written += (size_t)moved;
    }

    size_t capacity = 65536;
    if (capacity > max_bytes + 1) capacity = max_bytes + 1;
    if (capacity < 4096) capacity = 4096;
    uint8_t *response = (uint8_t *)malloc(capacity);
    if (!response) {
        fp_set_error(out, 4, "out of memory");
        goto cleanup;
    }
    size_t used = 0;
    for (;;) {
        uint8_t chunk[16384];
        int got = CNIOBoringSSL_SSL_read(ssl, chunk, (int)sizeof(chunk));
        if (got > 0) {
            if (!fp_append(&response, &capacity, &used, chunk, (size_t)got, max_bytes)) {
                free(response);
                response = NULL;
                fp_set_error(out, 4, "ECH response exceeded byte budget");
                goto cleanup;
            }
            continue;
        }
        int err = CNIOBoringSSL_SSL_get_error(ssl, got);
        if (err == FP_SSL_ERROR_ZERO_RETURN) break;
        if (err == FP_SSL_ERROR_WANT_READ || err == FP_SSL_ERROR_WANT_WRITE) continue;
        if (err == FP_SSL_ERROR_SYSCALL) {
            if (used > 0) break;
            fp_set_error(out, errno == EAGAIN || errno == EWOULDBLOCK || errno == ETIMEDOUT ? 5 : 4,
                         errno == EAGAIN || errno == EWOULDBLOCK || errno == ETIMEDOUT
                             ? "ECH response timed out" : "ECH connection closed");
            free(response);
            response = NULL;
            goto cleanup;
        }
        fp_take_ssl_error(out, "TLS read failed", 4);
        free(response);
        response = NULL;
        goto cleanup;
    }
    if (used == 0) {
        free(response);
        fp_set_error(out, 4, "empty ECH response");
        goto cleanup;
    }
    out->data = response;
    out->length = used;
    out->error_code = 0;
    out->error[0] = '\0';
    result = 0;

cleanup:
    if (ssl) {
        CNIOBoringSSL_SSL_shutdown(ssl);
        CNIOBoringSSL_SSL_free(ssl);
    }
    if (ctx) CNIOBoringSSL_SSL_CTX_free(ctx);
    close(fd);
    return result;
}

int fp_ech_https_request(const char *ip, int port, const char *host,
                         const uint8_t *request, size_t request_len,
                         const uint8_t *ech_config, size_t ech_config_len,
                         int timeout_ms, size_t max_bytes,
                         FpEchResponse *out) {
    return fp_https_request_impl(ip, port, host, request, request_len,
                                 ech_config, ech_config_len, 1,
                                 timeout_ms, max_bytes, out);
}

int fp_tls_https_request(const char *ip, int port, const char *host,
                         const uint8_t *request, size_t request_len,
                         int timeout_ms, size_t max_bytes,
                         FpEchResponse *out) {
    return fp_https_request_impl(ip, port, host, request, request_len,
                                 NULL, 0, 0,
                                 timeout_ms, max_bytes, out);
}

const char *fp_ech_error_string(const FpEchResponse *out) {
    if (!out) return "";
    return out->error;
}

void fp_ech_free(FpEchResponse *out) {
    if (!out) return;
    if (out->data) {
        free(out->data);
        out->data = NULL;
    }
    out->length = 0;
}

extern void *CNIOBoringSSL_d2i_AutoPrivateKey(void **out, const uint8_t **inp, long len);
extern void CNIOBoringSSL_EVP_PKEY_free(void *pkey);
extern int CNIOBoringSSL_SSL_CTX_use_certificate_ASN1(SSL_CTX *ctx, size_t der_len,
                                                       const uint8_t *der);
extern int CNIOBoringSSL_SSL_CTX_use_PrivateKey(SSL_CTX *ctx, void *pkey);
extern int CNIOBoringSSL_SSL_CTX_check_private_key(const SSL_CTX *ctx);
extern void CNIOBoringSSL_SSL_CTX_set_alpn_select_cb(
    SSL_CTX *ctx,
    int (*cb)(SSL *ssl, const uint8_t **out, uint8_t *out_len,
              const uint8_t *in, unsigned in_len, void *arg),
    void *arg);
extern int CNIOBoringSSL_SSL_accept(SSL *ssl);

typedef struct FpEchTlsServer FpEchTlsServer;
typedef struct FpEchTlsConn FpEchTlsConn;

struct FpEchTlsServer {
    SSL_CTX *ctx;
};

struct FpEchTlsConn {
    SSL *ssl;
};

static int fp_server_alpn_cb(SSL *ssl, const uint8_t **out, uint8_t *out_len,
                             const uint8_t *in, unsigned in_len, void *arg) {
    (void)ssl;
    (void)arg;
    static const uint8_t http11[] = {'h', 't', 't', 'p', '/', '1', '.', '1'};
    unsigned i = 0;
    while (i < in_len) {
        unsigned len = in[i++];
        if (len == 0 || i + len > in_len) break;
        if (len == sizeof(http11) && memcmp(in + i, http11, len) == 0) {
            *out = in + i;
            *out_len = (uint8_t)len;
            return 0;
        }
        i += len;
    }
    return 3; /* SSL_TLSEXT_ERR_NOACK */
}

void *fp_tls_server_new(const uint8_t *cert_der, size_t cert_len,
                                  const uint8_t *key_der, size_t key_len,
                                  char *error, size_t error_len) {
    if (error && error_len > 0) error[0] = '\0';
    if (!cert_der || cert_len == 0 || !key_der || key_len == 0) {
        if (error && error_len > 0) snprintf(error, error_len, "missing certificate or key");
        return NULL;
    }
    CNIOBoringSSL_ERR_clear_error();
    FpEchTlsServer *server = (FpEchTlsServer *)calloc(1, sizeof(FpEchTlsServer));
    if (!server) {
        if (error && error_len > 0) snprintf(error, error_len, "out of memory");
        return NULL;
    }
    server->ctx = CNIOBoringSSL_SSL_CTX_new(CNIOBoringSSL_TLS_method());
    if (!server->ctx) {
        free(server);
        if (error && error_len > 0) snprintf(error, error_len, "TLS context failed");
        return NULL;
    }
    CNIOBoringSSL_SSL_CTX_set_min_proto_version(server->ctx, FP_TLS1_2_VERSION);
    CNIOBoringSSL_SSL_CTX_set_max_proto_version(server->ctx, FP_TLS1_3_VERSION);
    CNIOBoringSSL_SSL_CTX_set_alpn_select_cb(server->ctx, fp_server_alpn_cb, NULL);
    if (CNIOBoringSSL_SSL_CTX_use_certificate_ASN1(server->ctx, cert_len, cert_der) != 1) {
        char detail[256];
        detail[0] = '\0';
        uint32_t packed = CNIOBoringSSL_ERR_get_error();
        if (packed) CNIOBoringSSL_ERR_error_string_n(packed, detail, sizeof(detail));
        if (error && error_len > 0) snprintf(error, error_len, "certificate rejected: %s", detail);
        CNIOBoringSSL_SSL_CTX_free(server->ctx);
        free(server);
        return NULL;
    }
    const uint8_t *cursor = key_der;
    void *pkey = CNIOBoringSSL_d2i_AutoPrivateKey(NULL, &cursor, (long)key_len);
    if (!pkey) {
        if (error && error_len > 0) snprintf(error, error_len, "private key rejected");
        CNIOBoringSSL_SSL_CTX_free(server->ctx);
        free(server);
        return NULL;
    }
    int keyOk = CNIOBoringSSL_SSL_CTX_use_PrivateKey(server->ctx, pkey);
    CNIOBoringSSL_EVP_PKEY_free(pkey);
    if (keyOk != 1 || CNIOBoringSSL_SSL_CTX_check_private_key(server->ctx) != 1) {
        if (error && error_len > 0) snprintf(error, error_len, "private key mismatch");
        CNIOBoringSSL_SSL_CTX_free(server->ctx);
        free(server);
        return NULL;
    }
    return server;
}

void fp_tls_server_free(void *rawServer) {
    FpEchTlsServer *server = (FpEchTlsServer *)rawServer;
    if (!server) return;
    if (server->ctx) CNIOBoringSSL_SSL_CTX_free(server->ctx);
    free(server);
}

void *fp_tls_server_accept(void *rawServer, int fd, int timeout_ms,
                                   char *error, size_t error_len) {
    if (error && error_len > 0) error[0] = '\0';
    FpEchTlsServer *server = (FpEchTlsServer *)rawServer;
    if (!server || !server->ctx || fd < 0) return NULL;
    if (timeout_ms > 0) {
        struct timeval tv;
        tv.tv_sec = timeout_ms / 1000;
        tv.tv_usec = (timeout_ms % 1000) * 1000;
        setsockopt(fd, SOL_SOCKET, SO_RCVTIMEO, &tv, sizeof(tv));
        setsockopt(fd, SOL_SOCKET, SO_SNDTIMEO, &tv, sizeof(tv));
    }
    SSL *ssl = CNIOBoringSSL_SSL_new(server->ctx);
    if (!ssl) {
        if (error && error_len > 0) snprintf(error, error_len, "TLS session failed");
        return NULL;
    }
    if (CNIOBoringSSL_SSL_set_fd(ssl, fd) != 1) {
        CNIOBoringSSL_SSL_free(ssl);
        if (error && error_len > 0) snprintf(error, error_len, "TLS fd setup failed");
        return NULL;
    }
    if (CNIOBoringSSL_SSL_accept(ssl) != 1) {
        char detail[256];
        detail[0] = '\0';
        uint32_t packed = CNIOBoringSSL_ERR_get_error();
        if (packed) CNIOBoringSSL_ERR_error_string_n(packed, detail, sizeof(detail));
        if (error && error_len > 0) snprintf(error, error_len, "TLS accept failed: %s", detail);
        CNIOBoringSSL_SSL_free(ssl);
        return NULL;
    }
    FpEchTlsConn *conn = (FpEchTlsConn *)calloc(1, sizeof(FpEchTlsConn));
    if (!conn) {
        CNIOBoringSSL_SSL_shutdown(ssl);
        CNIOBoringSSL_SSL_free(ssl);
        if (error && error_len > 0) snprintf(error, error_len, "out of memory");
        return NULL;
    }
    conn->ssl = ssl;
    return conn;
}

void fp_tls_conn_free(void *rawConn) {
    FpEchTlsConn *conn = (FpEchTlsConn *)rawConn;
    if (!conn) return;
    if (conn->ssl) {
        CNIOBoringSSL_SSL_shutdown(conn->ssl);
        CNIOBoringSSL_SSL_free(conn->ssl);
    }
    free(conn);
}

int fp_tls_conn_read(void *rawConn, uint8_t *buffer, int capacity,
                     char *error, size_t error_len) {
    if (error && error_len > 0) error[0] = '\0';
    FpEchTlsConn *conn = (FpEchTlsConn *)rawConn;
    if (!conn || !conn->ssl || !buffer || capacity <= 0) return -1;
    for (;;) {
        int got = CNIOBoringSSL_SSL_read(conn->ssl, buffer, capacity);
        if (got > 0) return got;
        int err = CNIOBoringSSL_SSL_get_error(conn->ssl, got);
        if (err == FP_SSL_ERROR_ZERO_RETURN) return 0;
        if (err == FP_SSL_ERROR_WANT_READ || err == FP_SSL_ERROR_WANT_WRITE) {
            if (error && error_len > 0) snprintf(error, error_len, "TLS read would block");
            return -1;
        }
        if (err == FP_SSL_ERROR_SYSCALL) {
            if (errno == EAGAIN || errno == EWOULDBLOCK || errno == ETIMEDOUT) {
                if (error && error_len > 0) snprintf(error, error_len, "TLS read timed out");
            } else if (got == 0 || errno == 0 || errno == ECONNRESET) {
                return 0;
            } else if (error && error_len > 0) {
                snprintf(error, error_len, "TLS read failed");
            }
            return -1;
        }
        if (error && error_len > 0) {
            char detail[192];
            detail[0] = '\0';
            uint32_t packed = CNIOBoringSSL_ERR_get_error();
            if (packed) CNIOBoringSSL_ERR_error_string_n(packed, detail, sizeof(detail));
            snprintf(error, error_len, "TLS read failed: %s", detail);
        }
        return -1;
    }
}

int fp_tls_conn_write(void *rawConn, const uint8_t *buffer, int length,
                      char *error, size_t error_len) {
    if (error && error_len > 0) error[0] = '\0';
    FpEchTlsConn *conn = (FpEchTlsConn *)rawConn;
    if (!conn || !conn->ssl || !buffer || length < 0) return -1;
    int written = 0;
    while (written < length) {
        int moved = CNIOBoringSSL_SSL_write(conn->ssl, buffer + written, length - written);
        if (moved > 0) {
            written += moved;
            continue;
        }
        int err = CNIOBoringSSL_SSL_get_error(conn->ssl, moved);
        if (err == FP_SSL_ERROR_WANT_READ || err == FP_SSL_ERROR_WANT_WRITE) {
            if (error && error_len > 0) snprintf(error, error_len, "TLS write would block");
            return -1;
        }
        if (error && error_len > 0) snprintf(error, error_len, "TLS write failed");
        return -1;
    }
    return 0;
}
