# 自定义语音引擎协议

本文面向为「替换语音输入」编写 JavaScript 引擎的开发者。脚本用于适配各家云服务或自定义 WebSocket 服务的网络协议，负责鉴权、组包和解析识别结果；宿主负责录音、WebSocket 传输和文字上屏。

实现参考：[ScriptEngine.java](app/src/main/java/moe/lovefirefly/bzk/gboardext/ScriptEngine.java)、[内置脚本](app/src/main/assets/engines/)。

## 1. 最小示例

以下脚本不联网、不识别音频，只用于检查导入和上屏链路。请在普通测试输入框内试用。

```javascript
engine.id = "example-custom-asr";
engine.label = "自定义引擎测试";
engine.hosts = [];
engine.input = {};

engine.start = function (c) {
    this.c = c;
    this.total = 0;
};
engine.audio = function (frame) {
    this.total += frame.length;
};
engine.stop = function () {
    this.c.finalText("测试成功，收到 " + this.total + " 字节音频", 0.0);
};
```

实际接入云端时，使用 `start` 建立连接，通过 `audio` 上传音频，通过 `stop` 发送结束包，然后在服务端结果回调中调用 `finalText`。

## 2. 运行环境与脚本结构

- 运行于 Gboard 进程内的 Rhino，使用 **ES5** 写法：`var`、普通函数、普通数组和 `JSON`。不要依赖 Node.js、浏览器 API、`fetch`、`require`、`Promise` 或 `async/await`。
- 不能访问 Java 类、Android API、文件系统或自行创建网络连接；只使用宿主提供的 `ctx`。
- 宿主预先创建 `engine`、`engine.input`、`engine.config`，可以直接添加属性。
- **顶层求值时尚无 `ctx`**。联网、计时器等操作应放在 `engine.start(c)` 中。
- 生命周期函数与网络、定时回调在同一引擎线程串行运行。不要忙等或做耗时循环；回调有约 500 ms 的执行期限检查（按指令间隔检查，并非严格实时中断）。

```javascript
engine.id = "my-asr";                  // 配置标识，建议自定前缀，不要冒用 builtin-*
engine.label = "我的语音引擎";         // 显示名称
engine.hosts = ["asr.example.com"];    // 网络白名单，不写协议、端口或路径
engine.input.apiKey = "";             // 在设置页提供填写入口
engine.config = { region: "cn" };     // 脚本默认配置
```

`ctx.config` 的合并顺序是：**脚本 `engine.config` → 设置页保存的配置覆盖**。运行时值均为字符串；例如开关请显式比较 `cfg.flag === "true"`，不要使用 `Boolean("false")`。

### `engine.input`：声明用户需要填写的参数

`input` 用于告诉设置页「这个引擎需要哪些输入项」，例如 API Key、应用 ID、服务地址。**它不是音频输入，也不是运行时读取用户配置的位置。**

每个字段使用独立的直接赋值声明：

```javascript
engine.input.appId = "";
engine.input.apiKey = "";
engine.input.endpoint = "wss://asr.example.com/recognize";
engine.input.language = "zh-CN";

engine.start = function (c) {
    // 用户在表单保存的值从 c.config 读取，而不是 engine.input。
    var cfg = c.config;
    if (!cfg.appId || !cfg.apiKey) {
        c.fail("CONFIG", "请先在配置卡片中填写 App ID 和 API Key");
        return;
    }
    this.c = c;
    // 使用 cfg.endpoint、cfg.language 等建立识别会话。
};
```

| 项目 | 规则 |
| --- | --- |
| 字段名 | 使用英文字母或下划线开头，后接英文字母、数字或下划线，例如 `appId`、`apiKey` |
| 字段值 | 表单的默认填写值，推荐简单字符串字面量；`""` 表示初始留空 |
| 显示顺序 | 按源码中首次声明的顺序，同名字段去重 |
| 是否必填 | 声明本身不强制校验；引擎应在 `start` 中检查必要参数 |
| 运行时读取 | 读取 `ctx.config.<字段名>`（或 `start(c)` 中的 `c.config`），值为字符串 |
| 无需参数 | 可以写 `engine.input = {};`，不声明任何字段 |

三者的区别：

- **`engine.input`**：定义设置页的输入项及表单默认值。
- **`engine.config`**：脚本提供的运行时默认配置。
- **`ctx.config`**：本次会话实际配置，设置页保存值覆盖 `engine.config`。

