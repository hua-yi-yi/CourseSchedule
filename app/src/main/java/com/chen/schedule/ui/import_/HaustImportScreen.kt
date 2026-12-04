package com.chen.schedule.ui.import_

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Base64
import android.view.View
import android.webkit.CookieManager
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.webkit.ProxyConfig
import androidx.webkit.ProxyController
import androidx.webkit.WebViewFeature
import com.chen.schedule.BuildConfig
import com.chen.schedule.data.repository.CourseImportService
import com.chen.schedule.data.repository.SemesterRepository
import com.chen.schedule.data.scraper.HaustPageParser
import com.chen.schedule.data.scraper.HaustSemesterCalendar
import com.chen.schedule.data.scraper.HaustTeachingWeek
import com.chen.schedule.domain.model.Course
import com.chen.schedule.domain.model.CoursePalette
import com.chen.schedule.ui.theme.ScheduleStyle
import com.chen.schedule.ui.theme.ScheduleTopAppBar
import com.chen.schedule.widget.WidgetUpdater
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.util.concurrent.Executor
import javax.inject.Inject
import kotlin.coroutines.resume

private enum class HaustImportMode { NATIVE, MANUAL }

private sealed class CaptchaResponse {
    data class Submit(val code: String) : CaptchaResponse()
    data object Refresh : CaptchaResponse()
    data object Cancel : CaptchaResponse()
}

private data class CaptchaPrompt(
    val dataUrl: String,
    val message: String,
    val deferred: CompletableDeferred<CaptchaResponse>
)

private class WebViewNavTracker {
    @Volatile
    var currentUrl: String = ""

    @Volatile
    var pageFinishSeq: Int = 0
}

private fun adaptHaustPage(view: WebView, url: String) {
    val host = Uri.parse(url).host.orEmpty()
    val css = when {
        host == "cas.haust.edu.cn" || host == "cas-haust-edu-cn-s.haust.edu.cn" -> """
            html,body{max-width:100%!important;overflow-x:hidden!important}
            input,button,select{font-size:16px!important}
            img{max-width:100%!important;height:auto!important}
        """.trimIndent()
        host.startsWith("jwgl-") || host == "jwgl.haust.edu.cn" -> """
            html,body{max-width:100%!important;min-width:0!important}
            iframe{max-width:100%!important}
            #manualArrangeCourseTable{min-width:900px!important}
            .gridtable,.grid{overflow-x:auto!important;-webkit-overflow-scrolling:touch!important}
        """.trimIndent()
        else -> ""
    }
    val escaped = JSONObject.quote(css)
    view.evaluateJavascript(
        """
        (function(){
          if(location.hostname.indexOf('jwgl-')===0){
            document.querySelectorAll('a[href]').forEach(function(a){
              var href=a.getAttribute('href')||'';
              if(href.indexOf('https://jwgl.haust.edu.cn/')===0){
                a.setAttribute('href',href.replace('https://jwgl.haust.edu.cn/','https://jwgl-haust-edu-cn-s.haust.edu.cn/'));
              }
            });
            if(location.pathname.endsWith('/courseTableForStd.action') && !window.__courseScheduleTableSubmitted){
              window.__courseScheduleTableSubmitted=true;
              var source=Array.from(document.scripts).map(function(s){return s.text||'';}).join('\n');
              var semester=source.match(/semesterCalendar\(\{[^}]*value:\s*"(\d+)"/);
              var student=source.match(/addInput\(form,\s*"ids",\s*"(\d+)"\)/);
              if(semester && student){
                var form=document.createElement('form');
                form.method='post';
                form.action='/eams/courseTableForStd!courseTable.action';
                [['setting.kind','std'],['startWeek',''],['semester.id',semester[1]],['ids',student[1]],['ignoreHead','1']].forEach(function(pair){
                  var input=document.createElement('input');input.name=pair[0];input.value=pair[1];form.appendChild(input);
                });
                document.body.appendChild(form);
                setTimeout(function(){form.submit();},100);
              }
            }
          }
          document.querySelectorAll('a[target]').forEach(function(a){a.removeAttribute('target');});
          if(!window.__courseScheduleOpenPatched){
            window.__courseScheduleOpenPatched=true;
            window.open=function(url){if(url){window.location.href=url;}return window;};
          }
          var meta=document.querySelector('meta[name="viewport"]');
          if(!meta){meta=document.createElement('meta');meta.name='viewport';document.head.appendChild(meta);}
          meta.content='width=device-width,initial-scale=1,maximum-scale=5,user-scalable=yes';
          var style=document.getElementById('course-schedule-mobile-style');
          if(!style){style=document.createElement('style');style.id='course-schedule-mobile-style';document.head.appendChild(style);}
          style.textContent=$escaped;
        })()
        """.trimIndent(),
        null
    )
}

private suspend fun WebView.evalJs(script: String): String? = suspendCancellableCoroutine { cont ->
    evaluateJavascript(script) { value ->
        if (cont.isActive) cont.resume(value)
    }
}

private suspend fun clearAllWebViewCookies() = suspendCancellableCoroutine { cont ->
    val cm = CookieManager.getInstance()
    cm.removeAllCookies {
        cm.flush()
        if (cont.isActive) cont.resume(Unit)
    }
}

