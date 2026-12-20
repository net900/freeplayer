# 一起看：自建 MQTT 中继（可选）

App 默认用公共 EMQX（`wss://broker.emqx.io:8084/mqtt`）让不同 Wi-Fi 的朋友直接加入；
它只转发 8 位房号下的播放状态（片名/集数/进度），不传视频。公共 broker 的主题可被他人订阅，
只适合临时、朋友间使用。需要私密、稳定或企业内网时，用下面的方式自建。

## 1. Mosquitto（推荐，最轻）

服务器安装：

```bash
sudo apt install mosquitto mosquitto-clients
# 或者 Docker: docker run -d --name fp-mqtt -p 8084:8084 eclipse-mosquitto
```

`/etc/mosquitto/conf.d/freeplayer.conf`：

```conf
listener 8084
protocol websockets

# 内网/朋友间临时使用；公网务必改成 password_file + TLS。
allow_anonymous true
```

重启并检查 8084 端口：

```bash
sudo systemctl restart mosquitto
ss -lntp | grep 8084
```

公网部署请加 TLS（`certfile`/`keyfile`/`cafile`）和账号：

```conf
listener 8084
protocol websockets
allow_anonymous false
password_file /etc/mosquitto/passwd
certfile /etc/letsencrypt/live/example.com/fullchain.pem
keyfile /etc/letsencrypt/live/example.com/privkey.pem
```

```bash
sudo mosquitto_passwd -c /etc/mosquitto/passwd freeplayer
```

> 当前客户端只做匿名连接（CONNECT 不带用户名/密码）。要接带密码的 broker，需要给
> `MqttWsClient` 的 CONNECT 报文补 username/password 字段，或在反向代理层做 IP/令牌白名单。

## 2. EMQX（自带 Dashboard，适合多房间）

自建 EMQX 5 后在 Dashboard → 功能配置 → WebSocket 打开 8084 监听即可，不需要改客户端协议。
注意 EMQX 版本的许可证；只把它当中继服务，不把代码打进 App。

## 3. 让 App 指向自建地址

`app/build.gradle.kts` 的 `TOGETHER_RELAY_URL` 是唯一入口：

```kotlin
buildConfigField("String", "TOGETHER_RELAY_URL", "\"wss://mqtt.example.com:8084/mqtt\"")
```

重新构建安装即可。iOS 端把同一地址放入 `TogetherSession` 的 relay 参数。

## 4. 自检

用任意 MQTT 客户端（MQTTX、mosquitto_sub）订阅：

```bash
mosquitto_sub -h localhost -p 8084 -t 'fpmini/v1/+/state' -v
```

在 App 创建房间并发 hello 后，应每秒钟看到一条 `.../state` JSON。若没有：

1. 检查手机能否访问该域名/端口（`wss` 必须 TLS 证书有效）；
2. 检查 broker 的 WebSocket 监听和 `allow_anonymous`；
3. 房号是 8 位数字，主题固定为 `fpmini/v1/<房号>/state` 与 `/presence`；
4. 公共 broker 被网络屏蔽时，App 会提示“跨网络中继连接失败”，同 Wi-Fi 直连仍可用。