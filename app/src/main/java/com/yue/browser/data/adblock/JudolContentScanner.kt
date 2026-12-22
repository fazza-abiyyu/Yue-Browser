package com.yue.browser.data.adblock

import android.content.Context
import com.yue.browser.domain.model.BrowserSettings
import org.json.JSONObject
import java.util.Locale

/** Bounded feature set extracted from a rendered page (see [JudolContentScanner.EXTRACTION_SCRIPT]). */
data class JudolPageFeatures(
    val title: String = "",
    val headings: List<String> = emptyList(),
    val sampleText: String = "",
    val textLength: Int = 0,
    val articleTextLength: Int = 0,
    val anchorTexts: List<String> = emptyList(),
    val buttonTexts: List<String> = emptyList(),
    val linkHosts: List<String> = emptyList(),
    val newsSchema: Boolean = false,
    val ogArticle: Boolean = false,
    val articleTag: Boolean = false,
    val bylineOrDate: Boolean = false,
    val hasPasswordInput: Boolean = false,
    val inputHints: List<String> = emptyList(),
    val frameSrcs: List<String> = emptyList(),
)

data class JudolVerdict(
    val shouldPrompt: Boolean,
    val judolScore: Int,
    val editorialScore: Int,
    val signals: List<String>,
)

/**
 * One pending judol prompt, emitted by the WebView session and rendered as a
 * themed Compose modal by the UI layer. The action lambdas are owned by the
 * WebView client (they capture the WebView/settings) and are invoked from the
 * UI thread when the user chooses.
 */
data class JudolPromptRequest(
    val tabId: String,
    val url: String,
    val host: String,
    val verdict: JudolVerdict,
    val showReportNote: Boolean,
    val onBlock: () -> Unit,
    val onAllow: () -> Unit,
    val onDismiss: () -> Unit,
)

/**
 * Second-layer judol detection: classify the *content* of a rendered page.
 *
 * This complements hostname detection (BlockingService.isJudolHost), which
 * misses random mirror domains. The classifier mirrors the server-side
 * verification logic in Yue-AdBlock (transactional signals vs editorial
 * signals) so a news article *about* gambling does not prompt, while a
 * gambling landing page on an innocuous domain does.
 */
object JudolContentScanner {

    /** Trusted/news hosts that are never scan-prompted (suffix match). */
    private val safeDomainSuffixes = setOf(
        "detik.com", "kompas.com", "tempo.co", "cnnindonesia.com", "tribunnews.com",
        "liputan6.com", "antaranews.com", "cnbcindonesia.com", "bisnis.com",
        "medcom.id", "jawapos.com", "sindonews.com", "viva.co.id", "merdeka.com",
        "suara.com", "kumparan.com", "bbc.com", "bbc.co.uk", "github.com",
        "wikipedia.org", "youtube.com", "google.com", "google.co.id",
    )

    private val transactionalGroups: List<Pair<String, List<Regex>>> = listOf(
        "CTA_DEPOSIT" to listOf(
            Regex("""\bdeposit\b"""),
            Regex("""\bmin(?:imum)?\s*depo\b"""),
            Regex("""deposit\s*(pulsa|qris|dana|ovo|gopay|bank)"""),
            Regex("""充值|存款|入金"""),
            Regex("""ฝากเงิน|ငွေသွင်း|nạp\s*tiền"""),
        ),
        "CTA_WITHDRAW" to listOf(
            Regex("""\bwithdraw\b"""),
            Regex("""\bwd\s*(cair|cepat|tanpa\s*ribet)\b"""),
            Regex("""提款|取款|出金"""),
            Regex("""ถอนเงิน|ငွေထုတ်|pengeluaran|rút\s*tiền"""),
        ),
        "RTP_LIVE" to listOf(
            Regex("""rtp\s*(live|slot|pola)"""),
            Regex("""pola\s*(gacor|slot)"""),
        ),
        "LINK_ALTERNATIF" to listOf(
            Regex("""link\s*alternatif"""),
            Regex("""link\s*daftar"""),
            Regex("""备用网址|永久网址"""),
            Regex("""เว็บตรง|ทางเข้า|link\s*vào"""),
        ),
        "BONUS_PROMO" to listOf(
            Regex("""bonus\s*(new\s*member|member\s*baru|100%)"""),
            Regex("""garansi\s*kekalahan"""),
            Regex("""红利|返水|免费试玩"""),
            Regex("""โบนัส|โปรโมชั่น|ဘောနပ်စ်|khuyến\s*mãi|thưởng|bonus\s*alu-aluan|cashback"""),
        ),
        "CTA_DAFTAR" to listOf(
            Regex("""daftar\s*sekarang"""),
            Regex("""\bdaftar\b[^\n]{0,60}\b(slot|judi|togel|casino)\b"""),
            Regex("""注册"""),
            Regex("""สมัครสมาชิก|စာရင်းသွင်း|အကောင့်ဖွင့်|đăng\s*ký|sign\s*up|daftar\s*masuk"""),
        ),
    )

