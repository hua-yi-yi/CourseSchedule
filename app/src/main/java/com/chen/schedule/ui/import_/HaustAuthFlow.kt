package com.chen.schedule.ui.import_

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.net.URI
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

internal const val HAUST_VPN_EAMS_ORIGIN = "https://jwgl-haust-edu-cn-s.haust.edu.cn"
internal const val HAUST_DIRECT_EAMS_ORIGIN = "https://jwgl.haust.edu.cn"
internal const val HAUST_VPN_LOGIN = "https://cas.haust.edu.cn/cas/login?service=https%3A%2F%2Fvpn.haust.edu.cn%3A443%2Fpassport%2Fv1%2Fauth%2Fcas%3FsfDomain%3Dxkp"
internal const val HAUST_VPN_EAMS_HOME = "$HAUST_VPN_EAMS_ORIGIN/eams/homeExt.action"
internal const val HAUST_DIRECT_EAMS_HOME = "$HAUST_DIRECT_EAMS_ORIGIN/eams/homeExt.action"
internal const val HAUST_VPN_COURSE_URL = "$HAUST_VPN_EAMS_ORIGIN/eams/courseTableForStd.action"

internal enum class HaustAuthFailureReason {
    LOCKED,
    CREDENTIALS,
    SMS_CODE,
    CAPTCHA,
    RATE_LIMIT,
    TIMEOUT,
    NETWORK,
    CANCELLED,
    VERIFICATION
}

internal data class HaustAuthFailure(
    val reason: HaustAuthFailureReason,
    val message: String
)

internal class HaustAuthException(val failure: HaustAuthFailure) : Exception(failure.message)

internal enum class HaustAuthRisk {
    NONE,
    IMAGE,
    COMPLEX
}

internal data class HaustAuthPage(
    val text: String,
    val error: String,
    val complex: Boolean,
    val captcha: Boolean,
    val image: Boolean,
    val dataUrl: String?
)

internal data class HaustPageInfo(
    val ids: String,
    val semester: String
)

internal object HaustAuthClassifier {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    private val errorRules: List<Pair<HaustAuthFailureReason, Regex>> = listOf(
        HaustAuthFailureReason.LOCKED to Regex(
            "(?:账号|账户|用户)(?:已被|已经被|已|被)?锁(?:定|住)|(?:账号|账户)被冻结"
        ),
        HaustAuthFailureReason.CREDENTIALS to Regex(
            "(?:用户名|学号|账号|账户|手机号)(?:或|/|和)密码(?:错误|不正确|有误|不匹配)|(?:登录|账户)?密码(?:输入)?(?:错误|不正确|有误)|(?:账号|账户|用户|手机号)(?:不存在|未注册|或密码错误)|(?:无效|错误)的凭据"
        ),
        HaustAuthFailureReason.SMS_CODE to Regex(
            "短信验证码(?:输入)?(?:错误|不正确|无效|已过期)|手机验证码(?:错误|无效|已过期)"
        ),
        HaustAuthFailureReason.CAPTCHA to Regex(
            "(?:图形)?验证码(?:输入)?(?:错误|不正确|有误|无效|已过期)"
        ),
        HaustAuthFailureReason.RATE_LIMIT to Regex(
            "(?:操作|请求|发送|验证)(?:过于|太)?频繁|发送次数(?:过多|已达上限)|请勿频繁操作|请稍后再试"
        ),
        HaustAuthFailureReason.TIMEOUT to Regex(
            "(?:登录|认证|会话|请求)(?:已)?(?:超时|过期)"
        ),
        HaustAuthFailureReason.NETWORK to Regex(
            "网络(?:连接失败|错误|异常)|无法访问此网站|网页无法打开|短信发送失败"
        )
    )

    private val complexRiskText = Regex(
        "请(?:完成|进行)安全验证|拖动滑块|拼图验证|点击下方按钮进行验证|请完成(?:人机|身份)验证"
    )
    private val casLoginRegex = Regex(
        "^https://cas(?:-haust-edu-cn-s)?\\.haust\\.edu\\.cn/cas/login(?:[?#]|$)",
        RegexOption.IGNORE_CASE
    )
    private val eamsRegex = Regex(
        "^https://(?:jwgl-haust-edu-cn-s|jwgl)\\.haust\\.edu\\.cn/eams/",
        RegexOption.IGNORE_CASE
    )
    private val eamsLandingRegex = Regex(
        "/eams/(?:loginExt|[^/]*login[^/]*\\.action)(?:[;?#]|$)",
        RegexOption.IGNORE_CASE
    )

