package app.morphe.extension.newx.translation;

import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.Log;
import android.webkit.JavascriptInterface;
import android.webkit.WebView;

import org.json.JSONObject;

import java.lang.ref.WeakReference;
import java.util.Collections;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Automatically translates X Article WebView content into the configured target language.
 *
 * The original article DOM is preserved. Arabic paragraphs are inserted immediately below
 * the matching English block so links, inline formatting and the original text remain usable.
 */
public final class IbrahimArticleTranslator {
    private static final String TAG = "IbrahimArticle";
    private static final String JAVASCRIPT_INTERFACE = "IbrahimArticleTranslation";
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ExecutorService TRANSLATION_EXECUTOR = Executors.newFixedThreadPool(2);
    private static final Map<WebView, ArticleState> STATES =
            Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<String, String> CACHE = new ConcurrentHashMap<>();
    private static final int MAX_REQUESTS_PER_PAGE = 36;
    private static final int MAX_TEXT_LENGTH = 5000;

    private static final String INSTALL_SCRIPT = String.join("\n",
            "(function(){",
            "  const pageUrl=String(location.href||'');",
            "  if(!/\\/(?:i\\/)?article\\//i.test(pageUrl)) return;",
            "  if(window.__ibrahimArticleTranslatorUrl===pageUrl && window.__ibrahimArticleTranslatorReady) return;",
            "  window.__ibrahimArticleTranslatorUrl=pageUrl;",
            "  window.__ibrahimArticleTranslatorReady=true;",
            "  let sequence=0;",
            "  let scheduled=false;",
            "  const arabic=/[\\u0600-\\u06FF\\u0750-\\u077F\\u08A0-\\u08FF]/g;",
            "  const latin=/[A-Za-z]/g;",
            "  const ignored='nav,header,footer,button,a,[role=button],[role=navigation],input,textarea,script,style,[contenteditable=true],.ibrahim-article-translation';",
            "  function apply(id,value){",
            "    const holder=document.querySelector('[data-ibrahim-translation-id=\\\"'+String(id).replace(/[^a-zA-Z0-9_-]/g,'')+'\\\"]');",
            "    if(!holder||!value) return;",
            "    holder.textContent=value;",
            "    holder.dataset.translationReady='1';",
            "    holder.style.opacity='1';",
            "  }",
            "  window.__ibrahimApplyArticleTranslation=apply;",
            "  function candidates(){",
            "    const roots=[document.querySelector('article'),document.querySelector('[data-testid*=article]'),document.querySelector('main')].filter(Boolean);",
            "    const root=roots[0]||document.body;",
            "    if(!root) return [];",
            "    return Array.from(root.querySelectorAll('h1,h2,h3,h4,p,blockquote,li,[data-testid*=paragraph]'));",
            "  }",
            "  function scan(){",
            "    if(!window.IbrahimArticleTranslation||!document.body) return;",
            "    for(const node of candidates()){",
            "      if(!node||node.closest(ignored)||node.dataset.ibrahimTranslationRequested==='1') continue;",
            "      const text=String(node.innerText||node.textContent||'').replace(/\\s+/g,' ').trim();",
            "      if(text.length<32||text.length>5000) continue;",
            "      const latinCount=(text.match(latin)||[]).length;",
            "      const arabicCount=(text.match(arabic)||[]).length;",
            "      if(latinCount<18||arabicCount>Math.max(4,latinCount*0.16)) continue;",
            "      const id='article-'+(++sequence);",
            "      node.dataset.ibrahimTranslationRequested='1';",
            "      const holder=document.createElement('div');",
            "      holder.className='ibrahim-article-translation';",
            "      holder.dataset.ibrahimTranslationId=id;",
            "      holder.dir='rtl';",
            "      holder.lang='ar';",
            "      holder.textContent='جارٍ ترجمة الفقرة…';",
            "      holder.style.cssText='direction:rtl;text-align:right;white-space:pre-wrap;line-height:1.7;font-size:0.96em;margin:8px 0 18px;padding:10px 12px;border-right:3px solid #1d9bf0;border-radius:4px;background:rgba(29,155,240,.08);color:inherit;opacity:.78;';",
            "      node.insertAdjacentElement('afterend',holder);",
            "      window.IbrahimArticleTranslation.translate(id,text);",
            "    }",
            "  }",
            "  function schedule(){if(scheduled)return;scheduled=true;setTimeout(function(){scheduled=false;scan();},650);}",
            "  try{new MutationObserver(schedule).observe(document.body,{childList:true,subtree:true,characterData:true});}catch(e){}",
            "  schedule();",
            "  setTimeout(scan,1300);",
            "})();"
    );

    private IbrahimArticleTranslator() {
    }