private suspend fun loadUrlAndSettle(
    webView: WebView,
    tracker: WebViewNavTracker,
    url: String,
    timeoutMs: Long = 20_000L
): String {
    val startSeq = tracker.pageFinishSeq
    tracker.currentUrl = url
    webView.loadUrl(url)
    val deadline = System.currentTimeMillis() + timeoutMs
    while (System.currentTimeMillis() < deadline) {
        delay(350)
        val cur = tracker.currentUrl
        if (cur.startsWith("load-error:")) return cur
        if (tracker.pageFinishSeq > startSeq) {
            val first = webView.url ?: cur
            delay(650)
            val second = webView.url ?: tracker.currentUrl
            if (first.isNotBlank() && first == second) {
                CookieManager.getInstance().flush()
                return second
            }
        }
    }
    return webView.url ?: tracker.currentUrl
}

private fun decodeDataUrlBitmap(dataUrl: String): Bitmap? {
    val comma = dataUrl.indexOf(',')
    if (comma < 0) return null
    return runCatching {
        val bytes = Base64.decode(dataUrl.substring(comma + 1), Base64.DEFAULT)
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
    }.getOrNull()
}

@HiltViewModel
class HaustImportViewModel @Inject constructor(
    private val semesters: SemesterRepository,
    private val importService: CourseImportService,
    @ApplicationContext private val context: Context
) : ViewModel() {
    var preview by mutableStateOf<List<Course>>(emptyList()); private set
    var review by mutableStateOf<com.chen.schedule.util.ImportReviewContext?>(null); private set
    var message by mutableStateOf(""); private set
    /** 导入成功后的提示;非空时弹出「导入成功」对话框,确定后返回主页。 */
    var successMessage by mutableStateOf<String?>(null); private set
    var initialImportMessage by mutableStateOf<String?>(null); private set
    var busy by mutableStateOf(false); private set
    /** WebVPN/CAS 双登录的内存中转凭据;仅本会话有效,不持久化。 */
    val loginRelay = HaustLoginRelay()
    private val credentialStore = HaustCredentialStore(context)

    internal fun readSavedCredential(): HaustCredentialStore.Credential? = credentialStore.read()
    internal fun saveCredential(username: String, password: String): Boolean = credentialStore.write(username, password)
    internal fun clearSavedCredential(): Boolean = credentialStore.clear()

    fun clearPreview() { if (!busy) preview = emptyList() }
    fun report(text: String) { message = text }
    fun dismissSuccess() { successMessage = null }
    fun dismissInitialImport() { initialImportMessage = null }
    suspend fun needsSemester(): Boolean = semesters.getCurrentSemester() == null

    fun parse(raw: String) {
        if (busy) return
        viewModelScope.launch { parseAsync(raw) }
    }

    internal suspend fun parseAsync(
        raw: String,
        semesterName: String = "",
        totalWeeks: Int = 0,
        teachingWeek: HaustTeachingWeek? = null
    ): String? {
        if (busy) return "正在处理课表，请稍候"
        busy = true
        return try {
            val initialSetup = needsSemester()
            val (incoming, newSemester, html) = withContext(Dispatchers.Default) {
                val payload = JSONObject(raw)
                require(!payload.has("error")) { payload.optString("error") }
                val html = payload.getString("html")
                val courses = HaustPageParser.parse(html)
                val semester = if (initialSetup) {
                    HaustSemesterCalendar.resolve(
                        payload.optString("semester").ifBlank { semesterName },
                        html,
                        reportedWeeks = totalWeeks,
                        teachingWeek = teachingWeek
                    )
                } else null
                Triple(courses, semester, html)
            }
            val initialized = newSemester?.let { importService.initializeHaust(it, incoming) }
            val colored = CoursePalette.assignColors(incoming)
            val reviewContext = if (initialized == null) importService.review(colored, "haust") else null
            val dest = reviewContext?.semester ?: requireNotNull(newSemester)
            com.chen.schedule.util.ImportSnapshotManager.record(
                context = context,
                source = "河南科技大学教务 (WebVPN)",
                semesterName = dest.name,
                totalWeeks = dest.totalWeeks,
                courses = colored,
                rawContent = html
            )
            if (initialized != null) {
                initialImportMessage = initialized.message
                WidgetUpdater.refreshAll(context)
            } else {
                review = reviewContext
                preview = colored
            }
            message = ""
            null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val err = e.message ?: "读取失败"
            message = err
            err
        } finally {
            busy = false
        }
    }

    fun confirm(selection: com.chen.schedule.util.ImportSelection) {
        if (review == null || busy || preview.isEmpty()) return
        busy = true
        viewModelScope.launch {
            try {
                val result = importService.applyReviewed(selection, requireNotNull(review))
                preview = emptyList()
                successMessage = result.message
                WidgetUpdater.refreshAll(context)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message = e.message ?: "导入失败"
            } finally {
                busy = false
            }
        }
    }
}

