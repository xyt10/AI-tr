# 译声 — AI 同声传译（iOS + 安卓）

用 OpenAI 的 `gpt-realtime-translate` 做边听边译的 App，带登录系统和自建后端。iOS 和安卓各有一个原生 App，共用同一个后端和同一套账号：在一边注册的账号可以在另一边登录，每日额度也是共享的。

- **收听**：听别人讲话，实时看到译文字幕、听到译音（源语言自动识别，可译成 13 种语言）
- **对话**：手机放在两人之间，各说各的语言，上半屏倒过来给对面的人看
- **音频设备**：传译时可改选输入设备（手机麦克风、有线耳机、蓝牙耳机等），输出通过系统的输出面板切换
- **登录**：邮箱 + 密码、Apple 登录、找回密码、注销账号
- **两条线路**：经你的服务器中转（默认），或手机直连 OpenAI（延迟更低，需在服务器上开启，见“安全与防刷”），可自动切换

```
手机 App  ──HTTPS──▶ 自建后端（登录 / 签发令牌 / 用量）
    │                     │
    ├─ 直连：WebSocket + 短期令牌 ───────────▶ OpenAI
    └─ 中转：WebSocket + 登录令牌 ─▶ 后端转发 ─▶ OpenAI
```

OpenAI 密钥只存在于服务器。App 拿到的要么只是自己的登录令牌（中转），要么是只能开翻译会话的短期令牌（直连）。

## 目录

| 路径 | 内容 |
|---|---|
| `server/` | 后端：Node.js + TypeScript + Fastify + SQLite（Node 内置，无需安装数据库） |
| `app/Packages/TranslateKit/` | 纯逻辑 Swift 包：协议编解码、API 客户端、WebSocket 会话、线路选择 |
| `app/Yisheng/` | SwiftUI App：界面、录放音、翻译通道 |
| `app/project.yml` | XcodeGen 工程描述（`Yisheng.xcodeproj` 由它生成） |
| `android/` | 安卓 App：Kotlin + Jetpack Compose。功能和界面与 iOS 版对应 |

## 一、启动后端

需要 Node.js 24 或更高版本。

```bash
cd server && npm install && cp .env.example .env
```

编辑 `server/.env`，填入 `OPENAI_API_KEY`，并用 `openssl rand -base64 48` 生成一个 `JWT_SECRET`。然后：

```bash
npm run dev
```

服务监听 `http://localhost:8787`，`GET /health` 返回 `{"ok":true}` 即正常。

`npm run dev` 固定按开发模式运行：不要求配置发信服务，找回密码的验证码会打印在终端里。正式部署（`NODE_ENV=production`）则必须配好 `SMTP_URL` 和 `MAIL_FROM`，否则拒绝启动。

### 不花钱的模拟模式

开发界面时不必每次都调用真实接口。开两个终端：

```bash
npm run fake-openai
```

```bash
npm run dev:fake
```

此时“翻译”是假的：字幕滚动一段固定台词，译音是你自己声音的回放。登录、线路切换、录放音等其余部分都是真的。模拟模式下直连线路是打开的，方便两条线路都能调试。

## 二、运行 iOS App

1. 从 App Store 安装 **Xcode**，然后执行一次 `sudo xcode-select -s /Applications/Xcode.app`
2. 生成并打开工程：

```bash
cd app && xcodegen generate && open Yisheng.xcodeproj
```

3. 选一个 iPhone 模拟器，点运行。Debug 版默认连接 `http://localhost:8787`（模拟器里的 localhost 就是这台 Mac）

调试版（Debug）可以在 App 里改服务器地址：登录页底部的“服务器设置”，或设置页的“服务器”一栏。正式版（Release）没有这个入口，地址在打包时固定，见第四节。

模拟器使用 Mac 的麦克风。如果这台 Mac 没有麦克风（例如没接外设的 Mac mini），App 在模拟器里会自动改用一段合成的英文语音当作输入并循环播放，方便照常调试；真机和有麦克风的 Mac 不受影响。

真机运行需要在 `project.yml` 里填 `DEVELOPMENT_TEAM`，并把手机和 Mac 连到同一 Wi-Fi，在 App 登录页底部的“服务器设置”里填 Mac 的局域网地址（如 `http://192.168.1.10:8787`）。

## 二（安卓）、运行安卓 App

需要 JDK 21 和 Android SDK。用 Android Studio 打开 `android/` 目录即可；不装 Android Studio 的话，用 Homebrew 装命令行工具：

