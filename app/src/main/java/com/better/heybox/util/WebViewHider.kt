package com.better.heybox.util

import android.view.View
import android.webkit.WebView

object WebViewHider {

    private const val MARK = "data-bhx-hide"


    private val TITLES = arrayOf(
        "相关搜索", "大家都在搜", "都在搜", "相似搜索", "相关推荐",
        "相关内容", "相关话题", "相关视频", "相关活动", "相关动态",
        "猜你喜欢", "大家都在看", "推荐阅读", "你可能还喜欢"
    )

    @JvmStatic
    fun hide(web: View?, rules: BooleanArray?, done: Runnable?): Boolean {
        if (web !is WebView || rules == null || rules.size < 8) {
            if (web is WebView) {
                ScreenshotLog.i("截图诊断 网页隐藏跳过 规则=" + (rules?.size ?: -1))
            }
            done?.run()
            return false
        }
        val script = buildScript(rules[0], rules[5], rules[6], rules[7], rules[3])
        if (script == null) {
            ScreenshotLog.i("截图诊断 网页隐藏跳过 未开启任何规则")
            done?.run()
            return false
        }
        evaluate(web, script, done)
        return true
    }

    @JvmStatic
    fun restore(web: View?) {
        if (web !is WebView) {
            return
        }
        evaluate(
            web,
            "(function(){var m=document.querySelectorAll('[$MARK]');"
                    + "for(var i=0;i<m.length;i++){var e=m[i];e.removeAttribute('$MARK');"
                    + "e.style.removeProperty('display');}})();",
            null
        )
    }

    private fun evaluate(web: WebView, script: String, done: Runnable?) {
        var jsEnabled = true
        try {
            jsEnabled = web.settings.javaScriptEnabled
        } catch (ignored: Throwable) {
        }
        ScreenshotLog.i("截图诊断 网页 JS 原状态=" + jsEnabled + " 地址=" + urlOf(web))
        if (!jsEnabled) {
            try {
                web.settings.javaScriptEnabled = true
            } catch (ignored: Throwable) {
            }
        }
        val restoreJs = !jsEnabled
        try {
            web.evaluateJavascript(script) { value ->
                ScreenshotLog.i("截图诊断 网页隐藏结果=" + value)
                if (restoreJs) {
                    try {
                        web.settings.javaScriptEnabled = false
                    } catch (ignored: Throwable) {
                    }
                }
                done?.run()
            }
        } catch (throwable: Throwable) {
            ScreenshotLog.i("截图诊断 网页隐藏失败=" + throwable)
            if (restoreJs) {
                try {
                    web.settings.javaScriptEnabled = false
                } catch (ignored: Throwable) {
                }
            }
            done?.run()
        }
    }

    private fun urlOf(web: WebView): String {
        return try {
            val url = web.url
            if (url == null) "" else url
        } catch (throwable: Throwable) {
            ""
        }
    }

