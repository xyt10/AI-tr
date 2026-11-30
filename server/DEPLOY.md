# 译声后端部署教程

从一台空服务器开始，做完后你会得到一个 `https://api.你的域名` 的后端，iOS 和安卓 App 都连它。熟练的话半小时，第一次做留出一小时。

教程里的示例值，照抄前要换成你自己的：

| 示例 | 含义 |
|---|---|
| `203.0.113.10` | 服务器的公网 IP |
| `api.yourdomain.com` | 给后端用的域名 |
| `/opt/yisheng` | 代码在服务器上的位置 |

命令前标注了在哪里执行：**【本机】** 是你的 Mac，**【服务器】** 是 SSH 登录后的服务器。服务器命令按 root 用户写，不是 root 就在前面加 `sudo`。

## 准备清单

| 要准备的 | 说明 |
|---|---|
| 一台 Linux 服务器 | 1 核 1G 内存、20G 硬盘就够。系统选 **Ubuntu 24.04**。要看的是带宽：每一路同时进行的传译占上下行各约 1 Mbps，按同时在线人数留够；流量按默认的每日总上限算，每月最多约 140 GB |
| 一个域名 | 用它的子域名，例如 `api.yourdomain.com` |
| OpenAI API Key | 账户里要有余额。传译按 $0.034/分钟计费 |
| 一个能发信的 SMTP 账号 | 找回密码发验证码用。**没有它服务启动不了** |

## 第 1 步：选服务器

地区是唯一要紧的选择：**服务器必须在 OpenAI 支持的地区**，因为中转线路是服务器替用户去连 OpenAI。

- 中国大陆和香港的服务器不行（OpenAI 不向这两地提供 API，以它官网的支持地区列表为准）。
- 用户主要在大陆的话，选日本、新加坡或美国西海岸，延迟比较低。
- 服务器在境外，域名不需要备案。

买好后在云厂商控制台的**安全组 / 防火墙**里放行 TCP `22`（SSH）、`80` 和 `443`（HTTPS）。**不要放行 8787**，后端只在服务器内部监听。

## 第 2 步：域名解析

在域名服务商那里加一条记录：

| 类型 | 主机记录 | 记录值 |
|---|---|---|
| A | `api` | `203.0.113.10` |

**【本机】** 确认解析生效（输出应是你的服务器 IP）：

```bash
dig +short api.yourdomain.com
```

没生效先别往下做第 7 步，证书申请会失败。

## 第 3 步：安装 Docker 和 Caddy

**【本机】** 登录服务器：

```bash
ssh root@203.0.113.10
```

**【服务器】** 安装 Docker（官方安装脚本）：

```bash
curl -fsSL https://get.docker.com | sh
```

**【服务器】** 安装 Caddy。它负责 HTTPS，证书自动申请和续期：

```bash
apt update && apt install -y caddy
```