    fun classifyAuthError(text: String?): HaustAuthFailure? {
        if (text.isNullOrBlank()) return null
        val compact = text.replace(Regex("\\s+"), "")
        for ((reason, pattern) in errorRules) {
            val match = pattern.find(compact)?.value
            if (match != null) return HaustAuthFailure(reason, match)
        }
        return null
    }

    fun classifyAuthRisk(page: HaustAuthPage): HaustAuthRisk {
        if (page.complex) return HaustAuthRisk.COMPLEX
        if (page.captcha && page.image) return HaustAuthRisk.IMAGE
        if (page.captcha || complexRiskText.containsMatchIn(page.text)) return HaustAuthRisk.COMPLEX
        return HaustAuthRisk.NONE
    }

    fun isCasPage(url: String?): Boolean = !url.isNullOrBlank() && casLoginRegex.containsMatchIn(url)

    fun isEams(url: String?): Boolean =
        !url.isNullOrBlank() && eamsRegex.containsMatchIn(url) && !url.contains("loginExt", ignoreCase = true)

    fun isEamsLanding(url: String?): Boolean = !url.isNullOrBlank() && eamsLandingRegex.containsMatchIn(url)

    fun isAllowedHaustHttps(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        return runCatching {
            val uri = URI(url)
            val host = uri.host?.lowercase().orEmpty()
            uri.scheme.equals("https", ignoreCase = true) &&
                (host == "haust.edu.cn" || host.endsWith(".haust.edu.cn"))
        }.getOrDefault(false)
    }

    fun casPageKey(url: String): String {
        return runCatching {
            val uri = URI(url)
            val scheme = uri.scheme?.lowercase() ?: return url.substringBefore('?')
            val host = uri.host?.lowercase() ?: return url.substringBefore('?')
            val port = if (uri.port > 0 && uri.port != 443) ":${uri.port}" else ""
            val path = uri.rawPath.orEmpty()
            "$scheme://$host$port$path"
        }.getOrElse { url.substringBefore('?') }
    }

    fun eamsOriginFor(url: String?, fallbackOrigin: String = HAUST_VPN_EAMS_ORIGIN): String {
        if (url.isNullOrBlank()) return fallbackOrigin
        return runCatching {
            val uri = URI(url)
            val host = uri.host?.lowercase().orEmpty()
            if (uri.scheme.equals("https", ignoreCase = true) &&
                (host == "jwgl-haust-edu-cn-s.haust.edu.cn" || host == "jwgl.haust.edu.cn")
            ) {
                "https://$host"
            } else {
                fallbackOrigin
            }
        }.getOrDefault(fallbackOrigin)
    }

    fun buildCourseTableUrl(origin: String, info: HaustPageInfo): String {
        val base = origin.trimEnd('/')
        val query = buildList {
            add("ignoreHead=1")
            if (info.semester.isNotBlank()) {
                add("semester.id=${URLEncoder.encode(info.semester, StandardCharsets.UTF_8.name())}")
            }
            add("setting.kind=std")
            add("startWeek=")
            if (info.ids.isNotBlank()) {
                add("ids=${URLEncoder.encode(info.ids, StandardCharsets.UTF_8.name())}")
            }
        }.joinToString("&")
        return "$base/eams/courseTableForStd!courseTable.action?$query"
    }

    /**
     * WebView.evaluateJavascript 返回 JSON 字面量:
     * 字符串会多包一层引号并转义,对象则原样返回,null 返回 "null"。
     */
    fun unquoteJsResult(raw: String?): String? {
        if (raw == null) return null
        val trimmed = raw.trim()
        if (trimmed == "null" || trimmed == "undefined") return null
        if (trimmed.length >= 2 && trimmed.startsWith("\"") && trimmed.endsWith("\"")) {
            return runCatching { json.parseToJsonElement(trimmed).jsonPrimitive.contentOrNull }
                .getOrElse { trimmed.substring(1, trimmed.length - 1) }
        }
        return trimmed
    }