```bash
brew install openjdk@21 && brew install --cask android-commandlinetools
```

之后每个终端里先设置两个环境变量：

```bash
export JAVA_HOME=/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home ANDROID_HOME=/opt/homebrew/share/android-commandlinetools
```

启动模拟器（名为 `yisheng` 的模拟器已经建好；没有的话用 `avdmanager create avd` 建一个）：

```bash
$ANDROID_HOME/emulator/emulator -avd yisheng
```

编译并安装调试版：

```bash
cd android && ./gradlew installDebug
```

- 调试版默认连接 `http://10.0.2.2:8787`，这是模拟器里访问“运行模拟器的这台电脑”的地址，所以后端照第一节在本机启动即可。
- 真机调试：手机和电脑连同一 Wi-Fi，在登录页底部的“服务器设置”里填电脑的局域网地址。
- 模拟模式下想在模拟器里试直连线路，需要先把模拟的 OpenAI 端口映射进去：`adb reverse tcp:8788 tcp:8788`。否则直连连不上，“自动”线路会回落到中转。
- 正式版：在 `android/app/build.gradle.kts` 里把 `applicationId` 换成你自己的包名，把 `API_BASE_URL` 改成你的域名，然后在 `android/` 下执行 `./gradlew assembleRelease`，安装包在 `app/build/outputs/apk/release/app-release.apk`。服务器地址在打包时固定，App 里不能改。
- 正式版签名：密钥是 `android/release.jks`，密码在 `android/keystore.properties`，两个文件都不进 git。**务必把它们另外备份**：丢了任何一个，以后就没法再给已安装的用户发更新。没有这两个文件时也能编译，只是安装包不带签名、装不上手机。

### 和 iOS 版的差别

- **没有 Apple 登录**。只在 iOS 上用 Apple 登录创建的账号，在安卓上登录不了；邮箱账号两边通用。
- **输出设备可以直接在 App 里选**（安卓允许 App 指定输出设备，iOS 只能调系统面板）。默认是“自动”：接了耳机或蓝牙就用它们，否则用扬声器并开启回声消除。
- **后台传译靠前台服务**：传译期间通知栏会有一条常驻通知，这是安卓允许 App 在后台继续使用麦克风的前提。
- 选用蓝牙耳机的麦克风需要 Android 12 及以上。

## 三、先做一次协议探测（强烈建议）

OpenAI 的文档有几处没说清楚，后端和 App 是按最可能的情况写的。拿到密钥后先跑一次探测，用真实接口核对：

```bash
cd server
say -o scripts/sample.aiff "Good morning everyone, thank you for joining today's meeting. Let me walk you through the agenda."
afconvert -f WAVE -d LEI16@24000 -c 1 scripts/sample.aiff scripts/sample.wav
npm run probe -- scripts/sample.wav zh
```

它会报告四件事（花费不到一美分）：

| 检查项 | 如果结果不符 |
|---|---|
| 签发短期令牌的返回体里能否取到令牌 | 调整 `server/src/realtime/clientSecret.ts` 的 `extractClientSecret` |
| 完整一轮翻译：事件名、原文、译文、译音（存为 `scripts/out.wav`） | 调整 `RealtimeEvents.swift` 里的事件名 |
| **短期令牌能否直接用于 WebSocket** | 不能的话，在 App 设置里把线路固定为“中转”即可正常使用；直连需要改走 WebRTC |
| 会话中途能否切换目标语言 | 目前 App 不依赖这一点（换语言会重建会话） |

## 四、部署

> 第一次部署请直接看 [server/DEPLOY.md](server/DEPLOY.md)：从买服务器、域名解析到验收的完整步骤，以及备份恢复和常见问题。本节是要点速查。

需要一台**能访问 OpenAI 的地区**的 Linux 服务器（1 核 1G 内存足够）、一个解析到它的域名，以及 Docker。iOS 不允许连接公网上的明文 HTTP，所以必须通过 HTTPS 对外提供服务（WebSocket 同理需要 `wss://`）。

### 1. 把代码和配置放到服务器上

把 `server/` 目录传到服务器，然后在其中准备配置：

```bash
cp .env.example .env
```

编辑 `.env`：