两者装完都会开机自启。其他系统的装法见 [Docker](https://docs.docker.com/engine/install/) 和 [Caddy](https://caddyserver.com/docs/install) 的官方文档。

## 第 4 步：上传代码

**【本机】** 在项目根目录（有 `server/` 的那一层）执行：

```bash
rsync -av --exclude node_modules --exclude data --exclude .env server/ root@203.0.113.10:/opt/yisheng/
```

三个 `--exclude` 不要省：`data` 是你本机的开发数据库（里面有测试账号），`.env` 是本机配置，这两样都不该上线。

## 第 5 步：填写配置

**【服务器】**

```bash
cd /opt/yisheng && cp .env.example .env && chmod 600 .env
```

先生成两个随机值备用：

```bash
openssl rand -base64 48
```

```bash
openssl rand -hex 6
```

第一个当 `JWT_SECRET`，第二个当邀请码。然后编辑配置：

```bash
nano .env
```

| 项 | 填什么 |
|---|---|
| `OPENAI_API_KEY` | 你的 OpenAI 密钥 |
| `JWT_SECRET` | 上面生成的第一个值。**以后不要换**，换了所有用户都要重新登录 |
| `TRUST_PROXY` | 改成 `true`。不改的话所有用户会被当成同一个 IP，很快全员被限流 |
| `INVITE_CODE` | 上面生成的第二个值。只有知道它的人能注册。留空就是任何人都能注册、都能花你的额度 |
| `SMTP_URL` | 发信服务地址，见下 |
| `MAIL_FROM` | 发件人，见下 |
| `DAILY_MINUTES_LIMIT` | 每人每天可用分钟数，默认 60（约 $2） |
| `GLOBAL_DAILY_MINUTES_LIMIT` | 所有人加起来每天的上限，默认 600（约 $20）。这是你每天账单的封顶 |
| `DIRECT_ROUTE` | 保持 `false`。含义见 [README](../README.md) 的“安全与防刷” |
| `DATABASE_PATH` | **保持注释状态**，不要动 |

其余的不用改。

### 发信配置怎么填

`SMTP_URL` 的格式是 `smtps://用户名:密码@服务器:465`。几种常见服务的写法（以服务商自己的文档为准）：

| 服务 | `SMTP_URL` | `MAIL_FROM` |
|---|---|---|
| Resend | `smtps://resend:你的APIKey@smtp.resend.com:465` | 你在 Resend 验证过的域名下的地址 |
| 阿里云邮件推送 | `smtps://发信地址:SMTP密码@smtpdm.aliyun.com:465` | 同一个发信地址 |
| QQ 邮箱 | `smtps://你的QQ号%40qq.com:授权码@smtp.qq.com:465` | 这个 QQ 邮箱本身 |

三个容易错的地方：

- **用户名或密码里有 `@`、`:`、`/`、`#` 等符号时要做 URL 编码**。最常见的是用户名本身是邮箱：`@` 要写成 `%40`，如上面 QQ 邮箱的例子。
- 端口 465 用 `smtps://`，端口 587 用 `smtp://`。不要用 25 端口，云服务器普遍封了它。
- `MAIL_FROM` 必须是这个 SMTP 账号有权使用的发件地址，否则服务商会拒发。可以带显示名：`译声 <no-reply@yourdomain.com>`。

## 第 6 步：构建并启动

**【服务器】**（在 `/opt/yisheng` 里）

```bash
docker build -t yisheng-server .
```

```bash
docker run -d --name yisheng --restart unless-stopped -p 127.0.0.1:8787:8787 -v yisheng-data:/data --env-file .env yisheng-server
```

确认启动成功，应返回 `{"ok":true}`：

```bash
curl http://127.0.0.1:8787/health
```

没有返回的话看日志。配置缺了什么，日志最后几行会用中文直接说明：

```bash
docker logs yisheng
```

账号数据存在名为 `yisheng-data` 的数据卷里，删掉、重建容器都不会丢。

## 第 7 步：开通 HTTPS

**【服务器】** 把 Caddy 的配置换成下面这三行（域名换成你的）：

```bash
nano /etc/caddy/Caddyfile
```

```
api.yourdomain.com {
    reverse_proxy 127.0.0.1:8787
}
```

如果这台服务器上的 Caddy 已经在给别的网站用，就不要清空原文件，把这三行加在后面。

让配置生效：

```bash
systemctl reload caddy
```

Caddy 会自动申请证书，通常十几秒。传译用的 WebSocket 长连接不需要额外配置。

## 第 8 步：验收

四项检查，前三项在 **【本机】** 的终端里做，第四项用 App。

**1. HTTPS 通了。** 应返回 `{"ok":true}`：

```bash
curl https://api.yourdomain.com/health
```

**2. 能注册。** 返回一段带 `accessToken` 的 JSON 就是成功（邮箱填你真实能收信的，下一步要用）：

```bash
curl -s https://api.yourdomain.com/auth/register -H 'content-type: application/json' -d '{"email":"你的邮箱","password":"至少8位的密码","inviteCode":"你的邀请码"}'
```

**3. 能收到验证码邮件。** 这条命令不管成败都返回 204，要去邮箱里看有没有收到 6 位验证码：

```bash
curl -s -o /dev/null -w '%{http_code}\n' https://api.yourdomain.com/auth/forgot -H 'content-type: application/json' -d '{"email":"你的邮箱"}'
```

一两分钟还没收到（垃圾箱也看一下），到 **【服务器】** 查原因：

```bash
docker logs yisheng 2>&1 | grep -A8 发送重置邮件失败
```

启动时只检查发信地址的格式，账号密码对不对要靠这一步才知道，所以不要跳过。

**4. 真的能翻译。** 用调试版 App 试：在登录页底部点“服务器设置”，填 `https://api.yourdomain.com`，登录后开始一次收听。这是第一次接触真实的 OpenAI 接口，连不上的话看 `docker logs yisheng` 里的报错。

## 第 9 步：让正式版 App 连上

正式版的服务器地址是打包时写死的，用户改不了。两处都改成 `https://api.yourdomain.com`：

- **iOS**：[app/project.yml](../app/project.yml) 里 Release 的 `API_BASE_URL`，改完执行 `xcodegen generate` 再打包。
- **安卓**：[android/app/build.gradle.kts](../android/app/build.gradle.kts) 里 release 的 `API_BASE_URL`。

## 第 10 步：设置管理员

管理后台在 `https://api.yourdomain.com/admin`，可以看用量、封禁或删除用户、给某个人单独调每日额度。

谁是管理员只能在服务器上指定。先在 App 里用你的邮箱注册好账号，然后【服务器】执行：

```bash
docker exec yisheng node src/admin/cli.ts grant 你的邮箱
```

看到“现在是管理员了”就可以去登录了，不用重启。取消管理员、列出所有管理员：

```bash
docker exec yisheng node src/admin/cli.ts revoke 你的邮箱
```

```bash
docker exec yisheng node src/admin/cli.ts list
```

管理员账号的密码就是后台的钥匙，请用一个足够长、不在别处用的密码。

## 日常维护

都在 **【服务器】** 的 `/opt/yisheng` 里执行。

### 看日志

```bash
docker logs -f --tail 100 yisheng
```

### 改配置

改完 `.env` 后**必须重建容器**，`docker restart` 不会重新读取配置：

```bash
docker rm -f yisheng
```

然后重新执行第 6 步的 `docker run`。数据不受影响。

### 更新版本

【本机】重新执行第 4 步的 `rsync` 上传，然后【服务器】依次执行：第 6 步的 `docker build`、上面的 `docker rm -f yisheng`、第 6 步的 `docker run`。服务会中断几秒，正在传译的用户会自动重连。

### 备份

导出一份完整的数据库快照到当前目录，服务不用停：

```bash
docker exec yisheng node -e "new (require('node:sqlite').DatabaseSync)('/data/yisheng.db').exec(\"VACUUM INTO '/data/backup.db'\")"
```

```bash
docker cp yisheng:/data/backup.db ./yisheng-$(date +%F).db
```

```bash
docker exec yisheng rm /data/backup.db
```

得到形如 `yisheng-2026-11-24.db` 的文件，记得定期把它拉回本机或传到别处。不要直接复制数据卷里的文件来备份：数据库在运行时最新的数据还在旁边的日志文件里，直接复制可能得到一份不完整的库。

### 恢复

把备份放进一个**新的**数据卷再启动，原来的数据卷不动，恢复错了还能换回去：

```bash
docker run --rm -v yisheng-data-restored:/data -v "$PWD":/backup alpine sh -c "cp /backup/yisheng-2026-11-24.db /data/yisheng.db && chown -R 1000:1000 /data"
```

```bash
docker rm -f yisheng
```

```bash
docker run -d --name yisheng --restart unless-stopped -p 127.0.0.1:8787:8787 -v yisheng-data-restored:/data --env-file .env yisheng-server
```

注意最后一条用的是新卷名 `yisheng-data-restored`。此后更新版本、改配置时的 `docker run` 也要用这个名字。

## 出问题时

| 现象 | 多半是因为 | 怎么办 |
|---|---|---|
| 容器启动后马上退出 | `.env` 里必填项没填好 | `docker logs yisheng`，最后几行会说缺哪一项 |
| 日志里有 `EACCES` 或 `readonly database` | `.env` 里设置了 `DATABASE_PATH` | 把这一行注释掉，重建容器 |
| `https://` 打不开，本机 8787 正常 | 域名没解析到这台机器，或 80/443 没放行 | 重查第 1、2 步；`journalctl -u caddy -n 50` 看证书申请的报错 |
| 所有人都频繁遇到“操作太频繁，请稍后再试” | `TRUST_PROXY` 没改成 `true` | 改 `.env`，重建容器 |
| 改了 `.env` 不生效 | 只重启了容器 | 要 `docker rm -f` 后重新 `docker run` |
| 收不到验证码 | SMTP 账号密码不对、没做 URL 编码、发件人不被允许 | 第 8 步的查日志命令 |
| App 能登录但传译连不上 | 服务器连不上 OpenAI（地区不支持）、密钥无效或余额不足 | `docker logs yisheng` 看上游返回的错误 |
| 提示额度用完 | 到了个人或全站的每日上限 | 第二天自动恢复；只是某个人不够用，在管理后台给他单独调额度；全站上限要改 `.env` 后重建容器 |
| 管理后台提示“此账号没有管理员权限” | 这个账号还没被设为管理员 | 执行第 10 步的 `grant` 命令 |

## 这份教程验证到什么程度

在开发用的 Mac 上用 Docker 完整跑过的部分：

- 第 6 步的构建和启动，以及缺少各项必填配置时的报错。
- 第 7 步的 Caddy 配置：经 HTTPS 访问、带邀请码注册、限流不受伪造来源地址影响、中转 WebSocket 的完整一轮传译（上游用的是模拟的 OpenAI）。
- 改配置和更新版本时“删容器、重新启动”后数据保留。
- 备份和恢复：恢复后旧账号还在，备份之后才注册的账号不在，并且能继续写入。
- 第 10 步：在镜像里执行 `grant` 后，同一个登录令牌立刻就能访问管理接口；管理页面的三个文件都在镜像里。

没有验证过的部分，第一次部署时请留意：

- 在真实的 Ubuntu 服务器上安装 Docker 和 Caddy 的两条命令。
- 用真实域名申请证书（本机测试用的是 Caddy 给 `localhost` 签的内部证书）。
- 真实的 SMTP 发信，包括上面表格里各家服务商的具体写法。
- 真实的 OpenAI 接口。第 8 步的第 4 项就是它的第一次实测。