`engine.input` 的默认值**不会自动合并到运行时 `ctx.config`**；它们需经表单保存才成为用户配置。若某个值在未保存表单时也必须有默认值，应同时放入 `engine.config`，或在运行时显式兜底，例如 `var language = c.config.language || "zh-CN";`。服务地址即使来自 input，也仍须通过 `engine.hosts` 白名单检查。

### 导入与参数表单

长按主页「替换语音输入」卡片进入配置页，通过添加配置入口选择 **UTF-8 脚本文件**或粘贴脚本文本，再确认导入；不是导入 ZIP、JSON 清单或服务 URL。导入后单击配置卡片填写参数并保存，保存会选中该配置、启用语音替换并同步配置，下次语音会话生效。仅导入新脚本不代表已经启用。

当前元数据通过**正则扫描源码，而不是执行 JavaScript**提取，请严格使用以上示例的声明形式：

- `engine.id = "my-asr";` 必须是直接赋值的非空字符串字面量；`label` 可省略，默认使用 id。
- **相同 id 会覆盖已有脚本**，并保留原参数配置、启用状态等；但域名白名单会根据新脚本的 `engine.hosts` 重新提取，未声明则清空。更新脚本时不要遗漏 hosts。使用独有 id，避免覆盖内置项。
- 表单字段必须逐项声明为 `engine.input.apiKey = "";`；`engine.input = { apiKey: "" }`、括号属性和动态表达式不会生成字段。
- 使用简单字符串字面量作为字段默认值；扫描器不会计算表达式。注释里的同形赋值也可能被误识别，避免在脚本注释中放另一套声明。
- 自定义字段为普通文本输入；字段名含 `secret`、`key`、`token`、`password` 等会被当作密码字段。不能靠脚本声明内置引擎专用的下拉框/开关元数据。
- 表单保存时会去掉文本首尾空白，重建已声明字段的配置；不要假设未声明的旧配置键仍会保留。

导入成功只说明找到了 id，**不表示语法、网络连接或识别流程已经验证通过**。

## 3. 生命周期与音频

| 回调 | 参数 | 应做的事 |
| --- | --- | --- |
| `engine.start(c)` | 本次会话的 `ctx` | 初始化状态，保存 `c`，校验配置并连接服务 |
| `engine.audio(frame)` | 宿主音频帧 | 根据服务协议上传、合帧或缓存 |
| `engine.stop()` | 无 | 发送协议结束包，或执行离线解码 |

宿主对缺失的生命周期函数会跳过，但可工作的识别引擎应实现完整流程。每次会话重新加载脚本，不要依赖跨会话全局状态。

音频为 **16 kHz、单声道、有符号 PCM16 小端、无 WAV 文件头**。标称每帧 1280 字节（40 ms），有效长度以 `frame.length` 为准。宿主待处理音频队列最多保留 8 帧（约 320 ms），积压时丢弃最旧帧；初始化缓慢或回调阻塞可能导致音频丢失。

`frame` 不是数组，也不是 `ArrayBuffer`，仅直接暴露：

- `frame.length`：有效字节数。
- `frame.b64()`：音频的 Base64，无换行。

二进制上传可以使用 `ws.sendBinary(frame)`；如果需要合并音频帧，可以使用 `ctx.concat([frame1, frame2])`。不能使用 `frame[i]` 或 `frame.slice()`。

### 停止不等于立即断网

用户请求停止后，宿主首先停止录音并丢弃尚未传递给脚本的排队音频，然后调用 `stop()`。云服务通常必须收到结束包才会返回最终结果，**不要在发送结束包后立即调用 `close()`**。

当前会话最长约 **60 秒**，到时宿主会请求停止。停止后，宿主会在约 **400 ms** 时尝试使用最后一次 partial 作为最终结果，并在约 **1500 ms** 的宽限期结束后销毁脚本，不会无限等待。停止后的 partial 不再直接更新界面，仅保留用于备用提交。取消会话会直接销毁脚本，不保证调用 `stop()`，因此不能仅依赖该回调完成必需的外部清理。

当前宿主没有阻止 400 ms 备用提交之后的迟到 final 再次提交，可能出现重复上屏；联调时需要覆盖这一时序，不能假设宿主提供严格的去重保证。

**销毁脚本不等于关闭 WebSocket。** 当前 `dispose()` 不主动关闭网络连接。脚本应在正常最终结果和错误处理路径主动调用 `ws.close()`；取消会话时没有可靠的脚本清理钩子，这是当前实现限制，服务端也应设置空闲超时。

## 4. `ctx` 接口

### 会话与结果