    fun parseAuthPage(raw: String?): HaustAuthPage? {
        val jsonText = unquoteJsResult(raw) ?: return null
        if (!jsonText.startsWith("{")) return null
        return runCatching {
            val obj = json.parseToJsonElement(jsonText).jsonObject
            HaustAuthPage(
                text = obj["text"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                error = obj["error"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                complex = obj["complex"]?.jsonPrimitive?.booleanOrNull == true,
                captcha = obj["captcha"]?.jsonPrimitive?.booleanOrNull == true,
                image = obj["image"]?.jsonPrimitive?.booleanOrNull == true,
                dataUrl = obj["dataUrl"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            )
        }.getOrNull()
    }

    fun parseLoggedInCheck(raw: String?): Boolean {
        val jsonText = unquoteJsResult(raw) ?: return false
        if (!jsonText.startsWith("{")) return false
        return runCatching {
            json.parseToJsonElement(jsonText).jsonObject["ok"]?.jsonPrimitive?.booleanOrNull == true
        }.getOrDefault(false)
    }

    fun parsePageInfo(raw: String?): HaustPageInfo {
        val jsonText = unquoteJsResult(raw) ?: return HaustPageInfo("", "")
        if (!jsonText.startsWith("{")) return HaustPageInfo("", "")
        return runCatching {
            val obj = json.parseToJsonElement(jsonText).jsonObject
            HaustPageInfo(
                ids = obj["ids"]?.jsonPrimitive?.contentOrNull.orEmpty().trim(),
                semester = obj["semester"]?.jsonPrimitive?.contentOrNull.orEmpty().trim()
            )
        }.getOrDefault(HaustPageInfo("", ""))
    }
}

internal object HaustAuthScripts {
    /**
     * 参考 kexiaomiao/apps/web/src/android/lib/auth-flow.ts 的 authPageScript(school = true, ...)
     * 每次执行均在页面内重新校验 HTTPS 与学校白名单域名后再操作 DOM/凭据。
     */
    fun authPageScript(
        command: String,
        account: String = "",
        password: String = "",
        code: String = ""
    ): String {
        val fieldsJson = buildJsonObject {
            if (account.isNotEmpty()) put("account", account)
            if (password.isNotEmpty()) put("password", password)
            if (code.isNotEmpty()) put("code", code)
        }.toString()
        val commandJson = JsonPrimitive(command).toString()
        return """
            (() => {
              const command = $commandJson;
              if (location.protocol !== 'https:' ||
                  !/^(?:cas(?:-haust-edu-cn-s)?|webvpn|vpn|jwgl-haust-edu-cn-s|jwgl)\.haust\.edu\.cn$/i.test(location.hostname)) {
                return null;
              }
              if (command === 'password' &&
                  !(/^cas(?:-haust-edu-cn-s)?\.haust\.edu\.cn$/i.test(location.hostname) &&
                    /^\/cas\/login\/?$/i.test(location.pathname))) {
                return 'wrong-page';
              }
              const fields = $fieldsJson;
              const visible = (el) => !!el && el.getClientRects().length > 0 &&
                getComputedStyle(el).visibility !== 'hidden' && !el.closest('[hidden],[aria-hidden="true"]');
              const all = (selector) => Array.from(document.querySelectorAll(selector)).filter(visible);
              const textOf = (el) => String(el.innerText || el.value || el.getAttribute('aria-label') || el.title || '').trim();
              const compact = (text) => text.replace(/\s+/g, '');
              const controls = () => all('button,a,input[type=button],input[type=submit],[role=button],label,span,div,li,i')
                .filter((el) => !el.disabled && el.getAttribute('aria-disabled') !== 'true');
              const control = (pattern) => {
                const matched = controls().filter((el) => pattern.test(compact(textOf(el))));
                return matched.length ? matched[matched.length - 1] : null;
              };
              const inputs = all('input').filter((el) => !el.disabled && !el.readOnly);
              const hints = (el) => [el.id, el.name, el.placeholder, el.alt, el.title, el.className, el.getAttribute('src')].join(' ');
              const smsCode = inputs.find((el) => /sms|phonecode|mobilecode|msgcode|messagecode|vercode|短信|手机验证码/i.test(hints(el)));
              const captcha = inputs.find((el) => el !== smsCode && /captcha|validatecode|validcode|verifycode|randcode|checkcode|yzm|图形验证码/i.test(hints(el))) ||
                inputs.find((el) => el.type === 'text' && /code|验证码/i.test(hints(el)));
              const captchaImage = all('img').find((el) => !/quickCode/i.test(el.id || '') && !/createqr/i.test(el.getAttribute('src') || '') &&
                  /captcha|validatecode|verifycode|randcode|checkcode|yzm|验证码/i.test(hints(el))) ||
                (captcha && Array.from((captcha.parentElement && captcha.parentElement.parentElement ? captcha.parentElement.parentElement.querySelectorAll('img') : []))
                  .find((el) => visible(el) && el.width >= 35 && el.height <= 100));
              const toImage = (el) => {
                if (!el) return undefined;
                try {
                  if (el instanceof HTMLCanvasElement) return el.toDataURL('image/png');
                  if (!el.complete || !el.naturalWidth || !el.naturalHeight) return undefined;
                  if (/^data:image\/(?:png|jpeg);base64,/i.test(el.src)) return el.src;
                  const canvas = document.createElement('canvas');
                  canvas.width = el.naturalWidth;
                  canvas.height = el.naturalHeight;
                  canvas.getContext('2d').drawImage(el, 0, 0);
                  return canvas.toDataURL('image/png');
                } catch (_) { return undefined; }
              };
              const set = (el, value) => {
                Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value').set.call(el, value);
                for (const event of ['input', 'change', 'keyup']) el.dispatchEvent(new Event(event, { bubbles: true }));
              };
              const body = (document.body && document.body.innerText) || '';
              if (command === 'inspect') {
                return JSON.stringify({
                  text: body.slice(0, 6500),
                  error: all('[role=alert],#msg,#errorMsg,#errMsg,#errorTip,#err-txt,#err-txt2,#phoneMsg,#pwdMsg,#vercodeMsg,.err-tip,.err-txt,.error,.error-msg,.errorMsg,.login-error,.layui-layer-content,.toast,.tips-error')
                    .map(textOf).filter(Boolean).join('\n'),
                  complex: all('.geetest_panel,.geetest_popup_wrap,.geetest_box,.geetest_holder,.geetest_slider,.cx_captcha_wrap,.cx-captcha,.cx_captcha,.cxCaptcha,.captcha-box,.nc_wrapper,.slider-captcha,[id*="slider" i],[class*="drag-verify" i],iframe[src*="captcha" i],iframe[src*="geetest" i]')
                    .some((el) => el.clientHeight >= 25 && el.clientWidth >= 80),
                  captcha: !!captcha,
                  image: !!captchaImage,
                  dataUrl: toImage(captchaImage)
                });
              }
              if (command === 'captcha_refresh') {
                if (captchaImage) { captchaImage.click(); return 'clicked'; }
                return 'missing';
              }
              const password = inputs.find((el) => el.type === 'password');
              const accounts = inputs.filter((el) => el !== captcha && el !== smsCode && /^(text|tel|email|number|search|)$/i.test(el.type || ''));
              const account = accounts.find((el) => /user|account|phone|mobile|student|学号|手机号|工号/i.test(hints(el))) || accounts[0];
              const submitCands = all('#loginBtn,#loginButton,button[type=submit],input[type=submit]');
              const submit = control(/^(?:登\s*录|立即登录|确认登录|统一身份认证登录)$/) ||
                (submitCands.length ? submitCands[submitCands.length - 1] : null);
              if (!account || !password || !submit || (captcha && !fields.code)) return 'missing';
              set(account, fields.account || '');
              set(password, fields.password || '');
              if (captcha && fields.code) set(captcha, fields.code);
              submit.click();
              return 'submitted';
            })()
        """.trimIndent()
    }

    /** 教务首页正文判定：确认真的进了教务系统，避免被 CAS 中间页误判。 */
    val LOGGED_IN_JS = """
        (() => {
          const t = (document.body && document.body.innerText) || '';
          const hasNav = /退出|个人信息|课表查询|我的课表|考试安排|成绩查询|我的课程/.test(t);
          const isLogin = /统一身份认证|用户登录|用户名|忘记密码/.test(t);
          return JSON.stringify({
            ok: hasNav && !isLogin,
            url: location.href,
            len: t.length
          });
        })()
    """.trimIndent()

    // The HAUST homepage can put teaching-week text in a same-origin frame.
    // Reference: kexiaomiao, apps/web/src/android/api.ts, INFO_JS.
    val TEACHING_WEEK_JS = """
        (() => {
          const weeks = new Set();
          function scan(doc, depth) {
            if (!doc || depth > 2 || doc.location?.origin !== location.origin) return;
            const text = doc.body?.innerText || '';
            for (const item of text.matchAll(/第\s*(\d{1,2})\s*教学周/g)) {
              weeks.add(Number(item[1]));
            }
            for (const frame of doc.querySelectorAll('iframe, frame')) {
              scan(frame.contentDocument, depth + 1);
            }
          }
          scan(document, 0);
          return weeks.size === 1 ? [...weeks][0] : null;
        })()
    """.trimIndent()

    /** 教务 CAS 回来后会停在「统一身份认证登录」落地页，自动点击一次「登录」进入系统。 */
    val LANDING_CLICK_JS = """
        (() => {
          const norm = (s) => (s || '').replace(/\s+/g, '');
          const cands = Array.from(document.querySelectorAll('button, a, input[type=submit], input[type=button], .el-button, div, span, [role=button]'))
            .filter((el) => el.offsetParent !== null)
            .filter((el) => /^登录$|^统一身份认证登录$|^立即登录$/.test(norm(el.innerText || el.value || '')));
          if (!cands.length) return 'none';
          cands[0].click();
          return 'clicked';
        })()
    """.trimIndent()

    /** 从课表入口页抠出后端需要的 ids 与当前学期 semester.id。 */
    val PAGE_INFO_JS = """
        (() => {
          const html = document.documentElement ? document.documentElement.outerHTML : '';
          const ids = (html.match(/addInput\(form,\s*"ids",\s*"(\d+)"/) || [])[1] || '';
          const ck = (document.cookie.match(/semester\.id=(\d+)/) || [])[1] || '';
          const hidden = document.querySelector('#semesterCalendar_target');
          const scriptSem = (html.match(/semesterCalendar\(\{[^}]*value:\s*"(\d+)"/) || [])[1] || '';
          const bar = document.querySelector('select[name="project.id"]');
          return JSON.stringify({
            ids: ids,
            semester: ck || (hidden ? hidden.value : '') || scriptSem || (bar ? bar.value : '')
          });
        })()
    """.trimIndent()

    /** The entry page has week options. The table request returns a fragment without them. */
    fun semesterMetadataScript(semesterId: String): String {
        val id = semesterId.toIntOrNull() ?: return "null"
        return """
            (() => {
              const field = document.querySelector('input[id$="Semester"]');
              const weeks = Array.from(document.querySelectorAll('#startWeek option'))
                .map(option => Number(option.value)).filter(week => week > 0);
              const totalWeeks = weeks.every((week, index) => week === index + 1) ? weeks.length : 0;
              const key = '__courseScheduleSemester_' + $id;
              if (!field) return null;
              if (field.value.trim()) return {name: field.value.trim(), totalWeeks};
              if (!window[key]) {
                window[key] = {pending: true};
                fetch('/eams/dataQuery.action', {
                  method: 'POST',
                  body: new URLSearchParams({tagId: field.id, dataType: 'semesterCalendar'})
                }).then(response => response.ok ? response.text() : '').then(text => {
                  const entries = text.matchAll(/id:\s*(\d+)\s*,\s*schoolYear:\s*"(\d{4}-\d{4})"\s*,\s*name:\s*"([12])"/g);
                  const term = Array.from(entries).find(entry => Number(entry[1]) === $id);
                  window[key] = {name: term ? term[2] + '学年' + term[3] + '学期' : '', totalWeeks};
                }).catch(() => { window[key] = {name: '', totalWeeks}; });
              }
              return window[key];
            })()
        """.trimIndent()
    }

    /** 判断是否撞上教务系统「请不要过快点击」反刷页。 */
    val TOO_FAST_JS = """
        (() => (((document.body && document.body.innerText) || '').indexOf('请不要过快点击') >= 0))()
    """.trimIndent()

    /** 等待课表网格、理论课程或实验安排渲染完成。 */
    val COURSE_READY_JS = """
        (() => {
          const norm = (s) => (s || '').replace(/\s+/g, ' ').trim();
          if (document.getElementById('manualArrangeCourseTable')) return true;
          const body = (document.body && document.body.innerText) || '';
          if (/理论课程安排|实验(?:课程)?安排/.test(body)) return true;
          return Array.from(document.querySelectorAll('table')).some((t) => {
            if (!t.rows || !t.rows[0]) return false;
            const head = Array.from(t.rows[0].cells).map((c) => norm(c.innerText));
            return head.some((h) => h === '任课教师') && head.some((h) => h === '学分');
          });
        })()
    """.trimIndent()
}
