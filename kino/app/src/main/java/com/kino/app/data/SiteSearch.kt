package com.kino.app.data

import android.content.Context
import android.net.Uri
import java.net.URLDecoder
import java.net.URLEncoder

/**
 * Поиск по названию на сайтах, где вы уже смотрели.
 * Первый раз Kino сам находит поле поиска на сайте и вписывает название;
 * адрес страницы результатов запоминается, и дальше поиск открывается сразу.
 */
object SiteSearch {
    data class Site(val name: String, val home: String, val host: String, val uses: Int)

    private val skip = Regex("""(^|\.)(yandex|google|bing|duckduckgo|youtube|vk|mail)\.""")

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("site_search", Context.MODE_PRIVATE)

    fun host(u: String): String = Uri.parse(u).host.orEmpty().removePrefix("www.").removePrefix("m.")

    /** Сайты из истории просмотров (чаще используемые — выше) + добавленные сайты. */
    fun usedSites(ctx: Context): List<Site> {
        val counts = LinkedHashMap<String, Pair<String, Int>>() // host → (home, uses)
        Repo.recent.forEach { r ->
            if (!r.page.startsWith("http")) return@forEach
            val h = host(r.page); if (h.isBlank() || skip.containsMatchIn(h + ".")) return@forEach
            val u = Uri.parse(r.page)
            val home = "${u.scheme}://${u.encodedAuthority}/"
            counts[h] = home to ((counts[h]?.second ?: 0) + 1)
        }
        val named = Sites.all(ctx).filter { it.web }.associateBy { host(it.url) }
        named.forEach { (h, s) -> if (h !in counts && h.isNotBlank()) counts[h] = s.url to 0 }
        val last = prefs(ctx).getString("last", "")
        return counts.map { (h, v) -> Site(named[h]?.name ?: h, v.first, h, v.second) }
            .sortedWith(compareByDescending<Site> { it.host == last }.thenByDescending { it.uses })
    }

    fun remember(ctx: Context, host: String) = prefs(ctx).edit().putString("last", host).apply()

    /** Если адрес результатов на этом сайте уже известен — сразу он, иначе главная. */
    fun startUrl(ctx: Context, home: String, q: String): Pair<String, Boolean> {
        // ВК Видео: поиск — одностраничный, поле не всегда находится; адрес результатов известен
        if (host(home).let { it == "vkvideo.ru" || it == "vk.com" || it == "vk.ru" }) return com.kino.app.player.VkVideo.searchUrl(q) to true
        val t = prefs(ctx).getString("t:" + host(home), null) ?: return home to false
        return t.replace("{q}", URLEncoder.encode(q, "UTF-8")) to true
    }

    /** Страница открылась после поиска: если в адресе есть запрос — запомнить шаблон. */
    fun learn(ctx: Context, url: String, q: String) {
        if (q.isBlank()) return
        val dec = runCatching { URLDecoder.decode(url, "UTF-8") }.getOrDefault(url)
        val variants = listOf(q, q.replace(' ', '+'), q.replace(' ', '-'), q.lowercase())
        val hit = variants.firstOrNull { dec.contains(it, ignoreCase = true) } ?: return
        val i = dec.indexOf(hit, ignoreCase = true)
        val tmpl = dec.substring(0, i) + "{q}" + dec.substring(i + hit.length)
        prefs(ctx).edit().putString("t:" + host(url), tmpl).apply()
    }

    fun forget(ctx: Context, host: String) = prefs(ctx).edit().remove("t:$host").apply()

    /** Вписать запрос в поле поиска сайта. Ответ: ok / retry / none. */
    fun js(q: String): String {
        val qq = org.json.JSONObject.quote(q)
        return """
(function(q){
 if (window.__kinoSearched) return 'ok';
 function vis(e){ var r=e.getBoundingClientRect(); return r.width>0 && r.height>0; }
 var sels=['input[type=search]','input[name=story]','input[name=q]','input[name=query]','input[name=s]','input[name=search]',
   'input[name=keyword]','input[name=text]','input[name*=search i]','input[placeholder*="оиск" i]','input[placeholder*="earch" i]',
   'input[placeholder*="айти" i]','input[aria-label*="оиск" i]','input[id*=search i]','input[class*=search i]'];
 var inp=null, hidden=null;
 for (var i=0;i<sels.length && !inp;i++){ var l=document.querySelectorAll(sels[i]);
   for (var k=0;k<l.length;k++){ if(l[k].type==='hidden') continue; if(vis(l[k])){inp=l[k];break;} if(!hidden) hidden=l[k]; } }
 if (!inp && hidden && !window.__kinoTog){
   window.__kinoTog=1;
   var t=document.querySelector('[class*=search i] button,[class*=search i] a,[class*=search-toggle i],[class*=search_btn i],[aria-label*="оиск" i],[title*="оиск" i],[class*=search i] svg');
   if (t){ (t.closest('button,a')||t).click(); return 'retry'; }
 }
 inp = inp || hidden;
 if (!inp) return 'none';
 window.__kinoSearched=1;
 try{ inp.focus(); }catch(e){}
 var set=Object.getOwnPropertyDescriptor(HTMLInputElement.prototype,'value').set; set.call(inp,q);
 inp.dispatchEvent(new Event('input',{bubbles:true})); inp.dispatchEvent(new Event('change',{bubbles:true}));
 setTimeout(function(){
   var f=inp.form;
   if (f){ var b=f.querySelector('[type=submit],button:not([type=button])'); if(b){ b.click(); return; }
     if (f.requestSubmit) f.requestSubmit(); else f.submit(); return; }
   ['keydown','keypress','keyup'].forEach(function(n){ inp.dispatchEvent(new KeyboardEvent(n,{key:'Enter',code:'Enter',keyCode:13,which:13,bubbles:true})); });
 }, 350);
 return 'ok';
})($qq)
"""
    }
}