| 项 | 填什么 |
|---|---|
| `OPENAI_API_KEY` | 你的 OpenAI 密钥 |
| `JWT_SECRET` | 用 `openssl rand -base64 48` 生成。之后不要更换，否则所有用户都要重新登录 |
| `TRUST_PROXY` | 改成 `true`（前面有一层反向代理；否则限流会把所有用户算成同一个 IP）。前面还有 CDN 等多层代理时填层数，如 `2` |
| `DAILY_MINUTES_LIMIT` | 每个用户每天的传译分钟数，默认 60（按 $0.034/分钟计约 $2） |
| `GLOBAL_DAILY_MINUTES_LIMIT` | 所有用户加起来每天的上限，默认 600 分钟（约 $20）。这是你每天账单的硬上限 |
| `INVITE_CODE` | 注册邀请码。**强烈建议设置**：留空则任何人都能注册，每个新账号都自带每日额度 |
| `DIRECT_ROUTE` | 是否开放直连线路，默认 `false`。开启前先看下面的“安全与防刷” |
| `SMTP_URL`、`MAIL_FROM` | **必填**，找回密码发信用。`SMTP_URL` 形如 `smtps://用户名:密码@smtp.yourdomain.com:465`，`MAIL_FROM` 填你自己域名下的发件地址。没填、格式不对或还是示例值时服务拒绝启动 |
| `APPLE_BUNDLE_ID` | 开启 Apple 登录时填写 |
| `DATABASE_PATH` | **保持注释状态**。镜像里已指向挂载卷 `/data`，在这里设置会覆盖它 |

### 2. 构建并启动

```bash
docker build -t yisheng-server .
```

```bash
docker run -d --name yisheng --restart unless-stopped -p 127.0.0.1:8787:8787 -v yisheng-data:/data --env-file .env yisheng-server
```

端口只绑定在本机（`127.0.0.1`），对外由下一步的反向代理提供。账号数据在名为 `yisheng-data` 的卷里，重建容器不会丢。确认已启动：

```bash
curl http://127.0.0.1:8787/health
```

### 3. 配置 HTTPS 反向代理

用 Caddy 最省事：它自动申请和续期证书，WebSocket 也不需要额外配置。`/etc/caddy/Caddyfile`：

```
api.example.com {
    reverse_proxy 127.0.0.1:8787
}
```

如果用 Nginx，需要自己配证书，并且要显式放行 WebSocket、调长超时（中转线路是一条长连接）：

```nginx
location / {
    proxy_pass http://127.0.0.1:8787;
    proxy_http_version 1.1;
    proxy_set_header Upgrade $http_upgrade;
    proxy_set_header Connection "upgrade";
    proxy_set_header Host $host;
    proxy_set_header X-Forwarded-For $remote_addr;
    proxy_read_timeout 3600s;
}
```

配好后从外网访问 `https://你的域名/health`，返回 `{"ok":true}` 即可。

### 4. 让 App 连上它

把 `app/project.yml` 里 Release 的 `API_BASE_URL` 改成 `https://你的域名`，重新执行 `xcodegen generate` 后打包。

正式版的服务器地址就是这个值，用户改不了：如果允许在 App 里随意填写，别人可以诱导用户把地址改成假服务器，骗走账号密码。调试版保留了修改入口，想先用调试版连线上服务器试一试，在登录页底部的“服务器设置”里填这个地址即可。

### 安全与防刷

这套服务花的是你的 OpenAI 余额，所以要防的主要是有人刷用量。

- **总上限**：`GLOBAL_DAILY_MINUTES_LIMIT` 是兜底，无论发生什么，经服务器计量的用量每天不会超过它。
- **邀请码**：设置 `INVITE_CODE` 后，只有知道它的人能创建账号（邮箱注册和首次 Apple 登录都要）。App 在注册被拒后会自动显示邀请码输入栏。不设邀请码就是开放注册：邮箱不做验证，有人可以批量注册账号，直到撞上总上限。
- **直连线路默认关闭**：直连时音频从手机直接发给 OpenAI，不经过你的服务器，用了多久只能听 App 自己上报。改过的客户端可以少报甚至不报，服务器既核实不了也掐不断这条连接，上面两条上限对它都不起作用。所以只有在所有账号都信得过时（例如设了邀请码、只给自己和朋友用）才把 `DIRECT_ROUTE` 设为 `true`。关闭时 App 的“自动”线路会直接走中转，用户无感知。
- **中转线路**的用量由服务器按连接时长计量，并且限制音频不能送得比真实时间快，所以计量是可信的。
- **找回密码**：同一账号 24 小时内最多发 5 个验证码、最多试错 10 次，超出后当天不能再重置。被封禁的账号收不到验证码，也不能改密码。
- **限流**按来源 IP 计算，依赖 `TRUST_PROXY` 配置正确（见上表）。登录类接口每个 IP 每分钟 30 次（照顾多人共用出口 IP 的情况），登录另外按账号每分钟 10 次。
- **中转并发**：同一账号最多同时开 3 条中转会话，防止靠多开连接绕过每 10 秒一次的额度检查。
- **改密码或被封禁**后，之前签发的登录令牌立刻失效，不用等它自然过期。

