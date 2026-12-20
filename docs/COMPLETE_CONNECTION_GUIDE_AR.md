# الدليل الشامل لكل توصيلات وأوامر AI Company v6.0

دليل عملي كامل خطوة بخطوة لربط **كل** مكونات التطبيق:
1. خريطة المنافذ والمحركات (الفرق بين كل مكوّن)
2. تثبيت التطبيق وربط مزوّدي الذكاء الاصطناعي (BYOK)
3. ربط **Termux** المحلي (`127.0.0.1:8643`) مع كل الأوامر
4. ربط **Remote Runner** (Docker / VPS / كمبيوتر منزلي — بورت `8643`) + HTTPS / Tailscale
5. ربط **Hermes Agent API Server** (بورت `8642`) — Docker أو داخل Termux
6. ربط **بوابة Telegram** (الأوامر + قائمة المسموح لهم + أزرار الموافقة)
7. ربط **خوادم MCP** (`HTTP/SSE` و`Stdio` عبر Sidecar)
8. مرجع نقاط النهاية (Endpoints) ومتغيرات البيئة للـ Sidecar v6
9. ميزات الإدخال الإضافية (Share-In والجدولة باللغة الطبيعية)
10. الأمان، تدوير الرموز، سجل التدقيق، واستكشاف الأخطاء وحلها

---

## 1) خريطة سريعة للمنافذ والمكوّنات

| المكوّن | البورت الافتراضي | الدور | أين يُضبط داخل التطبيق |
| :--- | :---: | :--- | :--- |
| **Termux Sidecar** (`termux_agent_server.py`) | `8643` | يمنح المحرك المحلي (`NATIVE`) تنفيذ Python / Node / Git / Shell ومهام الخلفية وملفات مساحة العمل وجسر MCP stdio | **التشغيل (Runtime)** ← **إصلاح / المعالج** (`Execution Runtime`) |
| **Remote Runner** (Docker / VPS / PC) | `8643` | نفس خادم Sidecar v6 لكن يعمل على جهاز آخر أو سيرفر سحابي | **التشغيل (Runtime)** ← **Execution Runtime** ← **Remote Runner** |
| **Hermes Agent API Server** | `8642` | محرك وكيل خارجي/منفصل (`HERMES`) بديل للمحرك المحلي (`NATIVE`) | **التشغيل (Runtime)** ← **خوادم هيرمس (Hermes Servers)** |
| **MCP Servers** (`HTTP/SSE` أو `Stdio`) | حسب الخادم | إضافة أدوات خارجية بصيغة `mcp.<server>.<tool>` | **التشغيل (Runtime)** ← **خوادم MCP** |
| **Telegram Gateway** | Long-poll HTTPS | استقبال أوامر وإنشاء مهام Solo وإرسال الملفات وأزرار الموافقة | **التشغيل (Runtime)** ← **بوابة تيليجرام** (أو **الإعدادات**) |

### قاعدة الأمان للشبكة (مطبّقة برمجيًا على كل الاتصالات)
- **العناوين العامة (Public Hosts):** يجب استخدام **`https://` فقط** — التطبيق يمنع `http://` غير المشفّر تلقائيًا.
- **العناوين المحلية / الشبكة الداخلية (`localhost`, `127.0.0.1`, `192.168.x.x`, `10.x.x.x`):** يُسمح بـ `http://` مع إظهار تحذير أمني.
- **التخزين:** جميع مفاتيح API ورموز Bearer وTelegram Token تُحفظ مشفّرة داخل **KeyVault** (`AndroidKeyStore` + `AES-256-GCM`) ولا تُخزّن نصًا عاديًا في قاعدة البيانات أو النسخ الاحتياطية.

---

## 2) تثبيت التطبيق وإعداد مفاتيح الذكاء الاصطناعي (BYOK)