@SuppressLint("SetJavaScriptEnabled", "JavascriptInterface")
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HaustImportScreen(onNavigateBack: () -> Unit, viewModel: HaustImportViewModel = hiltViewModel()) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val focusManager = LocalFocusManager.current
    val executor = remember { Executor { command -> android.os.Handler(android.os.Looper.getMainLooper()).post(command) } }
    val extractScript = remember { context.assets.open("haust-extract.js").bufferedReader().use { it.readText() } }
    LaunchedEffect(viewModel.initialImportMessage) {
        val result = viewModel.initialImportMessage ?: return@LaunchedEffect
        android.widget.Toast.makeText(context, result, android.widget.Toast.LENGTH_SHORT).show()
        viewModel.dismissInitialImport()
        onNavigateBack()
    }

    var browser by remember { mutableStateOf<WebView?>(null) }
    val navTracker = remember { WebViewNavTracker() }
    var ready by remember { mutableStateOf(false) }
    var reading by remember { mutableStateOf(false) }
    var address by remember { mutableStateOf("") }

    var mode by remember { mutableStateOf(HaustImportMode.NATIVE) }
    var useCampusDirect by remember { mutableStateOf(false) }
    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var passwordVisible by remember { mutableStateOf(false) }
    var rememberCredential by remember { mutableStateOf(true) }
    var hasSavedCredential by remember { mutableStateOf(false) }

    var authStage by remember { mutableStateOf<String?>(null) }
    var authError by remember { mutableStateOf("") }
    var riskRevealed by remember { mutableStateOf(false) }
    var captchaPrompt by remember { mutableStateOf<CaptchaPrompt?>(null) }
    var sessionLoggedIn by remember { mutableStateOf(false) }
    var sessionTeachingWeek by remember { mutableStateOf<HaustTeachingWeek?>(null) }
    var loggedInAccount by remember { mutableStateOf("") }
    var activeEamsOrigin by remember { mutableStateOf(HAUST_VPN_EAMS_ORIGIN) }
    var authJob by remember { mutableStateOf<Job?>(null) }

    LaunchedEffect(Unit) {
        val saved = withContext(Dispatchers.IO) { viewModel.readSavedCredential() }
        if (saved != null) {
            username = saved.username
            password = saved.password
            hasSavedCredential = true
        }
    }

    fun cancelActiveAuth(clearError: Boolean = false) {
        captchaPrompt?.deferred?.complete(CaptchaResponse.Cancel)
        captchaPrompt = null
        authJob?.cancel()
        authJob = null
        authStage = null
        riskRevealed = false
        browser?.stopLoading()
        if (clearError) authError = ""
    }

    suspend fun fetchCoursesAutomatically(webView: WebView, eamsOrigin: String) {
        authStage = "登录成功，正在打开我的课表…"
        val courseEntryUrl = "$eamsOrigin/eams/courseTableForStd.action"
        val entryLanded = loadUrlAndSettle(webView, navTracker, courseEntryUrl, timeoutMs = 20_000L)
        if (entryLanded.startsWith("load-error:")) {
            throw HaustAuthException(HaustAuthFailure(HaustAuthFailureReason.NETWORK, "无法打开课表页面，请检查网络后重试"))
        }
        var pageInfo = HaustAuthClassifier.parsePageInfo(webView.evalJs(HaustAuthScripts.PAGE_INFO_JS))
        if (pageInfo.ids.isBlank()) {
            for (attempt in 1..6) {
                delay(400)
                pageInfo = HaustAuthClassifier.parsePageInfo(webView.evalJs(HaustAuthScripts.PAGE_INFO_JS))
                if (pageInfo.ids.isNotBlank()) break
            }
        }
        val needsSemester = viewModel.needsSemester()
        var semesterName = ""
        var totalWeeks = 0
        if (needsSemester && pageInfo.semester.isNotBlank()) {
            val metadataScript = HaustAuthScripts.semesterMetadataScript(pageInfo.semester)
            val deadline = System.currentTimeMillis() + 6_000L
            while (System.currentTimeMillis() < deadline) {
                val rawMetadata = webView.evalJs(metadataScript)
                val metadata = rawMetadata?.let { runCatching { JSONObject(it) }.getOrNull() }
                if (metadata == null || !metadata.optBoolean("pending")) {
                    semesterName = metadata?.optString("name").orEmpty()
                    totalWeeks = metadata?.optInt("totalWeeks") ?: 0
                    break
                }
                delay(250)
            }
        }
        val alreadyRendered = pageInfo.ids.isBlank() &&
            HaustAuthClassifier.unquoteJsResult(webView.evalJs(HaustAuthScripts.COURSE_READY_JS)) == "true"

        if (!alreadyRendered) {
            val tableUrl = HaustAuthClassifier.buildCourseTableUrl(eamsOrigin, pageInfo)
            authStage = "正在读取课表数据…"
            // 两次教务请求间隔，避免触发「请不要过快点击」反刷
            delay(700)
            var tableLanded = loadUrlAndSettle(webView, navTracker, tableUrl, timeoutMs = 20_000L)
            if (tableLanded.startsWith("load-error:")) {
                throw HaustAuthException(HaustAuthFailure(HaustAuthFailureReason.NETWORK, "课表页面加载失败，请重试"))
            }
            if (HaustAuthClassifier.unquoteJsResult(webView.evalJs(HaustAuthScripts.TOO_FAST_JS)) == "true") {
                authStage = "教务系统限流保护中，稍后自动重试…"
                delay(2500)
                tableLanded = loadUrlAndSettle(webView, navTracker, tableUrl, timeoutMs = 20_000L)
            }
            if (HaustAuthClassifier.isCasPage(tableLanded) || HaustAuthClassifier.isEamsLanding(tableLanded)) {
                sessionLoggedIn = false
                throw HaustAuthException(HaustAuthFailure(HaustAuthFailureReason.TIMEOUT, "教务会话已失效，请重新登录"))
            }
        }

        val waitDeadline = System.currentTimeMillis() + 18_000L
        while (System.currentTimeMillis() < waitDeadline) {
            val readyFlag = HaustAuthClassifier.unquoteJsResult(webView.evalJs(HaustAuthScripts.COURSE_READY_JS))
            if (readyFlag == "true") break
            delay(450)
        }

        val calendarDeadline = System.currentTimeMillis() + 4_000L
        var raw = webView.evalJs(extractScript)
        while (needsSemester && semesterName.isBlank() && System.currentTimeMillis() < calendarDeadline) {
            val payload = raw?.let { runCatching { JSONObject(it) }.getOrNull() }
            if (payload == null || payload.has("error") || payload.optString("semester").isNotBlank()) break
            delay(250)
            raw = webView.evalJs(extractScript)
        }
        if (raw.isNullOrBlank() || raw == "null") {
            throw HaustAuthException(HaustAuthFailure(HaustAuthFailureReason.VERIFICATION, "未能读取课表页面，可切换到手动网页查看"))
        }
        val parseError = viewModel.parseAsync(raw, semesterName, totalWeeks, sessionTeachingWeek)
        if (parseError != null) {
            throw HaustAuthException(HaustAuthFailure(HaustAuthFailureReason.VERIFICATION, parseError))
        }
    }

    suspend fun driveSchoolAuthAndFetch(
        webView: WebView,
        account: String,
        pwd: String,
        rememberChoice: Boolean,
        directCampus: Boolean
    ) {
        val targetOrigin = if (directCampus) HAUST_DIRECT_EAMS_ORIGIN else HAUST_VPN_EAMS_ORIGIN
        val startUrl = if (directCampus) HAUST_DIRECT_EAMS_HOME else HAUST_VPN_EAMS_HOME

        if (sessionLoggedIn && loggedInAccount == account && activeEamsOrigin == targetOrigin) {
            fetchCoursesAutomatically(webView, targetOrigin)
            return
        }

        authStage = "正在准备认证环境…"
        sessionLoggedIn = false
        sessionTeachingWeek = null
        clearAllWebViewCookies()
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(webView, true)

        authStage = "正在连接统一身份认证…"
        navTracker.currentUrl = startUrl
        webView.loadUrl(startUrl)

        val submitted = mutableSetOf<String>()
        val retriedCaptcha = mutableSetOf<String>()
        var landingClickedUrl = ""
        var portalRedirectedUrl = ""
        var riskUrl = ""
        var lastLoadError = ""
        val deadline = System.currentTimeMillis() + 5 * 60_000L

        while (System.currentTimeMillis() < deadline) {
            val currentUrl = navTracker.currentUrl.ifBlank { webView.url.orEmpty() }
            if (currentUrl.startsWith("load-error:")) {
                // 连续两次读到同一 load-error 才判网络失败，避免瞬态重定向误杀
                if (lastLoadError == currentUrl) {
                    val code = currentUrl.split(':').getOrNull(1).orEmpty()
                    val msg = if (code.isNotBlank()) {
                        "无法访问认证页面（错误码 $code），请检查网络后重试"
                    } else {
                        "无法访问认证页面，请检查网络后重试"
                    }
                    throw HaustAuthException(HaustAuthFailure(HaustAuthFailureReason.NETWORK, msg))
                }
                lastLoadError = currentUrl
                delay(550)
                continue
            }
            lastLoadError = ""

            if (riskUrl.isNotEmpty() && riskUrl != currentUrl) {
                riskRevealed = false
                riskUrl = ""
            }

            if ((currentUrl.startsWith("https://vpn.haust.edu.cn/portal", ignoreCase = true) ||
                    currentUrl.startsWith("https://webvpn.haust.edu.cn/portal", ignoreCase = true)) &&
                portalRedirectedUrl != currentUrl
            ) {
                portalRedirectedUrl = currentUrl
                authStage = "正在进入 VPN 教务…"
                navTracker.currentUrl = startUrl
                webView.loadUrl(startUrl)
                delay(800)
                continue
            }

            if (HaustAuthClassifier.isEams(currentUrl) && !HaustAuthClassifier.isEamsLanding(currentUrl)) {
                val ok = HaustAuthClassifier.parseLoggedInCheck(webView.evalJs(HaustAuthScripts.LOGGED_IN_JS))
                if (ok) {
                    riskRevealed = false
                    CookieManager.getInstance().flush()
                    if (viewModel.needsSemester()) {
                        for (attempt in 1..5) {
                            val week = HaustAuthClassifier.unquoteJsResult(
                                webView.evalJs(HaustAuthScripts.TEACHING_WEEK_JS)
                            )?.toIntOrNull()
                            if (week != null) {
                                sessionTeachingWeek = HaustTeachingWeek(week, java.time.Instant.now())
                                break
                            }
                            if (attempt < 5) delay(250)
                        }
                    }
                    sessionLoggedIn = true
                    loggedInAccount = account
                    val resolvedOrigin = HaustAuthClassifier.eamsOriginFor(currentUrl, targetOrigin)
                    activeEamsOrigin = resolvedOrigin
                    withContext(Dispatchers.IO) {
                        if (rememberChoice) {
                            hasSavedCredential = viewModel.saveCredential(account, pwd)
                        } else {
                            viewModel.clearSavedCredential()
                            hasSavedCredential = false
                        }
                    }
                    fetchCoursesAutomatically(webView, resolvedOrigin)
                    return
                }
            }

            if (HaustAuthClassifier.isEamsLanding(currentUrl) && landingClickedUrl != currentUrl) {
                val clickResult = HaustAuthClassifier.unquoteJsResult(webView.evalJs(HaustAuthScripts.LANDING_CLICK_JS))
                if (clickResult == "clicked") {
                    landingClickedUrl = currentUrl
                    authStage = "正在进入教务系统…"
                }
            }

            val page = HaustAuthClassifier.parseAuthPage(webView.evalJs(HaustAuthScripts.authPageScript("inspect")))
            if (page != null) {
                val failure = HaustAuthClassifier.classifyAuthError(page.error)
                    ?: HaustAuthClassifier.classifyAuthError(page.text)
                val risk = HaustAuthClassifier.classifyAuthRisk(page)
                val key = HaustAuthClassifier.casPageKey(currentUrl)
                val retryCaptcha = key in submitted &&
                    failure?.reason == HaustAuthFailureReason.CAPTCHA &&
                    risk == HaustAuthRisk.IMAGE &&
                    key !in retriedCaptcha

                if (failure != null && !retryCaptcha) {
                    throw HaustAuthException(failure)
                }

                if (risk == HaustAuthRisk.COMPLEX || (risk == HaustAuthRisk.IMAGE && page.dataUrl.isNullOrBlank())) {
                    riskRevealed = true
                    riskUrl = currentUrl
                } else {
                    if (riskUrl.isNotEmpty()) {
                        riskRevealed = false
                        riskUrl = ""
                    }
                    if (HaustAuthClassifier.isCasPage(currentUrl) &&
                        (retryCaptcha || (key !in submitted && submitted.size < 2))
                    ) {
                        var captchaCode = ""
                        if (risk == HaustAuthRisk.IMAGE && !page.dataUrl.isNullOrBlank()) {
                            val deferred = CompletableDeferred<CaptchaResponse>()
                            captchaPrompt = CaptchaPrompt(
                                dataUrl = page.dataUrl,
                                message = failure?.message ?: "请输入图片中的验证码",
                                deferred = deferred
                            )
                            val response = try {
                                deferred.await()
                            } finally {
                                captchaPrompt = null
                            }
                            when (response) {
                                CaptchaResponse.Cancel -> {
                                    throw HaustAuthException(HaustAuthFailure(HaustAuthFailureReason.CANCELLED, "登录已取消"))
                                }
                                CaptchaResponse.Refresh -> {
                                    authStage = "正在刷新验证码…"
                                    webView.evalJs(HaustAuthScripts.authPageScript("captcha_refresh"))
                                    delay(600)
                                    continue
                                }
                                is CaptchaResponse.Submit -> {
                                    captchaCode = response.code
                                    authStage = "正在提交验证码…"
                                }
                            }
                        }

                        val submitResult = HaustAuthClassifier.unquoteJsResult(
                            webView.evalJs(
                                HaustAuthScripts.authPageScript(
                                    command = "password",
                                    account = account,
                                    password = pwd,
                                    code = captchaCode
                                )
                            )
                        )
                        if (submitResult == "submitted") {
                            if (retryCaptcha) retriedCaptcha.add(key)
                            submitted.add(key)
                            authStage = if (submitted.size == 1) {
                                "正在提交统一身份认证…"
                            } else {
                                "正在校验教务会话…"
                            }
                            delay(1100)
                            continue
                        }
                    }
                }
            }
            delay(550)
        }
        throw HaustAuthException(HaustAuthFailure(HaustAuthFailureReason.TIMEOUT, "统一身份认证登录超时，请重试"))
    }

    fun startNativeLogin() {
        val acc = username.trim()
        if (acc.isBlank() || password.isBlank()) {
            authError = "请输入学号/工号和密码"
            return
        }
        val webView = browser
        if (webView == null || !ready) {
            authError = "登录组件正在初始化，请稍候重试"
            return
        }
        focusManager.clearFocus()
        cancelActiveAuth(clearError = true)
        authJob = scope.launch {
            try {
                driveSchoolAuthAndFetch(webView, acc, password, rememberCredential, useCampusDirect)
                authStage = null
                authError = ""
            } catch (e: CancellationException) {
                throw e
            } catch (e: HaustAuthException) {
                riskRevealed = false
                authStage = null
                if (e.failure.reason != HaustAuthFailureReason.CANCELLED) {
                    authError = e.failure.message
                }
            } catch (e: Exception) {
                riskRevealed = false
                authStage = null
                authError = e.message ?: "登录失败，请重试"
            } finally {
                authJob = null
            }
        }
    }

    fun openManualMode(targetUrl: String? = null) {
        cancelActiveAuth(clearError = true)
        mode = HaustImportMode.MANUAL
        val webView = browser ?: return
        val destination = targetUrl ?: if (sessionLoggedIn) {
            "$activeEamsOrigin/eams/courseTableForStd.action"
        } else if (useCampusDirect) {
            HAUST_DIRECT_EAMS_HOME
        } else {
            HAUST_VPN_EAMS_HOME
        }
        if (ready) {
            webView.loadUrl(destination)
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            ready = false
            cancelActiveAuth()
            browser?.stopLoading()
            browser?.removeJavascriptInterface("HaustLoginRelay")
            browser?.destroy()
            browser = null
            viewModel.loginRelay.clear()
            // This screen is the app's only WebView; do not retain school authentication cookies.
            CookieManager.getInstance().removeAllCookies(null)
            CookieManager.getInstance().flush()
            if (WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE)) {
                ProxyController.getInstance().clearProxyOverride(executor) { }
            }
        }
    }

    val showWebView = mode == HaustImportMode.MANUAL || riskRevealed

    BackHandler(
        enabled = viewModel.preview.isEmpty() && viewModel.successMessage == null &&
            (riskRevealed || authStage != null || (mode == HaustImportMode.MANUAL))
    ) {
        when {
            riskRevealed || authStage != null -> cancelActiveAuth()
            mode == HaustImportMode.MANUAL && browser?.canGoBack() == true -> browser?.goBack()
            mode == HaustImportMode.MANUAL -> mode = HaustImportMode.NATIVE
        }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            ScheduleTopAppBar(
                title = {
                    Text(
                        when {
                            riskRevealed -> "完成安全验证后自动继续"
                            mode == HaustImportMode.MANUAL -> "教务网页手动登录"
                            else -> "教务系统统一认证"
                        },
                        fontWeight = FontWeight.Bold
                    )
                },
                navigationIcon = {
                    IconButton(
                        onClick = {
                            when {
                                riskRevealed -> cancelActiveAuth()
                                mode == HaustImportMode.MANUAL -> mode = HaustImportMode.NATIVE
                                else -> onNavigateBack()
                            }
                        }
                    ) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回", modifier = Modifier.size(20.dp))
                    }
                },
                actions = {
                    if (riskRevealed) {
                        TextButton(onClick = { cancelActiveAuth() }) { Text("取消") }
                    } else if (mode == HaustImportMode.MANUAL) {
                        TextButton(onClick = { mode = HaustImportMode.NATIVE }) { Text("账号登录") }
                    }
                }
            )
        }
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            // 底层 WebView 始终保持全屏布局尺寸，确保 DOM 可见性判断、验证码绘制与滑块风控验证正常显示；
            // 静默认证阶段置为 View.INVISIBLE（参考 kexiaomiao SchoolBrowserPlugin），不拦截触摸与焦点。
            Column(modifier = Modifier.fillMaxSize()) {
                if (mode == HaustImportMode.MANUAL && !riskRevealed) {
                    ManualWebViewControls(
                        ready = ready,
                        reading = reading,
                        busy = viewModel.busy,
                        address = address,
                        message = viewModel.message,
                        onLoadUrl = { browser?.loadUrl(it) },
                        onExtract = {
                            val host = Uri.parse(browser?.url).host.orEmpty()
                            if (!host.endsWith(".haust.edu.cn")) {
                                viewModel.report("请先打开学校教务页面")
                            } else {
                                reading = true
                                browser?.evaluateJavascript(extractScript) { result ->
                                    reading = false
                                    viewModel.parse(result)
                                }
                            }
                        }
                    )
                }
                AndroidView(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    factory = { ctx ->
                        WebView(ctx).apply {
                            WebView.setWebContentsDebuggingEnabled(BuildConfig.DEBUG)
                            browser = this
                            settings.javaScriptEnabled = true
                            settings.domStorageEnabled = true
                            settings.databaseEnabled = true
                            settings.setSupportMultipleWindows(false)
                            settings.allowFileAccess = false
                            settings.allowContentAccess = false
                            settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                            settings.builtInZoomControls = true
                            settings.displayZoomControls = false
                            settings.loadWithOverviewMode = true
                            settings.useWideViewPort = true
                            CookieManager.getInstance().setAcceptCookie(true)
                            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                            addJavascriptInterface(
                                HaustLoginRelayBridge(viewModel.loginRelay) { viewModel.report(it) },
                                "HaustLoginRelay"
                            )
                            webViewClient = object : WebViewClient() {
                                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                                    if (!request.isForMainFrame) return false
                                    val allowed = HaustAuthClassifier.isAllowedHaustHttps(request.url.toString())
                                    if (!allowed && mode == HaustImportMode.MANUAL) {
                                        viewModel.report("已阻止离开学校 HTTPS 网站的跳转")
                                    }
                                    return !allowed
                                }

                                override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
                                    if (!url.isNullOrBlank()) {
                                        navTracker.currentUrl = url
                                    }
                                }

                                override fun onPageFinished(view: WebView, url: String) {
                                    navTracker.pageFinishSeq++
                                    if (url == view.url && !navTracker.currentUrl.startsWith("load-error:")) {
                                        navTracker.currentUrl = url
                                    }
                                    CookieManager.getInstance().flush()
                                    val uri = Uri.parse(url)
                                    address = uri.host.orEmpty()
                                    if (mode == HaustImportMode.MANUAL) {
                                        adaptHaustPage(view, url)
                                        if (HaustAuthClassifier.isEamsLanding(url)) {
                                            view.evaluateJavascript(HaustAuthScripts.LANDING_CLICK_JS, null)
                                        }
                                        if (address.endsWith(".haust.edu.cn")) {
                                            val js = buildString {
                                                append(HAUST_LOGIN_RELAY_JS)
                                                viewModel.loginRelay.peek()?.let { c ->
                                                    append(";window.__haustRelay.fill(")
                                                        .append(JSONObject.quote(c.username)).append(",")
                                                        .append(JSONObject.quote(c.password)).append(")")
                                                }
                                            }
                                            view.evaluateJavascript(js, null)
                                        }
                                        if (uri.host == "vpn.haust.edu.cn" && uri.path.orEmpty().startsWith("/portal")) {
                                            view.postDelayed({
                                                if (view.url?.startsWith("https://vpn.haust.edu.cn/portal") == true) {
                                                    view.loadUrl(HAUST_VPN_EAMS_HOME)
                                                }
                                            }, 500)
                                        }
                                    } else if (riskRevealed) {
                                        adaptHaustPage(view, url)
                                    }
                                }

                                override fun onReceivedError(
                                    view: WebView,
                                    request: WebResourceRequest,
                                    error: WebResourceError
                                ) {
                                    if (!request.isForMainFrame) return
                                    // ERROR_UNKNOWN (-1) 常由页面重定向中断前一个导航触发，不应判为网络故障
                                    if (error.errorCode != ERROR_UNKNOWN) {
                                        navTracker.currentUrl = "load-error:${error.errorCode}:${error.description}"
                                    }
                                    if (mode == HaustImportMode.MANUAL) {
                                        viewModel.report("页面加载失败：${error.description}")
                                    }
                                }
                            }
                            if (WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE)) {
                                val web = this
                                ProxyController.getInstance()
                                    .setProxyOverride(ProxyConfig.Builder().addDirect().build(), executor) {
                                        if (browser === web) {
                                            ready = true
                                            if (mode == HaustImportMode.MANUAL && web.url.isNullOrBlank()) {
                                                web.loadUrl(if (useCampusDirect) HAUST_DIRECT_EAMS_HOME else HAUST_VPN_EAMS_HOME)
                                            }
                                        }
                                    }
                            } else {
                                ready = true
                            }
                        }
                    },
                    update = { webView ->
                        webView.visibility = if (showWebView) View.VISIBLE else View.INVISIBLE
                        webView.isFocusable = showWebView
                        webView.isFocusableInTouchMode = showWebView
                    }
                )
            }

            // 原生登录表单层（参考 kexiaomiao NativeLogin）
            if (mode == HaustImportMode.NATIVE && !riskRevealed) {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    val formEnabled = authStage == null && !viewModel.busy
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .imePadding()
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 20.dp, vertical = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        Text(
                            text = "登录教务",
                            style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "自动完成 WebVPN 与统一身份认证双层登录并提取课表；若触发安全验证将自动弹出验证页面。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )

                        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                            SegmentedButton(
                                selected = !useCampusDirect,
                                onClick = { if (formEnabled) useCampusDirect = false },
                                enabled = formEnabled,
                                shape = SegmentedButtonDefaults.itemShape(index = 0, count = 2)
                            ) { Text("WebVPN（校内外通用）", fontSize = 12.5.sp) }
                            SegmentedButton(
                                selected = useCampusDirect,
                                onClick = { if (formEnabled) useCampusDirect = true },
                                enabled = formEnabled,
                                shape = SegmentedButtonDefaults.itemShape(index = 1, count = 2)
                            ) { Text("校内直连", fontSize = 12.5.sp) }
                        }

                        OutlinedTextField(
                            value = username,
                            onValueChange = {
                                username = it
                                if (authError.isNotBlank()) authError = ""
                            },
                            label = { Text("学号 / 工号") },
                            modifier = Modifier.fillMaxWidth(),
                            enabled = formEnabled,
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(
                                keyboardType = KeyboardType.Ascii,
                                imeAction = ImeAction.Next
                            ),
                            keyboardActions = KeyboardActions(
                                onNext = { focusManager.moveFocus(FocusDirection.Down) }
                            )
                        )

                        OutlinedTextField(
                            value = password,
                            onValueChange = {
                                password = it
                                if (authError.isNotBlank()) authError = ""
                            },
                            label = { Text("密码") },
                            modifier = Modifier.fillMaxWidth(),
                            enabled = formEnabled,
                            singleLine = true,
                            visualTransformation = if (passwordVisible) {
                                VisualTransformation.None
                            } else {
                                PasswordVisualTransformation()
                            },
                            trailingIcon = {
                                IconButton(
                                    onClick = { passwordVisible = !passwordVisible },
                                    enabled = formEnabled
                                ) {
                                    Icon(
                                        imageVector = if (passwordVisible) {
                                            Icons.Default.VisibilityOff
                                        } else {
                                            Icons.Default.Visibility
                                        },
                                        contentDescription = if (passwordVisible) "隐藏密码" else "显示密码",
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            },
                            keyboardOptions = KeyboardOptions(
                                keyboardType = KeyboardType.Password,
                                imeAction = ImeAction.Done
                            ),
                            keyboardActions = KeyboardActions(
                                onDone = {
                                    if (formEnabled && username.isNotBlank() && password.isNotBlank()) {
                                        startNativeLogin()
                                    }
                                }
                            )
                        )

                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            shape = ScheduleStyle.CardShape,
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                            )
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 14.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Lock,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(Modifier.width(10.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "记住密码",
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.Medium
                                    )
                                    Text(
                                        text = "本机 Android Keystore 加密保存，不上传服务器",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                Switch(
                                    checked = rememberCredential,
                                    onCheckedChange = { rememberCredential = it },
                                    enabled = formEnabled
                                )
                            }
                        }

                        if (hasSavedCredential) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.End
                            ) {
                                TextButton(
                                    enabled = formEnabled,
                                    onClick = {
                                        viewModel.clearSavedCredential()
                                        hasSavedCredential = false
                                        password = ""
                                    }
                                ) {
                                    Text("清除本机已保存凭据")
                                }
                            }
                        }

                        Button(
                            onClick = { startNativeLogin() },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp),
                            enabled = formEnabled && ready && username.isNotBlank() && password.isNotBlank()
                        ) {
                            Text(if (ready) "登录并获取课表" else "正在初始化…")
                        }

                        OutlinedButton(
                            onClick = { openManualMode() },
                            modifier = Modifier.fillMaxWidth(),
                            enabled = formEnabled && ready
                        ) {
                            Text(
                                if (sessionLoggedIn) {
                                    "在教务网页中手动查看 / 切换学期"
                                } else {
                                    "在统一身份认证页手动登录"
                                }
                            )
                        }

                        if (authError.isNotBlank()) {
                            Card(
                                modifier = Modifier.fillMaxWidth(),
                                shape = ScheduleStyle.CardShape,
                                colors = CardDefaults.cardColors(
                                    containerColor = MaterialTheme.colorScheme.errorContainer
                                )
                            ) {
                                Column(
                                    modifier = Modifier.padding(14.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Text(
                                        text = authError,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onErrorContainer
                                    )
                                    TextButton(
                                        onClick = { openManualMode() },
                                        modifier = Modifier.align(Alignment.End)
                                    ) {
                                        Text("改用网页手动登录")
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // 静默登录进度遮罩（参考 kexiaomiao AuthMorphOverlay）
            if (authStage != null && !riskRevealed && captchaPrompt == null) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.45f))
                        .clickable(enabled = false) {},
                    contentAlignment = Alignment.Center
                ) {
                    Card(
                        shape = RoundedCornerShape(24.dp),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surface
                        ),
                        modifier = Modifier
                            .padding(horizontal = 32.dp)
                            .fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 24.dp, vertical = 28.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(16.dp)
                        ) {
                            CircularProgressIndicator()
                            Text(
                                text = authStage.orEmpty(),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Medium
                            )
                            TextButton(onClick = { cancelActiveAuth() }) {
                                Text("取消登录")
                            }
                        }
                    }
                }
            }
        }
    }

    // 图片验证码弹窗（参考 kexiaomiao CaptchaCard）
    captchaPrompt?.let { prompt ->
        var codeInput by remember(prompt.dataUrl) { mutableStateOf("") }
        val bitmap = remember(prompt.dataUrl) { decodeDataUrlBitmap(prompt.dataUrl) }
        AlertDialog(
            onDismissRequest = { prompt.deferred.complete(CaptchaResponse.Cancel) },
            title = { Text("图片验证码") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(
                        text = prompt.message,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (bitmap != null) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Image(
                                bitmap = bitmap.asImageBitmap(),
                                contentDescription = "登录验证码，点击刷新",
                                contentScale = ContentScale.Fit,
                                modifier = Modifier
                                    .weight(1f)
                                    .height(52.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable { prompt.deferred.complete(CaptchaResponse.Refresh) }
                            )
                            IconButton(onClick = { prompt.deferred.complete(CaptchaResponse.Refresh) }) {
                                Icon(Icons.Default.Refresh, contentDescription = "刷新验证码")
                            }
                        }
                    }
                    OutlinedTextField(
                        value = codeInput,
                        onValueChange = { codeInput = it },
                        label = { Text("验证码") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(
                            onDone = {
                                if (codeInput.isNotBlank()) {
                                    prompt.deferred.complete(CaptchaResponse.Submit(codeInput.trim()))
                                }
                            }
                        )
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = codeInput.isNotBlank(),
                    onClick = { prompt.deferred.complete(CaptchaResponse.Submit(codeInput.trim())) }
                ) { Text("确认") }
            },
            dismissButton = {
                TextButton(onClick = { prompt.deferred.complete(CaptchaResponse.Cancel) }) {
                    Text("取消")
                }
            }
        )
    }

    // 导入成功:弹「导入成功」,确定后返回主页
    viewModel.successMessage?.let { msg ->
        AlertDialog(
            onDismissRequest = { viewModel.dismissSuccess(); onNavigateBack() },
            title = { Text("导入成功") },
            text = { Text(msg) },
            confirmButton = {
                TextButton(onClick = { viewModel.dismissSuccess(); onNavigateBack() }) { Text("确定") }
            }
        )
    }

    viewModel.review?.takeIf { viewModel.preview.isNotEmpty() }?.let { review ->
        ImportReviewDialog(viewModel.preview, review, viewModel.busy, viewModel::clearPreview, viewModel::confirm)
    }
}