    private fun buildScript(
        tags: Boolean, follow: Boolean, likeCount: Boolean,
        imageCount: Boolean, irrelevant: Boolean
    ): String? {
        if (!tags && !follow && !likeCount && !imageCount && !irrelevant) {
            return null
        }
        val sb = StringBuilder()
        sb.append("(function(){try{")
        sb.append("var M='").append(MARK).append("';")
        sb.append("var KW=[")
        for (index in TITLES.indices) {
            if (index > 0) {
                sb.append(",")
            }
            sb.append(js(TITLES[index]))
        }
        sb.append("];")
        sb.append("function T(e){return (e.textContent||'').replace(/\\s+/g,'');}")
        sb.append("function O(e){var s='',k=e.childNodes,i;for(i=0;i<k.length;i++){")
            .append("if(k[i].nodeType===3)s+=k[i].nodeValue;}return s.replace(/\\s+/g,'');}")
        sb.append("function N(s){return (s||'').replace(/[\\s:：·。>》|｜]+$/g,'');}")
        sb.append("function H(s){if(!s)return false;for(var i=0;i<KW.length;i++){")
            .append("if(s.indexOf(KW[i])===0)return true;")
            .append("if(s.length>=4&&KW[i].indexOf(s)===0)return true;}return false;}")
        sb.append("function S(e){var r=e.getBoundingClientRect();")
            .append("return r.width>0&&r.height>0&&r.width<=460&&r.height<=220;}")
        sb.append("function near(e){var p=e.parentElement;return !!(p&&p.querySelector('svg,img,i'));}")
        sb.append("function VH(){return window.innerHeight||document.documentElement.clientHeight||800;}")
        sb.append("var n=0;")
        sb.append("function mark(e){if(e&&!e.getAttribute(M)){e.setAttribute(M,'1');")
            .append("e.style.setProperty('display','none','important');n++;}}")
        sb.append("function box(e,sel){var c=null;try{c=e.closest(sel);}catch(x){}mark(c||e);}")
        sb.append("function card(e){var best=e,p=e.parentElement,d=0;")
            .append("while(p&&d<6){var tg=(p.tagName||'').toLowerCase();")
            .append("if(tg==='body'||tg==='html')break;")
            .append("var r=null;try{r=p.getBoundingClientRect();}catch(x){}")
            .append("if(!r||r.height>VH()*0.5)break;")
            .append("if(p.children.length>=2)best=p;p=p.parentElement;d++;}return best;}")
        sb.append("function cls(e){return ((e.className&&e.className.toString)?e.className.toString():'')+' '+(e.id||'');}")
        if (tags) {
            sb.append("function tagRow(e){var k=e.children;if(!k||k.length<2)return false;")
                .append("var c=k[0].className||'';for(var j=0;j<k.length;j++){var ch=k[j];")
                .append("if((ch.className||'')!==c)return false;")
                .append("if(!ch.querySelector('img,svg,i'))return false;")
                .append("var s=T(ch);if(!s||s.length>12)return false;}return true;}")
        }
        sb.append("var all=document.querySelectorAll('*'),i,e,t;")
        sb.append("for(i=0;i<all.length;i++){e=all[i];")
        sb.append("if(e.getAttribute(M))continue;")
        sb.append("t=T(e);if(!t||t.length>80)continue;")
        if (tags) {
            sb.append("if(t.charAt(0)==='#'&&t.length<=12&&S(e)){mark(e);continue;}")
            sb.append("if(tagRow(e)){mark(e);continue;}")
        }
        if (follow) {
            sb.append("var f=t.replace(/[+\\uFF0B]/g,'');")
            sb.append("if(f===").append(js("关注")).append("||f===").append(js("已关注"))
                .append("||f===").append(js("关注中")).append("){")
                .append("if(S(e)){mark(e);}else{box(e,'a,span,div');}continue;}")
            sb.append("if(/follow/i.test(cls(e))&&S(e)){mark(e);continue;}")
        }
        if (imageCount) {
            sb.append("if(/^(").append(re("共")).append("\\d+").append(re("张"))
                .append("|\\d+\\/\\d+)$/.test(t)&&S(e)){mark(e);continue;}")
        }
        if (likeCount) {
            sb.append("if(/^\\d+(\\.\\d+)?[").append(re("万亿"))
                .append("kKwW]?$/.test(t)&&S(e)&&near(e)){mark(e);continue;}")
        }
        if (irrelevant) {
            sb.append("var own=N(O(e));")
            sb.append("if(own&&own.length>=2&&own.length<=16&&H(own)){mark(card(e));continue;}")
            sb.append("if(t.length<=40&&H(N(t))){box(e,'div,section,ul');continue;}")
            sb.append("if(/(relevant|related)[-_]?(search|query)|(search|query)[-_]?(relevant|related)/i")
                .append(".test(cls(e))){var rr=e.getBoundingClientRect();")
                .append("if(rr.height>0&&rr.height<=VH()*0.45){mark(e);continue;}}")
            sb.append("if(/^").append(re("合集")).append("/.test(t)&&t.length<=16&&S(e)){")
                .append("mark(e);continue;}")
        }
        sb.append("}")

        sb.append("var miss=[],all2=document.querySelectorAll('*'),j;")
        sb.append("for(i=0;i<all2.length&&miss.length<8;i++){e=all2[i];var o=N(O(e));")
        sb.append("if(!o||o.length>24)continue;var hit=false;")
        sb.append("for(j=0;j<KW.length;j++){if(o.indexOf(KW[j])>=0){hit=true;break;}}")
        sb.append("if(!hit)continue;var r2=null;try{r2=e.getBoundingClientRect();}catch(x){}")
        sb.append("if(!r2||r2.height<=0)continue;")
        sb.append("miss.push((e.tagName||'?')+'.'+cls(e).replace(/\\s+/g,'~')+'='+o);}")
        sb.append("return n+'|'+miss.join(' || ');")
        sb.append("}catch(err){return 'ERR:'+err;}})();")
        return sb.toString()
    }

    private fun js(text: String): String = "'" + escape(text) + "'"

    private fun re(text: String): String = escape(text)

    private fun escape(text: String): String {
        val builder = StringBuilder()
        for (element in text) {
            val c = element
            if (c.code < 0x80) {
                builder.append(c)
            } else {
                builder.append("\\u").append(String.format("%04x", c.code))
            }
        }
        return builder.toString()
    }
}