1. انقل ملف **`app-release.apk`** من المجلد الرئيسي للمشروع إلى هاتف أندرويد (**Android 8.0 / API 26** أو أحدث).
   - رقم الإصدار: `versionName = 6.0` (`versionCode = 6`).
   - معرّف التطبيق: `com.aistudio.aicompany.qxvnkp`.
2. اسمح بالتثبيت من مصادر غير معروفة وثبّت التطبيق.
3. افتح **AI Company** ← اضغط أيقونة **الإعدادات (⚙)** في الأعلى.
4. أضف مفتاح الـ API الخاص بك لمزوّدك (Anthropic / OpenAI / Groq / DeepSeek / OpenRouter / Gemini / Ollama ... إلخ).
5. من تبويب **الوكيل (Agent)** اختار النموذج والمحرك (`NATIVE` افتراضيًا).

---

## 3) ربط Termux المحلي بالتفصيل (بورت `8643`)

### الخطوة 1: تثبيت Termux الصحيح
- ثبّت **Termux** من **F-Droid** أو **GitHub Releases**:
  - F-Droid: `https://f-droid.org/en/packages/com.termux/`
  - GitHub: `https://github.com/termux/termux-app/releases`
- **تجنّب نسخة Google Play** لأنها قديمة وموقوفة.
- *(اختياري)* ثبّت **Termux:Boot** إذا أردت تشغيل الخادم تلقائيًا بعد إعادة تشغيل الهاتف.

### الخطوة 2: إعداد الربط من داخل التطبيق
1. افتح **AI Company** ← تبويب **التشغيل (Runtime)** ← اضغط **إصلاح / المعالج** (`Execution Runtime`).
2. في **Execution Mode** اختر **`Auto`** أو **`Local Termux`**.
3. داخل بطاقة **Termux Setup Wizard**:
   - إذا كان `RUN_COMMAND permission` حالته **`MISSING`**: اضغط **`Grant RUN_COMMAND`** ووافق.
   - اضغط **`Generate Token & Copy Setup`** (يولّد رمز `Bearer` عشوائي مشفّر في KeyVault وينسخ أمر الإعداد الكامل متضمنًا كود `termux_agent_server.py` v6).

### الخطوة 3: لصق الأمر في Termux
افتح **Termux** ← اعمل **Paste** للأمر المنسوخ ← اضغط **Enter**.

> ماذا يفعل الأمر تلقائيًا؟
> 1. `pkg update -y && pkg install -y python git nodejs`
> 2. يضيف `allow-external-apps = true` إلى `~/.termux/termux.properties`
> 3. يكتب السيرفر في `~/termux_agent_server.py`
> 4. ينشئ سكربت مراقبة تلقائي `~/start_sidecar.sh` يشغّل السيرفر في حلقة إعادة تشغيل مع `termux-wake-lock` ويكتب السجل في `~/.ai_company_sidecar.log`
> 5. يشغّله في الخلفية عبر `nohup ~/start_sidecar.sh >/dev/null 2>&1 &`

### أوامر يدوية مفيدة داخل Termux

**السماح للتطبيقات الخارجية (إذا لم ينسخها المعالج):**
```bash
mkdir -p ~/.termux
grep -q 'allow-external-apps' ~/.termux/termux.properties 2>/dev/null || echo 'allow-external-apps = true' >> ~/.termux/termux.properties
termux-reload-settings
```

**التأكد أن السيرفر يعمل:**
```bash
ps aux | grep termux_agent_server
curl -s http://127.0.0.1:8643/health
```

**قراءة آخر سطور السجل:**
```bash
tail -n 30 ~/.ai_company_sidecar.log
```

**إيقاف السيرفر يدويًا:**
```bash
pkill -f start_sidecar.sh || true
pkill -f termux_agent_server.py || true
```

**إعادة تشغيل السيرفر يدويًا (إذا توقف):**
```bash
termux-wake-lock 2>/dev/null || true
nohup ~/start_sidecar.sh >/dev/null 2>&1 &
```