    public static void attach(WebView webView) {
        if (webView == null || android.os.Build.VERSION.SDK_INT < 17 || !AutoTranslate.enabled()) return;
        synchronized (STATES) {
            if (STATES.containsKey(webView)) return;
            ArticleState state = new ArticleState(webView);
            STATES.put(webView, state);
            try {
                webView.addJavascriptInterface(new ArticleBridge(state), JAVASCRIPT_INTERFACE);
                MAIN.post(state.poll);
            } catch (Throwable error) {
                STATES.remove(webView);
                Log.w(TAG, "Could not attach the article translation bridge", error);
            }
        }
    }

    private static boolean isArticleUrl(String url) {
        if (TextUtils.isEmpty(url)) return false;
        String value = url.toLowerCase(java.util.Locale.ROOT);
        return value.contains("/i/article/") || value.contains("/i/articles/");
    }

    private static void inject(WebView webView, ArticleState state, String url) {
        if (webView == null || state == null || !webView.isAttachedToWindow()) return;
        if (!isArticleUrl(url) || webView.getProgress() < 95) return;
        if (url.equals(state.lastInjectedUrl)) return;
        state.lastInjectedUrl = url;
        state.requestCount.set(0);
        state.requestedIds.clear();
        webView.evaluateJavascript(INSTALL_SCRIPT, null);
    }

    private static final class ArticleState {
        final WeakReference<WebView> webView;
        final AtomicInteger requestCount = new AtomicInteger();
        final Set<String> requestedIds = ConcurrentHashMap.newKeySet();
        String lastInjectedUrl = "";
        final Runnable poll = new Runnable() {
            @Override public void run() {
                WebView view = webView.get();
                if (view == null || !view.isAttachedToWindow()) {
                    synchronized (STATES) {
                        if (view != null) STATES.remove(view);
                    }
                    return;
                }
                try {
                    String url = view.getUrl();
                    inject(view, ArticleState.this, url);
                    MAIN.postDelayed(this, 1100L);
                } catch (Throwable error) {
                    Log.w(TAG, "Article page scan failed", error);
                    MAIN.postDelayed(this, 1800L);
                }
            }
        };

        ArticleState(WebView webView) {
            this.webView = new WeakReference<>(webView);
        }
    }

    public static final class ArticleBridge {
        private final ArticleState state;

        ArticleBridge(ArticleState state) {
            this.state = state;
        }

        @JavascriptInterface
        public void translate(String requestId, String text) {
            if (TextUtils.isEmpty(requestId) || TextUtils.isEmpty(text) ||
                    text.length() > MAX_TEXT_LENGTH) return;
            if (!state.requestedIds.add(requestId)) return;
            if (state.requestCount.incrementAndGet() > MAX_REQUESTS_PER_PAGE) return;

            final String targetLanguage = TranslatorConfig.shared().resolvedTargetLanguage();
            final TranslationProvider selected = TranslatorConfig.shared().selected();
            final TranslationProvider provider =
                    selected != null && selected.supportsText() ? selected : new GoogleProvider();
            final String cacheKey = provider.id() + "\u0000" + targetLanguage + "\u0000" + text;
            String cached = CACHE.get(cacheKey);
            if (cached != null) {
                postTranslation(requestId, cached);
                return;
            }

            TRANSLATION_EXECUTOR.execute(() -> {
                String translated = null;
                try {
                    TranslationResult result = provider.translateText(text, null, targetLanguage);
                    if (result != null && !TextUtils.isEmpty(result.text)) {
                        translated = result.text.trim();
                        if (CACHE.size() > 256) CACHE.clear();
                        CACHE.put(cacheKey, translated);
                    }
                } catch (Throwable error) {
                    Log.w(TAG, "Article paragraph translation failed", error);
                    if (provider instanceof GoogleProvider) {
                        translated = null;
                    } else {
                        try {
                            TranslationResult fallback =
                                    new GoogleProvider().translateText(text, null, targetLanguage);
                            if (fallback != null) translated = fallback.text;
                        } catch (Throwable fallbackError) {
                            Log.w(TAG, "Google article translation fallback failed", fallbackError);
                        }
                    }
                }
                if (!TextUtils.isEmpty(translated)) postTranslation(requestId, translated);
            });
        }

        private void postTranslation(String requestId, String translated) {
            WebView view = state.webView.get();
            if (view == null) return;
            String javascript =
                    "if(window.__ibrahimApplyArticleTranslation)window.__ibrahimApplyArticleTranslation(" +
                            JSONObjectQuote.quote(requestId) + "," +
                            JSONObjectQuote.quote(translated) + ");";
            view.post(() -> {
                try {
                    if (view.isAttachedToWindow() &&
                            view.getUrl() != null &&
                            isArticleUrl(view.getUrl())) {
                        view.evaluateJavascript(javascript, null);
                    }
                } catch (Throwable error) {
                    Log.w(TAG, "Could not display translated article text", error);
                }
            });
        }
    }

    private static final class JSONObjectQuote {
        static String quote(String value) {
            try {
                return JSONObject.quote(value == null ? "" : value);
            } catch (Throwable ignored) {
                return "\"\"";
            }
        }
    }
}