### 管理后台

浏览器打开 `https://你的域名/admin`，用管理员账号的邮箱和密码登录。能做三件事：

- **看用量**：今日用量和估算费用、正在进行的传译、近 30 天每天的用量，以及每个用户今天和近 30 天各用了多少。
- **封禁 / 删除用户**：封禁后对方立刻被踢下线、不能再登录，数据保留，可以随时解封。删除则连同用量记录一起清掉，之后这个邮箱可以重新注册。
- **单独调额度**：给某个用户设置不同于默认值的每日分钟数（0 到 1440）。全站每日上限对所有人都有效，单独调高也越不过它。

谁是管理员只能在服务器上用命令指定，网页和接口里都没有提权的入口。先在 App 里注册好账号，再执行（立刻生效，不用重启）：

```bash
docker exec yisheng node src/admin/cli.ts grant 你的邮箱
```

把 `grant` 换成 `revoke` 是取消，`list` 是列出所有管理员。本机开发时对应的是 `npm run admin -- grant 你的邮箱`。

几点说明：

- 管理员账号不能在后台被封禁或删除（包括自己），要先用命令取消管理员身份。
- 后台只能用邮箱和密码登录，用 Apple 登录创建的账号当不了管理员。
- 管理员账号的密码就是后台的钥匙，请用一个足够长、不在别处用的密码。
- 用量按 UTC 日期统计，页面上的费用是按每分钟 $0.034 估算的，实际以 OpenAI 账单为准。

### 日常维护

更新版本：传上新代码后重新 `docker build`，然后删掉旧容器再用同一条 `docker run` 启动（数据卷不受影响）：

```bash
docker rm -f yisheng
```

看日志：

```bash
docker logs -f yisheng
```

备份账号数据（导出一份完整的数据库快照到当前目录，服务不用停）：

```bash
docker exec yisheng node -e "new (require('node:sqlite').DatabaseSync)('/data/yisheng.db').exec(\"VACUUM INTO '/data/backup.db'\")"
```

```bash
docker cp yisheng:/data/backup.db ./yisheng-$(date +%F).db
```

```bash
docker exec yisheng rm /data/backup.db
```

不要直接打包数据卷里的文件：数据库运行时最新的数据还在旁边的日志文件里，直接复制可能得到一份不完整的库。恢复步骤见 [server/DEPLOY.md](server/DEPLOY.md)。

不用 Docker 也可以：服务器装 Node.js 24 以上，在 `server/` 里执行 `npm ci --omit=dev`，再用 systemd 或 pm2 守护 `node --env-file=.env src/index.ts`。此时数据库默认在 `server/data/` 下。

## 五、开启 Apple 登录

需要付费的 Apple 开发者账号。

1. `app/project.yml`：填 `DEVELOPMENT_TEAM`，把 `PRODUCT_BUNDLE_IDENTIFIER` 换成你自己的，`APPLE_SIGN_IN_ENABLED` 改为 `"YES"`，取消 `entitlements` 四行的注释
2. `server/.env`：`APPLE_BUNDLE_ID` 填同一个 Bundle ID
3. 重新执行 `xcodegen generate`

## 测试

```bash
cd server && npm test
```

```bash
cd app/Packages/TranslateKit && ./test.sh
```

```bash
cd android && ./gradlew testDebugUnitTest
```

端到端冒烟（需要后端在运行，真实或模拟模式均可）：用 App 实际的网络代码完成注册、三种线路的连接、收发和收尾。

```bash
cd app/Packages/TranslateKit && swift run tk-smoke http://127.0.0.1:8787
```

## 验证状态

**已验证**

