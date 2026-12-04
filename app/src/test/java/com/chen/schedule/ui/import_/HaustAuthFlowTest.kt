package com.chen.schedule.ui.import_

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HaustAuthFlowTest {
    @Test
    fun `classifyAuthError recognizes credentials locked captcha rate limit timeout and network`() {
        assertEquals(
            HaustAuthFailureReason.CREDENTIALS,
            HaustAuthClassifier.classifyAuthError("用户名或密码错误，请重新输入")?.reason
        )
        assertEquals(
            HaustAuthFailureReason.LOCKED,
            HaustAuthClassifier.classifyAuthError("您的账号已被锁定，请15分钟后再试")?.reason
        )
        assertEquals(
            HaustAuthFailureReason.CAPTCHA,
            HaustAuthClassifier.classifyAuthError("图形验证码输入错误")?.reason
        )
        assertEquals(
            HaustAuthFailureReason.RATE_LIMIT,
            HaustAuthClassifier.classifyAuthError("操作过于频繁，请稍后再试")?.reason
        )
        assertEquals(
            HaustAuthFailureReason.TIMEOUT,
            HaustAuthClassifier.classifyAuthError("认证已过期，请刷新页面")?.reason
        )
        assertEquals(
            HaustAuthFailureReason.NETWORK,
            HaustAuthClassifier.classifyAuthError("网络连接失败")?.reason
        )
        assertNull(HaustAuthClassifier.classifyAuthError("欢迎使用河南科技大学统一身份认证"))
    }

    @Test
    fun `classifyAuthRisk distinguishes none image and complex verification`() {
        assertEquals(
            HaustAuthRisk.NONE,
            HaustAuthClassifier.classifyAuthRisk(HaustAuthPage("登录", "", false, false, false, null))
        )
        assertEquals(
            HaustAuthRisk.IMAGE,
            HaustAuthClassifier.classifyAuthRisk(
                HaustAuthPage("登录", "", false, true, true, "data:image/png;base64,AAA")
            )
        )
        assertEquals(
            HaustAuthRisk.COMPLEX,
            HaustAuthClassifier.classifyAuthRisk(HaustAuthPage("登录", "", true, false, false, null))
        )
        assertEquals(
            HaustAuthRisk.COMPLEX,
            HaustAuthClassifier.classifyAuthRisk(HaustAuthPage("请拖动滑块完成验证", "", false, false, false, null))
        )
        assertEquals(
            HaustAuthRisk.COMPLEX,
            HaustAuthClassifier.classifyAuthRisk(HaustAuthPage("登录", "", false, true, false, null))
        )
    }

    @Test
    fun `url classifiers match both WebVPN and direct HAUST hosts`() {
        assertTrue(HaustAuthClassifier.isCasPage("https://cas.haust.edu.cn/cas/login?service=abc"))
        assertTrue(HaustAuthClassifier.isCasPage("https://cas-haust-edu-cn-s.haust.edu.cn/cas/login"))
        assertFalse(HaustAuthClassifier.isCasPage("https://jwgl-haust-edu-cn-s.haust.edu.cn/eams/homeExt.action"))

        assertTrue(HaustAuthClassifier.isEams("https://jwgl-haust-edu-cn-s.haust.edu.cn/eams/homeExt.action"))
        assertTrue(HaustAuthClassifier.isEams("https://jwgl.haust.edu.cn/eams/courseTableForStd.action"))
        assertFalse(HaustAuthClassifier.isEams("https://jwgl-haust-edu-cn-s.haust.edu.cn/eams/loginExt.action"))

        assertTrue(HaustAuthClassifier.isEamsLanding("https://jwgl-haust-edu-cn-s.haust.edu.cn/eams/loginExt.action"))
        assertTrue(HaustAuthClassifier.isEamsLanding("https://jwgl-haust-edu-cn-s.haust.edu.cn/eams/loginExt.action;jsessionid=TEST.node1"))
        assertFalse(HaustAuthClassifier.isEamsLanding("https://jwgl-haust-edu-cn-s.haust.edu.cn/eams/homeExt.action"))

        assertEquals(
            "https://cas.haust.edu.cn/cas/login",
            HaustAuthClassifier.casPageKey("https://cas.haust.edu.cn/cas/login?service=https%3A%2F%2Fvpn.haust.edu.cn")
        )
        assertEquals(
            "https://cas-haust-edu-cn-s.haust.edu.cn/cas/login",
            HaustAuthClassifier.casPageKey("https://cas-haust-edu-cn-s.haust.edu.cn/cas/login?service=foo")
        )
        assertTrue(HaustAuthClassifier.isAllowedHaustHttps("https://jwgl-haust-edu-cn-s.haust.edu.cn/eams/homeExt.action"))
        assertFalse(HaustAuthClassifier.isAllowedHaustHttps("http://jwgl.haust.edu.cn/eams/homeExt.action"))
        assertFalse(HaustAuthClassifier.isAllowedHaustHttps("https://evil.example.com/cas/login"))
    }

    @Test
    fun `buildCourseTableUrl and json parsers handle WebView double-encoded strings`() {
        val url = HaustAuthClassifier.buildCourseTableUrl(
            HAUST_VPN_EAMS_ORIGIN,
            HaustPageInfo(ids = "123456", semester = "461")
        )
        assertEquals(
            "https://jwgl-haust-edu-cn-s.haust.edu.cn/eams/courseTableForStd!courseTable.action?ignoreHead=1&semester.id=461&setting.kind=std&startWeek=&ids=123456",
            url
        )

        assertEquals("submitted", HaustAuthClassifier.unquoteJsResult("\"submitted\""))
        assertNull(HaustAuthClassifier.unquoteJsResult("null"))

        val page = HaustAuthClassifier.parseAuthPage(
            "\"{\\\"text\\\":\\\"登录\\\",\\\"error\\\":\\\"密码错误\\\",\\\"complex\\\":false,\\\"captcha\\\":true,\\\"image\\\":true,\\\"dataUrl\\\":\\\"data:image/png;base64,abc\\\"}\""
        )
        assertNotNull(page)
        assertEquals("密码错误", page!!.error)
        assertTrue(page.captcha)
        assertEquals("data:image/png;base64,abc", page.dataUrl)

        assertTrue(HaustAuthClassifier.parseLoggedInCheck("\"{\\\"ok\\\":true,\\\"url\\\":\\\"https://jwgl.haust.edu.cn/eams/homeExt.action\\\",\\\"len\\\":120}\""))
        assertFalse(HaustAuthClassifier.parseLoggedInCheck("\"{\\\"ok\\\":false}\""))

        val info = HaustAuthClassifier.parsePageInfo("\"{\\\"ids\\\":\\\"98765\\\",\\\"semester\\\":\\\"462\\\"}\"")
        assertEquals("98765", info.ids)
        assertEquals("462", info.semester)
    }

    @Test
    fun `authPageScript quotes command and fields safely`() {
        val script = HaustAuthScripts.authPageScript(
            command = "password",
            account = "20230001",
            password = "p\"a\\ss'1",
            code = "ABCD"
        )
        assertTrue(script.contains("\"password\""))
        assertTrue(script.contains("20230001"))
        assertTrue(script.contains("ABCD"))
        assertTrue(script.contains("location.protocol !== 'https:'"))
    }
}