**فحص /health مع التوكن:**
```bash
curl -s -H "Authorization: Bearer YOUR_TOKEN" http://127.0.0.1:8643/health
```

### الخطوة 4: اختبار الربط من داخل التطبيق
ارجع إلى **Execution Runtime** واضغط بالترتيب:
1. **`Check /health (60s)`** ← يتحقق من الاتصال كل ثانيتين حتى 60 ثانية.
2. **`Run 3-Command Smoke Test`** ← ينفّذ 3 أوامر اختبار سريعة.
3. **`Probe Runtime`** ← يقرأ إصدارات `python` / `node` / `git` / `pip` والمساحة الحرة ويُظهر الأدوات المدعومة.

### الخطوة 5: منع أندرويد من إيقاف Termux في الخلفية
1. اضغط **`Disable Battery Optimization`** داخل شاشة **Execution Runtime**.
2. من إعدادات أندرويد ← التطبيقات ← **Termux** ← البطارية ← اختر **غير مقيّد / Unrestricted**.
3. *(اختياري — Termux:Boot)* اضغط **`Copy Termux:Boot Script`** أو نفّذ التالي داخل Termux:
```bash
mkdir -p ~/.termux/boot
cat > ~/.termux/boot/start_ai_company.sh << 'EOF'
#!/data/data/com.termux/files/usr/bin/bash
nohup ~/start_sidecar.sh >/dev/null 2>&1 &
EOF
chmod +x ~/.termux/boot/start_ai_company.sh
```

---

## 4) ربط Remote Runner (Docker / VPS / كمبيوتر منزلي — بورت `8643`)

استخدم هذا الخيار للمهام الطويلة أو الثقيلة التي لا تريد تشغيلها على بطارية الهاتف.

### الخطوة 1: تشغيل الحاوية على الكمبيوتر أو VPS
من جذر المشروع:
```bash
# توليد رمز سري قوي — احتفظ به لإدخاله في التطبيق
TOKEN="$(openssl rand -hex 24)"
echo "AI_COMPANY_TOKEN=$TOKEN"

# بناء الصورة
docker build -f runner/Dockerfile -t aicompany-runner .

# تشغيل الخادم
docker run -d --name aicompany-runner --restart unless-stopped \
  -p 8643:8643 \
  -v "$(pwd)/workspace:/workspace" \
  -e AI_COMPANY_TOKEN="$TOKEN" \
  aicompany-runner
```

فحص التشغيل من السيرفر:
```bash
docker logs --tail 30 aicompany-runner
curl -s -H "Authorization: Bearer $TOKEN" http://127.0.0.1:8643/health
```

### الخطوة 2: تأمين الرابط بـ HTTPS (مطلوب لأي عنوان عام)

**الخيار A — Tailscale Serve (الأسهل والأكثر أمانًا):**
```bash
tailscale serve https / http://127.0.0.1:8643
```
*(يمنحك رابط `https://<device>.<tailnet>.ts.net` خاص بك فقط).*

**الخيار B — Caddy (للدومين العام):**
```caddyfile
runner.example.com {
    reverse_proxy 127.0.0.1:8643
}
```

**الخيار C — شبكة محلية منزلية (LAN فقط):**
```text
http://192.168.1.50:8643
```
*(يُسمح بـ HTTP على الشبكة المحلية فقط مع تحذير — لا تستخدمه على Wi-Fi عام).*

### الخطوة 3: الربط من داخل التطبيق
1. افتح **التشغيل (Runtime)** ← **Execution Runtime**.
2. في **Execution Mode** اختار **`Remote Runner`** (أو `Auto`).
3. في بطاقة **Remote Runner (VPS / Docker / PC)**:
   - **Runner URL:** `https://runner.example.com` (أو رابط Tailscale أو LAN).
   - **Bearer Token:** نفس قيمة `AI_COMPANY_TOKEN`.
   - **Optional Pinned IP:** اختياري لتثبيت IP الخادم.