    fun isSafeHost(host: String): Boolean {
        val h = host.lowercase(Locale.US)
        if (h.contains("google.") || h.contains("youtube.") || h.contains("bing.") ||
            h.contains("duckduckgo.") || h.contains("yahoo.")
        ) {
            return true
        }
        return safeDomainSuffixes.any { h == it || h.endsWith(".$it") }
    }

    fun parseFeatures(result: String?): JudolPageFeatures? {
        val text = result?.trim() ?: return null
        if (text.isBlank() || text == "null") return null
        return try {
            val obj = JSONObject(text)
            if (obj.has("error")) return null
            fun strings(key: String): List<String> {
                val arr = obj.optJSONArray(key) ?: return emptyList()
                return List(arr.length()) { arr.optString(it) }.filter { it.isNotBlank() }
            }
            JudolPageFeatures(
                title = obj.optString("title"),
                headings = strings("headings"),
                sampleText = obj.optString("sampleText"),
                textLength = obj.optInt("textLength", 0),
                articleTextLength = obj.optInt("articleTextLength", 0),
                anchorTexts = strings("anchorTexts"),
                buttonTexts = strings("buttonTexts"),
                linkHosts = strings("linkHosts"),
                newsSchema = obj.optBoolean("newsSchema", false),
                ogArticle = obj.optBoolean("ogArticle", false),
                articleTag = obj.optBoolean("articleTag", false),
                bylineOrDate = obj.optBoolean("bylineOrDate", false),
                hasPasswordInput = obj.optBoolean("hasPasswordInput", false),
                inputHints = strings("inputHints"),
                frameSrcs = strings("frameSrcs"),
            )
        } catch (_: Exception) {
            null
        }
    }