| 接口 | 含义 |
| --- | --- |
| `ctx.config` | 合并后的配置对象，值为字符串 |
| `ctx.session.languageTag` | 会话语言标签；服务端语言参数需自行映射 |
| `ctx.session.sampleRate` / `channels` / `bits` | 当前为 `16000` / `1` / `16` |
| `ctx.session.frameBytes` | 标称帧长，当前为 `1280` |
| `ctx.session.startedAtMs` | 会话创建时间，Unix 毫秒 |
| `ctx.session.vad` | 是否启用离线 VAD 切分 |
| `ctx.partial(text)` | 更新本次会话的**当前完整识别文本**，不是增量追加 |
| `ctx.finalText(text, confidence)` | 提交最终完整文本；无置信度可传 `0.0` |
| `ctx.level(value)` | 更新音量显示；通常无需调用，宿主已有采集反馈 |
| `ctx.fail(code, message)` | 报错并结束听写；message 应保留有用的原始错误 |
| `ctx.log(message)` | 写入 `GboardExt` 日志 |
| `ctx.now()` | 当前 Unix 毫秒 |
| `ctx.uuid()` | 随机 UUID 字符串 |
| `ctx.after(ms, fn)` | 延时执行回调；无定时器 ID、无取消接口，销毁后不再执行脚本 |

服务返回分段或修正结果时，脚本要自行维护片段、排序、替换，然后生成全文。建议维护 `done` 标志，避免重复 final、final 后 partial 或正常关闭又报错。`finalText` 不是一个可反复调用的增量追加接口。

**注意：`fail` 不仅显示提示。** 它会将「出现错误：…」写入当前输入框并结束会话；上屏内容合并为单行，超长内容截断，日志保留全文。不要将密钥、包含签名的 URL 或敏感音频写入错误信息或日志。

### 编码与签名

| 接口 | 返回值 / 用法 |
| --- | --- |
| `ctx.b64(value)` | Base64 字符串；建议仅传字符串或音频 Frame |
| `ctx.hmacSha256(key, data)` | HMAC-SHA256，结果已是 Base64 |
| `ctx.hmacSha1(key, data)` | HMAC-SHA1，结果已是 Base64 |
| `ctx.bytes(size)` | 分配零填充 Bytes |
| `ctx.bytesOf(text)` | UTF-8 编码为 Bytes |
| `ctx.concat([a, b, ...])` | 拼接 Bytes / Frame / UTF-8 字符串为 Bytes |

当前 `b64` 与 HMAC 的参数转换**不支持 Bytes 缓冲的原始字节**；对 Bytes 编码请使用 `buf.b64()`，签名通常直接传待签名字符串。不要再次 Base64 编码 HMAC 返回值。

`ctx.md5` 虽存在，但当前实现调用的是 HMAC-MD5，而非普通 MD5，并使用空密钥，可能报错；**不要把它当成 MD5 工具使用**。

### Bytes 二进制缓冲

| 属性 / 方法 | 含义 |
| --- | --- |
| `buf.length` | 字节数 |
| `buf.u8(offset)` | 读取无符号单字节 |
| `buf.u16be(offset)` / `u32be(offset)` | 读取大端整数；`u32be` 结果按照 Java 有符号 32 位返回，可以使用 `>>> 0` 转换为无符号整数 |
| `buf.setU8(offset, value)` | 写入单字节 |
| `buf.setU16be(offset, value)` / `setU32be(offset, value)` | 写入大端整数 |
| `buf.write(offset, value)` | 写入 Bytes / Frame / UTF-8 字符串，超出剩余容量会截短 |
| `buf.slice(offset, length)` | 复制指定长度；第二参数是**长度，不是结束下标**，省略则到末尾 |
| `buf.str(offset, length)` | 按 UTF-8 解码；省略 length 则到末尾 |
| `buf.b64()` / `buf.hex()` | Base64 / 小写十六进制字符串 |

请自行检查边界，不要依赖越界行为。缓冲不提供压缩/解压、Base64 解码或小端整数方法；需要时应按协议在 ES5 中实现，或选择服务端支持的编码。

## 5. WebSocket

```javascript
var ws = c.ws("wss://asr.example.com/recognize", {
    "Authorization": "Bearer " + c.config.apiKey
});
ws.onMessage(function (text) { /* 解析文本消息 */ });
ws.onBinary(function (buf) { /* buf 为 Bytes */ });
ws.onError(function (message) { c.fail("NET", message); });
ws.onClose(function (info) { /* 检查是否正常完成，必要时报错 */ });
ws.onOpen(function () { /* 连接成功，发送协议初始化包 */ });
```

这些是**回调注册方法**，不能写成 `ws.onMessage = function ...`。