4. اضغط حفظ (`Save`) ثم اختبار الاتصال (`Test`).

---

## 5) ربط Hermes Agent API Server بالتفصيل (بورت `8642`)

### الخيار 1 (موصى به): تشغيل Hermes عبر Docker على VPS أو كمبيوتر
```bash
HERMES_TOKEN="$(openssl rand -hex 24)"
echo "HERMES_API_KEY=$HERMES_TOKEN"

docker run -d --name hermes-agent --restart unless-stopped \
  -p 8642:8642 \
  -e HERMES_API_KEY="$HERMES_TOKEN" \
  -v hermes_data:/root/.hermes \
  ghcr.io/nousresearch/hermes-agent:latest api-server --host 0.0.0.0 --port 8642
```

تأمينه عبر HTTPS (اختيار واحد):
- **Tailscale:**
  ```bash
  tailscale serve https / http://127.0.0.1:8642
  ```
- **Caddy:**
  ```caddyfile
  hermes.example.com {
      reverse_proxy 127.0.0.1:8642
  }
  ```

### الخيار 2 (تجريبي): تشغيل Hermes على نفس الهاتف داخل Termux
> تحذير: تجريبي؛ قد يوقف أندرويد العملية في الخلفية وتستهلك موارد أكبر على الهاتف.

```bash
pkg install -y python git
pip install -U hermes-agent
export HERMES_API_KEY="ضع-كلمة-سر-قوية-هنا"
hermes gateway api-server --host 127.0.0.1 --port 8642
```

### اختبار خادم Hermes يدويًا قبل إضافته للتطبيق
```bash
curl -s -H "Authorization: Bearer $HERMES_TOKEN" http://127.0.0.1:8642/v1/capabilities
```
*(استبدل `http://127.0.0.1:8642` برابط الـ `https://...` إذا كان على VPS).*

### الخطوة 2: إضافة الخادم داخل التطبيق
1. افتح تبويب **التشغيل (Runtime)** ← **خوادم هيرمس (Hermes Servers)**.
2. في نموذج **Add Hermes Server**:
   - **Server Name:** مثلًا `My Hermes Server`.
   - **Server URL:** `https://hermes.example.com` (أو `http://127.0.0.1:8642` لو داخل Termux).
   - **API Key:** نفس قيمة `HERMES_API_KEY` (يُحفظ مشفّرًا في KeyVault).
3. اضغط **`Save Hermes Server`**.
4. من بطاقة الخادم اضغط **`Test Connection`**.
   - يتحقق التطبيق من `/v1/capabilities` ويعرض الإصدار والقدرات (`/v1/runs`, `/v1/chat`, `approvals`, `jobs`).
   - نطاق الإصدارات المختبَرة في التطبيق: `0.2.0` حتى `1.99.99`.

### الخطوة 3: تفعيل الموظف (خطوة أمان إلزامية)
1. افتح تبويب **الفريق (Team)** ← افتح ملف الموظف المطلوب.
2. فعّل مفتاح **`موثوق لخادم هيرمس (Trusted for Hermes)`**.
   - **هام:** بدون تفعيل هذا المفتاح، يرفض `HermesEngine` تشغيل الموظف على خادم Hermes.
   - **هام:** مفاتيح API المحلية في KeyVault لا تُرسل أبدًا إلى خادم Hermes.

### الخطوة 4: التبديل وتشغيل المهام على Hermes
1. افتح تبويب **الوكيل (Agent)**.
2. اضغط على شارة المحرك في الشريط العلوي (`NATIVE`) لتتحول إلى **`HERMES`** — أو اكتب **`/engine`** في مربع الرسالة.
3. لتبادل المهارات (`SKILL.md`) مع خادم Hermes: من شاشة **Hermes Servers** استخدم **`Export Skills (.zip)`** (ثم فك الضغط داخل `~/.hermes/skills/` على خادم Hermes) أو **`Import Skills (.zip)`** (يفحصها `ThreatScanner` تلقائيًا).