    fun evaluate(
        context: Context,
        settings: BrowserSettings,
        currentHost: String,
        features: JudolPageFeatures,
    ): JudolVerdict {
        val cleanCurrentHost = normalizeHost(currentHost)
        val anchorsAndButtons = (features.anchorTexts + features.buttonTexts).joinToString(" ")
        val allText = listOf(
            features.title,
            features.headings.joinToString(" "),
            features.sampleText,
            anchorsAndButtons,
            features.inputHints.joinToString(" "),
        ).joinToString("\n").lowercase(Locale.US)

        val strictKeywords = RuleFiles.lines(context, "gambling_strict.txt", "filters/gambling_strict.txt")
        val moderateKeywords = RuleFiles.lines(context, "gambling_moderate.txt", "filters/gambling_moderate.txt")
        val strictHits = strictKeywords.count { it.isNotBlank() && allText.contains(it.lowercase(Locale.US)) }
        val moderateHits = moderateKeywords.count { it.isNotBlank() && allText.contains(it.lowercase(Locale.US)) }

        val signals = mutableListOf<String>()
        var transactional = 0
        for ((signal, patterns) in transactionalGroups) {
            if (patterns.any { it.containsMatchIn(allText) }) {
                signals += signal
                transactional += 1
            }
        }
        if (Regex("""\bmin(?:imum)?\s*(depo|deposit)\b""").containsMatchIn(allText)) {
            signals += "MIN_DEPO"
        }
        if (Regex("""\b(login|masuk)\s*(member|anggota)\b""").containsMatchIn(allText) ||
            Regex("""登录|注册账号""").containsMatchIn(allText) ||
            Regex("""เข้าสู่ระบบ|လော့ဂ်အင်|log\s*masuk|đăng\s*nhập|log\s*in""").containsMatchIn(allText)
        ) {
            signals += "LOGIN_MEMBER"
        }
        if (Regex("""\b(telegram|whatsapp|livechat|live\s*chat)\b""").containsMatchIn(allText) ||
            Regex("""客服""").containsMatchIn(allText) ||
            Regex("""บริการลูกค้า|แอดมิน|ဖောက်သည်ဝန်ဆောင်မှု|chăm\s*sóc\s*khách\s*hàng|hỗ\s*trợ\s*trực\s*tuyến""").containsMatchIn(allText)
        ) {
            signals += "FLOATING_CS"
        }
        if (Regex("""\b(pragmatic\s*play|pg\s*soft|habanero|spade\s*gaming|joker\s*gaming)\b""").containsMatchIn(allText)) {
            signals += "PROVIDER_PROMO"
        }
        if ("CTA_DEPOSIT" in signals || "CTA_WITHDRAW" in signals) {
            signals += "TRANSACTIONAL_PHRASES"
        }

        // Cloaked spin-wheel prelander: a brand-domain page (e.g. "TOKYO88")
        // with no gambling keywords at all, just "Roda Keberuntungan / Spin /
        // CLAIM / Hadiah / x5000" and a hidden redirect link. Brand token from
        // the title must also appear in the host (tokyo88 → landrtokyo88.com)
        // so legitimate promo wheels on unrelated sites do not trip this.
        // Patterns cover all Yue target languages (ID/MS/EN/ZH/TH/VI/MY).
        val wheelPhrase = Regex(
            """roda\s+(keberuntungan|tuah|nasib)|\bputar\s+(roda|spin)|\bspin\s+(sekarang|gratis|wheel|to\s+win|untuk\s+menang)""" +
                """|\blucky\s+(spin|wheel)\b|\bprize\s+wheel\b|\bspin\s+the\s+wheel\b|\bwheel\s+of\s+fortune\b|\bfortune\s+wheel\b""" +
                """|幸[运運](?:转|轉)?(?:盘|盤)|(?:转|轉)(?:盘|盤)|抽[奖獎](?:转|轉)?(?:盘|盤)?""" +
                """|วงล้อ(?:นำโชค|โชคดี|เสี่ยงโชค|มหาโชค)?|หมุน(?:วงล้อ|ฟรี|เลย)""" +
                """|vòng\s*quay(?:\s*may\s*mắn|\s*thưởng)?|quay\s*(?:ngay|thưởng|miễn\s*phí|số\s*may\s*mắn)""" +
                """|ကံကြမ္မာဘီး|ဘီးလှည့်|ကံစမ်းဘီး""",
        ).containsMatchIn(allText)
        val wheelRewardCta = Regex(
            """\b(claim|klaim|reward|prize|bonus|hadiah|gratis|menang|menangkan|percuma|jackpot|free)\b|\bx\d{3,}\b""" +
                """|领[取奖獎]|領[取獎]|奖励|獎勵|奖金|獎金|红包|紅包|免费|免費|中奖|中獎|[赢贏]|大奖|大獎|彩金""" +
                """|รับ(?:รางวัล|เครดิต|โบนัส|ฟรี)|รางวัล|โบนัส|ฟรี|ชนะ|แจ็คพอต""" +
                """|nhận(?:\s*thưởng)?|phần\s*thưởng|tiền\s*thưởng|miễn\s*phí|trúng(?:\s*thưởng)?|thắng""" +
                """|ဆုလာဘ်|ဆုကြေး|ဆွတ်ခူး|ဘောနပ်စ်|အခမဲ့|အောင်မြင်|ရယူ""",
        ).containsMatchIn(allText)
        val titleBrand = Regex("""\b[a-z]{3,}\d{2,}\b""")
            .find(features.title.lowercase(Locale.US))?.value
        val brandInHost = titleBrand != null && cleanCurrentHost.contains(titleBrand)
        if (wheelPhrase && wheelRewardCta && brandInHost) {
            signals += "SPIN_WHEEL_GATE"
        }

        val headingText = (features.title + " " + features.headings.joinToString(" ")).lowercase(Locale.US)
        val headingModerateHits = moderateKeywords.count { it.isNotBlank() && headingText.contains(it.lowercase(Locale.US)) }
        val keywordStuffing = headingModerateHits >= 2 || strictHits > 0 && headingText.isNotBlank() &&
            strictKeywords.any { it.isNotBlank() && headingText.contains(it.lowercase(Locale.US)) }
        if (keywordStuffing) signals += "KEYWORD_STUFFING"

        val outboundJudolLinks = features.linkHosts
            .map { normalizeHost(it) }
            .filter { it.isNotBlank() && it != cleanCurrentHost }
            .distinct()
            .count { linkHost ->
                AdBlockEngine.isJudolHost(context, linkHost) ||
                    AdBlockEngine.isHostBlocked(context, linkHost, settings)
            }
        if (outboundJudolLinks > 0) signals += "OUTBOUND_JUDOL_LINKS"

        val editorialStrong =
            (features.newsSchema || features.ogArticle || features.articleTag) &&
                features.articleTextLength >= 2500 ||
                (features.textLength >= 8000 && features.bylineOrDate)

        // Direct member-gate pages (e.g. Chinese register forms that skip a
        // landing page entirely): a password form + register/login CTA plus
        // regional gambling context. The form alone is common on legit sites,
        // so require at least two context signals and a gambling-context term.
        val gamblingContextPresent = Regex(
            """老虎机|赌场|娱乐城|百家乐|轮盘|投注|下注|竞猜|电子游艺|捕鱼|游戏币""" +
                """|สล็อต|คาสิโน|พนัน|เดิมพัน|แทงบอล|เว็บตรง""" +
                """|လောင်းကစား|စလော့|ကာစီနို""" +
                """|pertaruhan|perjudian|kasino""" +
                """|sòng\s*bạc|máy\s*đánh\s*bạc|cược|cá\s*độ|nhà\s*cái|hũ\s*vàng""" +
                """|casino|betting|sportsbook|jackpot|roulette|baccarat|poker|gambling""",
        ).containsMatchIn(allText)
        var gamblingContextSignals = 0
        if (gamblingContextPresent) gamblingContextSignals++
        val regionalTargeting =
            (allText.contains("idr") && allText.contains("+62")) ||
                allText.contains("+66") || allText.contains("บาท") ||
                allText.contains("+95") || allText.contains("ကျပ်") ||
                allText.contains("+60") || Regex("""\brm\s*\d""").containsMatchIn(allText) ||
                allText.contains("+84") || allText.contains("vnđ") || allText.contains("₫")
        if (regionalTargeting) gamblingContextSignals++
        if (Regex("""18\s*岁|18\+|over\s*18|年满\s*18|อายุ\s*18|18\s*tuổi|trên\s*18|အသက်\s*၁၈""").containsMatchIn(allText)) {
            gamblingContextSignals++
        }
        if (Regex("""客服|customer\s*service|live\s*chat|telegram|whatsapp|บริการลูกค้า|แอดมิน|ဖောက်သည်ဝန်ဆောင်မှု|chăm\s*sóc\s*khách\s*hàng""").containsMatchIn(allText)) {
            gamblingContextSignals++
        }
        if (Regex("""免费试玩|free\s*trial|free\s*play|ทดลองเล่นฟรี|အခမဲ့စမ်းသပ်|percubaan\s*percuma|chơi\s*thử\s*miễn\s*phí|dùng\s*thử\s*miễn\s*phí""").containsMatchIn(allText)) {
            gamblingContextSignals++
        }

        val memberCtaText = anchorsAndButtons + " " + features.inputHints.joinToString(" ")
        // innerText often letterspaces CJK button labels ("注 册"); squash
        // spaces before matching so 注册/登录 still match. Fall back to the
        // full page text, which carries the same labels as raw text nodes.
        val memberCtaRegex = Regex(
            """注册|登录|daftar|sign\s*up|log\s*in|\blogin\b|สมัคร|เข้าสู่ระบบ|စာရင်းသွင်း|အကောင့်ဖွင့်|လော့ဂ်အင်|đăng\s*ký|đăng\s*nhập|daftar\s*masuk|log\s*masuk""",
        )
        val hasMemberCta = memberCtaRegex.containsMatchIn(memberCtaText.replace(" ", "")) ||
            memberCtaRegex.containsMatchIn(allText.replace(" ", ""))
        // Many gambling register forms mask passwords with type="text" custom
        // inputs; the placeholder/hint text is the reliable signal there.
        val hasPasswordField = features.hasPasswordInput ||
            features.inputHints.any {
                Regex("""password|密码|kata\s*sandi|mật\s*khẩu|รหัสผ่าน|စကားဝှက်""", RegexOption.IGNORE_CASE)
                    .containsMatchIn(it)
            }
        val directMemberGate = hasPasswordField && hasMemberCta

        var judolScore = transactional * 18
        if (strictHits > 0) judolScore += 20 + minOf(strictHits, 3) * 3
        if (moderateHits >= 2) judolScore += 12
        judolScore += minOf(outboundJudolLinks, 3) * 10
        if (keywordStuffing) judolScore += 8
        if ("FLOATING_CS" in signals) judolScore += 4
        if ("PROVIDER_PROMO" in signals) judolScore += 4
        if ("SPIN_WHEEL_GATE" in signals) judolScore += 45
        if (directMemberGate) judolScore += gamblingContextSignals * 8
        judolScore = judolScore.coerceIn(0, 100)

        var editorialScore = 0
        if (features.newsSchema) editorialScore += 25
        if (features.ogArticle) editorialScore += 10
        if (features.articleTag) editorialScore += 15
        if (features.articleTextLength >= 2500) editorialScore += 20
        if (features.bylineOrDate) editorialScore += 15
        if (features.textLength >= 8000) editorialScore += 10
        editorialScore = editorialScore.coerceIn(0, 100)

        val shouldPrompt = when {
            editorialStrong && transactional == 0 -> false
            "SPIN_WHEEL_GATE" in signals -> true
            transactional >= 2 && (strictHits > 0 || moderateHits >= 2 || outboundJudolLinks >= 1) -> true
            transactional >= 3 -> true
            transactional >= 1 && outboundJudolLinks >= 2 && (strictHits > 0 || moderateHits >= 2) -> true
            directMemberGate && gamblingContextSignals >= 2 &&
                (gamblingContextPresent || strictHits > 0 || moderateHits >= 2 || outboundJudolLinks >= 1) -> true
            else -> false
        }

        return JudolVerdict(
            shouldPrompt = shouldPrompt,
            judolScore = judolScore,
            editorialScore = editorialScore,
            signals = signals.distinct(),
        )
    }