@Composable
private fun ManualWebViewControls(
    ready: Boolean,
    reading: Boolean,
    busy: Boolean,
    address: String,
    message: String,
    onLoadUrl: (String) -> Unit,
    onExtract: () -> Unit
) {
    val controlsEnabled = ready && !reading && !busy
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            "登录后会自动进入 VPN 教务。再点“我的课表”直达，选择全部教学周后读取。第一次登录输入的账号密码仅在本次导入的内存中临时保留，自动填充第二个登录页，关闭页面即清除。",
            modifier = Modifier.padding(horizontal = 12.dp),
            style = MaterialTheme.typography.bodySmall
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
            TextButton(modifier = Modifier.weight(1f), enabled = controlsEnabled, onClick = { onLoadUrl(HAUST_VPN_LOGIN) }) {
                Text("登录 VPN")
            }
            TextButton(modifier = Modifier.weight(1f), enabled = controlsEnabled, onClick = { onLoadUrl(HAUST_VPN_EAMS_HOME) }) {
                Text("VPN 教务")
            }
            TextButton(modifier = Modifier.weight(1f), enabled = controlsEnabled, onClick = { onLoadUrl(HAUST_VPN_COURSE_URL) }) {
                Text("我的课表")
            }
        }
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            TextButton(modifier = Modifier.weight(1f), enabled = controlsEnabled, onClick = { onLoadUrl(HAUST_DIRECT_EAMS_HOME) }) {
                Text("校内直连")
            }
            Button(
                modifier = Modifier.weight(1f),
                enabled = ready && !busy && !reading,
                onClick = onExtract
            ) {
                Text(if (reading || busy) "处理中" else "读取课表")
            }
        }
        if (address.isNotBlank()) {
            Text(address, Modifier.padding(horizontal = 12.dp), maxLines = 1, style = MaterialTheme.typography.labelSmall)
        }
        if (message.isNotBlank()) {
            Text(message, Modifier.padding(12.dp), style = MaterialTheme.typography.bodySmall)
        }
    }
}