---

## 6) ربط بوابة Telegram الداخلية

### الخطوة 1: إنشاء البوت والحصول على Chat ID
1. افتح **`@BotFather`** في Telegram ← أرسل `/newbot` ← احفظ الـ **Bot Token**.
2. افتح محادثة مع البوت واضغط **Start** ثم أرسل أي رسالة مثل `hi`.
3. لمعرفة **Chat ID** الخاص بك، افتح الرابط التالي (أو نفّذه بـ `curl`):
```bash
curl -s "https://api.telegram.org/botYOUR_BOT_TOKEN/getUpdates"
```
وابحث عن القيمة الرقمية لـ `"chat":{"id": 123456789}`.

### الخطوة 2: إعداد البوابة داخل التطبيق
1. افتح **التشغيل (Runtime)** ← **بوابة تيليجرام** (أو **الإعدادات** ← **جسر تيليجرام**).
2. أدخل **Bot Token** (يُحفظ مشفّرًا في KeyVault).
3. في **معرفات المحادثات المعتمدة (مفصولة بفاصلة)** ضع الـ Chat ID الخاص بك فقط (مثال: `123456789`).
   - أي مرسل أو ضغطة زر من معرّف غير مدرج **يُرفض تمامًا (Hard Deny)** ولا يُرد عليه.
4. فعّل **`تفعيل جسر تيليجرام`**.
5. اضغط **`اختبار البوت`**، ثم **`سحب الرسائل الآن`** أو شغّل الخدمة الدائمة للاستماع التلقائي (`getUpdates` بمهلة `25` ثانية مع حفظ الـ `offset` داخل قاعدة البيانات).

### الأوامر المدعومة داخل محادثة Telegram
| الرسالة | النتيجة |
| :--- | :--- |
| أي نص حر | يبدأ مهمة **Solo** (بحد أقصى مهمة نشطة واحدة لكل محادثة) |
| `/status` | يعرض حالة المهمة الحالية والموافقات المعلّقة |
| `/stop` | يوقف المهمة النشطة بأمان |
| `/projects` | يعرض المشاريع المسجّلة |
| أزرار `Approve` / `Deny` | ترد مباشرة على طلبات الموافقة داخل `HookEngine` |

- الرسائل الأطول من **4,096 حرفًا** تُقسّم تلقائيًا.
- الملفات الناتجة تُرسل كمستندات عبر `sendDocument` (بحد أقصى **20 MB**).

---

## 7) ربط خوادم MCP (`HTTP/SSE` و`Stdio`)

### أ) خادم MCP عبر HTTP/SSE
1. افتح **التشغيل (Runtime)** ← **خوادم MCP** (أو من الإعدادات).
2. اضغط **`إضافة خادم MCP`**:
   - **Name:** اسم الخادم (يُستخدم في اسم الأداة `mcp.<server>.<tool>`).
   - **URL:** رابط `https://...` (أو `localhost`/LAN HTTP مع تحذير).
   - **Bearer Token:** اختياري (يُحفظ في KeyVault).
3. اضغط **`مزامنة الأدوات`** لتحميل الأدوات وتسجيلها.

### ب) خادم MCP عبر Stdio (بواسطة Termux / Remote Sidecar)
يوفّر `termux_agent_server.py` (v6) نقاط نهاية لتشغيل أي خادم MCP من النوع stdio بدون استخدام shell (`shell=False`):