- 后端 74 项测试：管理后台（权限、概览与列表、封禁后各种登录方式和已有令牌都失效、单独额度、删除、进行中的传译被断开、授权命令、旧数据库自动升级）/启动时的发信配置检查/会话中注销账号与用量结算失败/失联客户端的心跳探测/刷新令牌的宽限期/注册/登录/刷新令牌轮换与重放检测/找回密码及其总量限制/邀请码/Apple 验签/注销/限流（含伪造来源地址）/每日额度与全站总上限/令牌签发与直连开关/中转转发、计时与音频限速
- TranslateKit 47 项测试：会话结束原因的判定、协议编解码、PCM 处理、字幕分行、令牌自动刷新（含并发只刷新一次）、线路回落
- 管理后台网页：用演示数据在浏览器里实际操作过登录、概览、封禁、调额度、删除、普通账号登录被拒，以及手机宽度和深色模式；并在 Docker 镜像里按正式部署的方式跑过授权命令
- 端到端冒烟：App 的网络层 ⇄ 后端 ⇄ 模拟的 OpenAI，直连/中转/自动三种线路全部走通
- Docker 部署：按第四节的命令构建镜像并启动，健康检查通过，注册的账号在删除并重建容器后仍能登录（反向代理和域名这一步没有测）
- 安卓核心逻辑 37 项单元测试：会话结束原因的判定、取消连接时关闭 socket、协议编解码、PCM 处理、字幕分行、令牌自动刷新（含并发只刷新一次）、WebSocket 会话（对着本地模拟的服务端）、线路回落
- 安卓 App 调试版和正式版（开启代码压缩）都编译通过；调试版在 Pixel 7 模拟器（Android 15）里对着模拟模式的后端走过：带邀请码注册、用 iOS 上注册的账号登录、收听（中转和直连）、暂停与结束、对话的双向轮流、历史记录、设置、音频设备面板；浅色、深色、中文、英文界面都看过
- iOS App 用 Xcode 27.2 编译通过，并在 iPhone 18 Pro 模拟器（iOS 27.2）里对着模拟模式的后端逐页走过：注册、登录、退出、自动登录、收听（直连和中转）、暂停与继续、对话的双向轮流、历史记录、设置、语言选择、断线后自动重连；浅色、深色、中文、英文界面都看过

**尚未验证**

- 两个 App 都没有在真机上运行过
- 安卓：模拟器的麦克风录到的是静音，所以录音、回声消除、光球随音量起伏都没有真正验证；多个音频设备之间的切换、蓝牙、切到后台或锁屏后继续传译，都需要真机确认；正式版签名后只在模拟器上确认过能安装并启动到登录页，没有登录和传译过
- 麦克风录音这一段没有跑过：验证用的 Mac 没有麦克风，模拟器里用的是合成语音替身。译音播放的代码跑过且没有报错，但没有人在场听，是否真的出声未确认。回声消除、蓝牙耳机、来电打断、锁屏后台都需要真机确认
- 音频设备选择只在模拟器里看过面板：模拟器只有一个假的内置麦克风和扬声器，没法验证在多个设备之间切换；系统的输出面板在模拟器里也不会弹出（已确认点击送达了系统控件）。需要真机接上耳机或蓝牙设备确认
- 没有对真实的 OpenAI 接口发过请求（没有密钥）——所以请先做第三节的协议探测
- Apple 登录的 App 端流程（服务器端的验签已用伪造密钥测过）

## 已知限制

- 邮箱注册不验证邮箱所有权
- 直连线路的用量靠 App 回报，服务器无法核实，因此默认关闭（见“安全与防刷”）
- 注册接口在邮箱已被占用时会如实告知，可被用来探测某个邮箱是否注册过（设置邀请码后，没有邀请码的人探测不了）
- 退出登录或重置密码后，已签发的访问令牌最长还能用 15 分钟
- 注销账号时没有调用 Apple 的令牌撤销接口。上架 App Store 且启用 Apple 登录时，审核要求补上这一步
- 对话模式是“点击说话”的轮流制：字幕实时出现，译音在说话人点击结束后播放。外放时，上一段译音没播完就点麦克风会先排队，播完（最多等 10 秒）自动开麦并轻振提示，再点一次可不等；戴耳机时直接开麦，译音照常播。轻振之前就开口的话，开头几个字会录不到
- 模型不支持自定义术语表，人名和专有名词可能译错
- 历史记录只存在本机，换手机不会同步
- 输出设备不能像输入那样在 App 内直接列出和指定：iOS 不向 App 提供完整的输出设备列表，只能调用系统的输出面板