    fun normalizeHost(host: String): String =
        host.trim().lowercase(Locale.US).removePrefix("www.").removePrefix("m.").trimEnd('.')

    /**
     * Bounded in-page feature extraction. Returns an object via
     * evaluateJavascript callback. Text is capped, scripts/styles are
     * excluded by using rendered innerText, and only the first slices of
     * links/buttons are collected.
     */
    val EXTRACTION_SCRIPT: String = """
        (function(){try{
          var docs=[document];var seenRoots=new Set();
          function discover(root){try{var els=root.querySelectorAll('*');for(var i=0;i<els.length;i++){var sr=els[i].shadowRoot;if(sr&&!seenRoots.has(sr)){seenRoots.add(sr);docs.push(sr);discover(sr);}}}catch(e){}}
          discover(document);
          var frameSrcs=[];var frames=document.querySelectorAll('iframe');
          for(var f=0;f<frames.length;f++){try{var fu=new URL(frames[f].src,location.href);frameSrcs.push((fu.hostname+fu.pathname).slice(0,120));}catch(e){}
            try{var cd=frames[f].contentDocument;if(cd&&cd.body){docs.push(cd);discover(cd);}}catch(e){}}
          var tParts=[];var tLen=0;
          function walkText(node){if(tLen>=30000)return;if(node.nodeType===3){var v=node.nodeValue||'';tParts.push(v);tLen+=v.length;return;}
            var tag=node.tagName||'';if(tag==='SCRIPT'||tag==='STYLE'||tag==='NOSCRIPT'||tag==='TEMPLATE')return;
            var ch=node.childNodes;if(ch){for(var i=0;i<ch.length;i++){walkText(ch[i]);if(tLen>=30000)return;}}
            if(node.shadowRoot)walkText(node.shadowRoot);}
          walkText(document);
          for(var d=1;d<docs.length;d++){var r=docs[d];if(r===document)continue;try{walkText(r);}catch(e){}if(tLen>=30000)break;}
          var t=tParts.join(' ');
          var artLen=0;var hasArticle=false;
          for(var d=0;d<docs.length;d++){var art=docs[d].querySelector('article')||docs[d].querySelector('main');if(art){hasArticle=hasArticle||art.tagName==='ARTICLE';try{artLen=Math.max(artLen,(art.innerText||art.textContent||'').length);}catch(e){}}}
          if(artLen===0){for(var d=0;d<docs.length;d++){var ps=docs[d].querySelectorAll('p');var s=0;var lim=Math.min(ps.length,300);for(var i=0;i<lim;i++){s+=(ps[i].innerText||ps[i].textContent||'').length;}artLen=Math.max(artLen,s);}}
          var headings=[];var anchorTexts=[];var buttonTexts=[];var inputHints=[];var hasPw=false;
          var linkHosts=[];var seen={};
          for(var d=0;d<docs.length;d++){
            var hs=docs[d].querySelectorAll('h1,h2,h3');
            for(var i=0;i<Math.min(hs.length,20);i++){var x=(hs[i].innerText||hs[i].textContent||'').trim();if(x&&headings.length<40)headings.push(x.slice(0,200));}
            var as=docs[d].querySelectorAll('a[href]');
            for(var i=0;i<Math.min(as.length,300);i++){var a=as[i];var at=(a.innerText||a.textContent||'').trim();if(at&&anchorTexts.length<300)anchorTexts.push(at.slice(0,100));
              try{var u=new URL(a.href);if(u.protocol==='http:'||u.protocol==='https:'){if(!seen[u.hostname]){seen[u.hostname]=1;linkHosts.push(u.hostname);}}}catch(e){}}
            var bs=docs[d].querySelectorAll('button,input[type=submit],input[type=button],[role=button]');
            for(var i=0;i<Math.min(bs.length,100);i++){var bt=(bs[i].innerText||bs[i].value||bs[i].textContent||'').trim();if(bt&&buttonTexts.length<100)buttonTexts.push(bt.slice(0,100));}
            var inputs=docs[d].querySelectorAll('input');
            for(var i=0;i<Math.min(inputs.length,30);i++){var inp=inputs[i];var hint=(inp.getAttribute('placeholder')||inp.getAttribute('aria-label')||inp.name||inp.id||'').trim();if((inp.getAttribute('type')||'').toLowerCase()==='password'||/password|密码|kata\s*sandi|mật\s*khẩu|รหัสผ่าน|စကားဝှက်/i.test(hint))hasPw=true;if(hint&&inputHints.length<30)inputHints.push(hint.slice(0,80));}
          }
          var ld='';var ss=document.querySelectorAll('script[type="application/ld+json"]');
          for(var i=0;i<Math.min(ss.length,5);i++){ld+=(ss[i].textContent||'').slice(0,5000);}
          var og='';var m=document.querySelector('meta[property="og:type"]');if(m)og=m.getAttribute('content')||'';
          var headText=t.slice(0,2000);
          return {title:document.title||'',headings:headings,sampleText:t.slice(0,12000),textLength:t.length,
            articleTextLength:artLen,anchorTexts:anchorTexts,buttonTexts:buttonTexts,linkHosts:linkHosts.slice(0,50),
            newsSchema:/"@type"\s*:\s*"(NewsArticle|Article)"/.test(ld),ogArticle:og.toLowerCase()==='article',
            articleTag:hasArticle,hasPasswordInput:hasPw,inputHints:inputHints,frameSrcs:frameSrcs,
            bylineOrDate:/(penulis|author|\bby\b)/i.test(headText)&&/(20\d\d|januari|februari|maret|april|mei|juni|juli|agustus|september|oktober|november|desember)/i.test(headText)};
        }catch(e){return {error:String(e)}}})()
    """.trimIndent()
}