```bash
# عرض خوادم MCP الشغالة حاليًا
curl -s -H "Authorization: Bearer YOUR_TOKEN" http://127.0.0.1:8643/mcp

# تشغيل خادم MCP stdio جديد
curl -s -X POST http://127.0.0.1:8643/mcp/spawn \
  -H "Authorization: Bearer YOUR_TOKEN" \
  -H "Content-Type: application/json" \
  -d '{
    "name": "echo",
    "command": "python3",
    "args": ["/path/to/mcp_server.py"],
    "env": {}
  }'

# إرسال طلب JSON-RPC
curl -s -X POST http://127.0.0.1:8643/mcp/MCP_ID/rpc \
  -H "Authorization: Bearer YOUR_TOKEN" \
  -H "Content-Type: application/json" \
  -d '{"jsonrpc":"2.0","id":1,"method":"tools/list","params":{}}'

# إيقاف وحذف خادم MCP
curl -s -X DELETE -H "Authorization: Bearer YOUR_TOKEN" http://127.0.0.1:8643/mcp/MCP_ID
```

ملاحظات أمان MCP:
- المستوى الافتراضي لكل أداة MCP هو **Tier 1**.
- خوادم **`STDIO_SIDECAR`** تتطلب موافقة المستخدم عند أول استخدام (**First-Use Approval**)، ويمكن تقييدها بقائمة أدوات مسموحة (**Allowlist**).

---

## 8) مرجع Sidecar v6 (متغيرات البيئة ونقاط النهاية)

### متغيرات البيئة لـ `termux_agent_server.py`
| المتغير | الافتراضي | الوظيفة |
| :--- | :--- | :--- |
| `AI_COMPANY_HOST` | `127.0.0.1` | عنوان الاستماع (اجعله `0.0.0.0` داخل Docker فقط) |
| `AI_COMPANY_PORT` | `8643` | البورت |
| `AI_COMPANY_TOKEN` | فارغ | رمز `Bearer` للمصادقة (يُوصى به دائمًا) |
| `AI_COMPANY_WORKSPACE` | المجلد الحالي | جذر مساحة العمل المسموح بالوصول إليه (معزول بـ `realpath`) |
| `AI_COMPANY_LOG` | `~/.ai_company_sidecar.log` | مسار ملف السجل |
| `AI_COMPANY_MAX_FS_BYTES` | `10485760` (10 MB) | الحد الأقصى لحجم عمليات `/fs/*` |

### نقاط النهاية (Endpoints)
| الطريقة | المسار | الوظيفة |
| :--- | :--- | :--- |
| `GET` | `/health` | فحص الحالة، مساحة القرص الحرة، والإصدار |
| `GET` | `/logs?lines=100` | قراءة آخر أسطر السجل |
| `POST` | `/exec` | تنفيذ أمر `{"command","cwd","timeout_s"}` |
| `POST` | `/jobs` | بدء مهمة خلفية `{"command","cwd"}` |
| `GET` | `/jobs/<id>?since=0` | متابعة مخرجات مهمة خلفية |
| `DELETE` | `/jobs/<id>` | إيقاف مهمة خلفية |
| `GET` | `/fs/ls?path=.&recursive=false` | استعراض ملفات داخل `WORKSPACE_ROOT` |
| `GET` | `/fs/get?path=...` | قراءة ملف داخل `WORKSPACE_ROOT` |
| `PUT` | `/fs/put` | كتابة ملف `{"path","content_b64","mkdirs":true}` |
| `GET` | `/mcp` | عرض خوادم MCP stdio النشطة |
| `POST` | `/mcp/spawn` | تشغيل خادم MCP stdio (`shell=False`) |
| `POST` | `/mcp/<id>/rpc` | تمرير JSON-RPC إلى خادم MCP |
| `DELETE` | `/mcp/<id>` | إيقاف خادم MCP وإنهاء مجموعة العمليات |

---

## 9) ميزات إضافية جاهزة بدون إعدادات إضافية

