#import <Foundation/Foundation.h>
#import <Network/Network.h>
#import <WebKit/WebKit.h>

void fp_wk_set_ech_proxy(void *storePointer, uint16_t port, const char *targetHost) {
    if (storePointer == NULL || targetHost == NULL || port == 0) return;
    WKWebsiteDataStore *store = (__bridge WKWebsiteDataStore *)storePointer;
    NSString *portText = [NSString stringWithFormat:@"%u", (unsigned)port];
    nw_endpoint_t endpoint = nw_endpoint_create_host("127.0.0.1", portText.UTF8String);
    if (endpoint == NULL) return;
    nw_proxy_config_t config = nw_proxy_config_create_http_connect(endpoint, NULL);
    if (config == NULL) return;
    NSString *host = [NSString stringWithUTF8String:targetHost].lowercaseString;
    if (host.length == 0) return;
    nw_proxy_config_add_match_domain(config, host.UTF8String);
    nw_proxy_config_add_match_domain(config, "challenges.cloudflare.com");
    nw_proxy_config_add_match_domain(config, "cloudflareinsights.com");
    nw_proxy_config_add_match_domain(config, "static.cloudflareinsights.com");
    nw_proxy_config_add_match_domain(config, "www.cloudflare.com");
    nw_proxy_config_add_excluded_domain(config, "localhost");
    void (^apply)(void) = ^{
        store.proxyConfigurations = @[];
        store.proxyConfigurations = @[config];
    };
    if ([NSThread isMainThread]) apply();
    else dispatch_sync(dispatch_get_main_queue(), apply);
}

void fp_wk_clear_ech_proxy(void *storePointer) {
    if (storePointer == NULL) return;
    WKWebsiteDataStore *store = (__bridge WKWebsiteDataStore *)storePointer;
    void (^clear)(void) = ^{
        store.proxyConfigurations = @[];
    };
    if ([NSThread isMainThread]) clear();
    else dispatch_sync(dispatch_get_main_queue(), clear);
}