| 方法 | 含义 |
| --- | --- |
| `ctx.ws(url, headers)` | 创建连接对象；headers 可省略 |
| `ws.onOpen(fn)` | 注册成功回调，**首次调用此方法时才真正开始连接** |
| `ws.onMessage(fn)` | 收到文本，参数为字符串 |
| `ws.onBinary(fn)` | 收到二进制，参数为 Bytes |
| `ws.onError(fn)` | 连接/传输错误，参数为原始错误字符串 |
| `ws.onClose(fn)` | 连接关闭，参数为关闭原因字符串 |
| `ws.sendText(text)` | 发送文本帧 |
| `ws.sendBinary(value)` | 发送 Bytes / Frame / UTF-8 字符串为二进制帧 |
| `ws.close()` | 主动关闭 |

建议先注册其他回调，最后注册 `onOpen`。未注册 `onError` 时宿主会自动报错；注册后由脚本决定如何处理。未注册 `onBinary` 时二进制结果只会记日志，无法识别。

握手期间，客户端会排队已经发送的帧（上限 300 帧），但**这不能替代服务协议顺序控制**：如果初始化包必须先于音频，应在脚本中缓存音频，等待 `onOpen` 完成初始化包发送后再释放缓存，防止预排队的音频提前发送。构造首包所需的状态也应在握手前初始化。

只使用 `ws://` 或 `wss://` 地址，生产服务优先 `wss://`。当前没有独立 HTTP 请求接口。

### 域名白名单

用户脚本通过 `engine.hosts` 声明允许连接的目标，也可在配置表单中编辑「可访问域名」。

- **空名单禁止联网**，不是不限制。仅旧版本尚未同步、完全未声明白名单的配置存在不校验的兼容分支；升级后请打开设置页重新保存并同步配置。
- 大小写不敏感，只检查 host，不按端口、路径区分。
- `example.com` 允许自身及 `asr.example.com`，不允许 `evil-example.com`。
- IP 字面量仅精确匹配，不支持网段或 `*.example.com` 通配符写法。
- 内置引擎名单由 [index.json](app/src/main/assets/engines/index.json) 指定。

白名单限制目的地址，不保证服务可信。导入前请审查脚本与域名；使用云服务意味着向该服务上传麦克风音频。

## 6. 离线识别扩展

这些接口只调用宿主支持且已安装的离线模型，**不能借脚本导入任意模型**。普通云端引擎无需使用它们。

| 接口 | 用途 |
| --- | --- |
| `ctx.localAsrPreload(model)` | 预热非流式模型 |
| `ctx.localAsr(model, frames)` | Frame 数组整段识别，返回文本 |
| `ctx.localAsrStart(model)` | 开始 VAD 模拟流式 |
| `ctx.localAsrFeed(model, frame)` | 输入音频，返回已识别全文 |
| `ctx.localAsrFinish(model)` | 处理剩余尾句，返回最终全文 |
| `ctx.localAsrStreamStart(model)` | 开始真正的流式识别 |
| `ctx.localAsrStreamFeed(model, frame)` | 返回当前全文 |
| `ctx.localAsrStreamFinish(model)` | 收尾并返回全文 |

非流式模型标识与完整流程见 [sensevoice.js](app/src/main/assets/engines/sensevoice.js)、[paraformer.js](app/src/main/assets/engines/paraformer.js)；真流式见 [zipformer-zh.js](app/src/main/assets/engines/zipformer-zh.js)、[zipformer-bi.js](app/src/main/assets/engines/zipformer-bi.js)。不要混用两组流式 API。离线接口可能耗时，不能据此推断普通脚本回调可以长时间阻塞。

## 7. 联调检查

1. 在「替换语音输入」的配置页导入脚本，填写参数并选择该配置，确认总开关已开启。
2. 在普通测试输入框触发 Gboard 语音键，检查无音频、短句、长句、手动停止、取消、断网和鉴权失败。
3. 验证分段修正时传给 `partial` 的是全文，最终结果不会重复提交。
4. 检查连接慢时是否丢首字，结束包之后是否仍误发音频，正常关闭是否误报失败。
5. 使用 `adb shell logcat -s GboardExt` 查看 `voice[script]`、`script.*` 与 WebSocket 原始错误；如需上传日志**注意脱敏**。

接入完整参考：文本 JSON 与签名见 [iflytek.js](app/src/main/assets/engines/iflytek.js)，二进制音频见 [tencent.js](app/src/main/assets/engines/tencent.js)，自定义二进制协议见 [volc.js](app/src/main/assets/engines/volc.js)。