- **المشاركة إلى التطبيق (Android Share-In):** من أي تطبيق آخر اضغط **مشاركة (Share)** واختر **AI Company** لإرسال نصوص أو صور أو PDF أو عدة ملفات (بحد أقصى **20 MB** للملف)؛ تُنسخ آمنًا داخل `<workspace>/shared_in/` بدون أذونات تخزين شاملة وتبدأ مهمة **Solo** تلقائيًا.
- **الجدولة باللغة الطبيعية (Automations):** افتح **التشغيل (Runtime)** ← **الأتمتة والجدولة**، اكتب مثلًا: `every weekday at 9 send me a news digest` ← راجع صيغة Cron المقترحة وأكّدها ← اختر هدف التسليم: **`IN_APP`** أو **`NOTIFICATION`** أو **`TELEGRAM`**.
- **أوامر الشات السريعة (`Slash Commands`):** `/solo` · `/project` · `/plan` · `/compress` · `/usage` · `/model` · `/engine` · `/skills` · `/memory` · `/rules` · `/selftest` · `/help`.

---

## 10) الأمان واستكشاف الأخطاء وحلها

### تدوير الرموز الأمنية وتصدير سجل التدقيق
- **تدوير رمز Termux Sidecar:** من **Execution Runtime** اضغط **`Generate Token & Copy Setup`** من جديد، ثم أعد لصق الأمر في Termux ليحدّث التوكن في الطرفين.
- **سجل التدقيق:** من **التشغيل (Runtime)** ← **سجل التدقيق (Audit Log)** يمكنك التصدير نصيًا/CSV مع حذف تلقائي لأي أسرار (`sk-*`, `AIza*`, `nvapi-*`, `Bearer *`).

### أشهر المشاكل وحلها

| المشكلة | السبب المحتمل | الحل |
| :--- | :--- | :--- |
| **`Check /health` يفشل والتطبيق يعرض `SANDBOX`** | السيرفر لم يبدأ أو توقف أو التوكن مختلف | داخل Termux شغّل `tail -n 30 ~/.ai_company_sidecar.log` وتأكد بـ `curl -s http://127.0.0.1:8643/health`، أو أعد لصق أمر الإعداد |
| **صلاحية `RUN_COMMAND` مرفوضة** | `allow-external-apps` غير مفعّل أو لم يُمنح الإذن | شغّل أوامر `termux.properties` في القسم 3 + `termux-reload-settings` + اضغط `Grant RUN_COMMAND` |
| **Termux يُغلق تلقائيًا بعد دقائق** | قيود البطارية في أندرويد (Doze / Phantom Process Killer) | استثنِ `Termux` و`AI Company` من تحسين البطارية وتأكد من تشغيل `termux-wake-lock` |
| **`Blocked: public hosts must use https://`** | استخدام `http://` مع رابط عام أو IP عام | ضع الخادم خلف **Tailscale Serve** أو **Caddy / Nginx** برابط `https://` |
| **خطأ عند تشغيل موظف على Hermes** | الموظف غير مفعّل كموثوق | افتح **الفريق (Team)** ← ملف الموظف ← فعّل **`Trusted for Hermes`** |
| **Telegram لا يستجيب للرسائل** | Chat ID غير مضاف أو البوابة غير مفعّلة | تحقق من الرقم عبر `getUpdates`، أضفه في القائمة المعتمدة، وتأكد أن الـ Bot Token صحيح |
| **أدوات Python / Node مختفية** | التطبيق ما زال على `internal_sandbox` | اربط Termux أو Remote Runner ثم اضغط **`Probe Runtime`** |

### قائمة فحص سريعة بعد الإعداد
- [ ] `curl -s http://127.0.0.1:8643/health` يرجع JSON بنجاح.
- [ ] **`Check /health (60s)`** أخضر داخل **Execution Runtime**.
- [ ] **`Run 3-Command Smoke Test`** يمر `PASS`.
- [ ] **`Probe Runtime`** يعرض إصدارات `python` و`node` و`git`.
- [ ] *(اختياري)* **`Test Connection`** في **Hermes Servers** يعرض `/v1/capabilities`.
- [ ] *(اختياري)* اختبار البوت في **بوابة تيليجرام** يرد على `/status`.
