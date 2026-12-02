package com.semvideoscurtos;

import android.accessibilityservice.AccessibilityService;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ResolveInfo;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.graphics.Rect;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.inputmethod.InputMethodInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Serviço de acessibilidade que tira o usuário de vídeos curtos.
 *
 * Regras:
 *  - YouTube / Instagram: entrar em Shorts/Reels pelo próprio app (aba, miniatura) -> volta.
 *    Abrir um Short/Reel por link vindo de outro app (WhatsApp etc.) -> pode assistir aquele;
 *    rolar para o próximo -> volta.
 *  - TikTok / Kwai: abrir o app pela tela inicial -> vai para a tela inicial.
 *    Abrir por link -> pode assistir aquele; rolar -> sai.
 *  - Navegadores: feed de Shorts/Reels/TikTok -> volta; um vídeo do link pode ser assistido,
 *    mas se a URL mudar para outro vídeo curto -> volta.
 */
public class BlockerService extends AccessibilityService {

    public static final String PREFS = "prefs";
    public static final String PREF_ALLOW_LINKS = "allow_links";

    private static final Map<String, String[]> IN_APP_SHORTS = new HashMap<>();
    private static final Set<String> FEED_APPS = new HashSet<>();
    private static final Map<String, String[]> URL_BARS = new HashMap<>();

    static {
        IN_APP_SHORTS.put("com.google.android.youtube", new String[]{
                "com.google.android.youtube:id/reel_recycler",
                "com.google.android.youtube:id/reel_player_page_container",
                "com.google.android.youtube:id/reel_watch_player"});
        IN_APP_SHORTS.put("com.instagram.android", new String[]{
                "com.instagram.android:id/clips_viewer_view_pager",
                "com.instagram.android:id/clips_viewer_container"});
        IN_APP_SHORTS.put("com.instagram.lite", new String[]{
                "com.instagram.lite:id/clips_viewer_view_pager"});

        FEED_APPS.add("com.zhiliaoapp.musically");      // TikTok
        FEED_APPS.add("com.ss.android.ugc.trill");      // TikTok (outras regiões)
        FEED_APPS.add("com.zhiliaoapp.musically.go");   // TikTok Lite
        FEED_APPS.add("com.ss.android.ugc.tiktok.lite");
        FEED_APPS.add("com.kwai.video");                // Kwai
        FEED_APPS.add("com.kwai.bulldog");              // Kwai (variante)

        URL_BARS.put("com.android.chrome", new String[]{"com.android.chrome:id/url_bar"});
        URL_BARS.put("com.chrome.beta", new String[]{"com.chrome.beta:id/url_bar"});
        URL_BARS.put("com.brave.browser", new String[]{"com.brave.browser:id/url_bar"});
        URL_BARS.put("com.microsoft.emmx", new String[]{"com.microsoft.emmx:id/url_bar"});
        URL_BARS.put("com.opera.browser", new String[]{"com.opera.browser:id/url_field"});
        URL_BARS.put("com.sec.android.app.sbrowser", new String[]{
                "com.sec.android.app.sbrowser:id/location_bar_edit_text"});
        URL_BARS.put("org.mozilla.firefox", new String[]{
                "org.mozilla.firefox:id/mozac_browser_toolbar_url_view",
                "org.mozilla.firefox:id/url_bar_title"});
        URL_BARS.put("com.mi.globalbrowser", new String[]{"com.mi.globalbrowser:id/url"});
    }

    // Botões da barra inferior que serão cobertos
    private static final Map<String, String> TAB_LABELS = new HashMap<>();
    static {
        TAB_LABELS.put("com.google.android.youtube", "Shorts");
        TAB_LABELS.put("com.instagram.android", "Reels");
        TAB_LABELS.put("com.instagram.lite", "Reels");
    }

    private static final Pattern SHORT_URL = Pattern.compile(
            "(?:youtube\\.com/shorts/|instagram\\.com/reels?/|tiktok\\.com/@[^/\\s]+/(?:video|photo)/)([A-Za-z0-9_-]+)");
    private static final Pattern FEED_URL = Pattern.compile(
            "(?:youtube\\.com/shorts/?|instagram\\.com/reels/?|tiktok\\.com/(?:foryou|following|explore|friends)/?)(?:[?#].*)?$");

    private static final long LINK_WINDOW_MS = 6000;   // tempo para o Short aparecer depois de abrir por link
    private static final long GRACE_MS = 1500;         // ignora rolagens logo após abrir o vídeo
    private static final long ACTION_DEBOUNCE_MS = 900;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Set<String> launchers = new HashSet<>();
    private final Set<String> ignored = new HashSet<>();

    private String currentPkg = "";
    private String previousPkg = "";
    private long enteredPkgAt = 0;

    // Sessão de vídeo curto permitida (aberta por link)
    private boolean inShort = false;
    private boolean allowed = false;
    private long shortStartedAt = 0;
    private int startIndex = -1;
    private int accumulatedDy = 0;

    private String browserAllowedId = null;

    private long lastAction = 0;
    private long lastToast = 0;
    private boolean checkScheduled = false;

    private WindowManager wm;
    private final List<View> covers = new ArrayList<>();
    private final List<Rect> coverRects = new ArrayList<>();

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        refreshSystemPackages();
    }

    private void refreshSystemPackages() {
        launchers.clear();
        Intent home = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME);
        List<ResolveInfo> list = getPackageManager().queryIntentActivities(home, 0);
        for (ResolveInfo ri : list) launchers.add(ri.activityInfo.packageName);

        ignored.clear();
        ignored.add(getPackageName());
        ignored.add("com.android.systemui");
        ignored.add("android");
        InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
        if (imm != null) {
            for (InputMethodInfo info : imm.getInputMethodList()) ignored.add(info.getPackageName());
        }
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent e) {
        if (e == null || e.getPackageName() == null) return;
        String pkg = e.getPackageName().toString();
        int type = e.getEventType();
        long now = SystemClock.uptimeMillis();

        if (type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
                && !ignored.contains(pkg) && !pkg.equals(currentPkg)) {
            previousPkg = currentPkg;
            currentPkg = pkg;
            enteredPkgAt = now;
            resetShort();
            browserAllowedId = null;
            if (!TAB_LABELS.containsKey(pkg)) removeCovers();
            if (FEED_APPS.contains(pkg)) onFeedAppOpened();
        }

        if (!pkg.equals(currentPkg)) return;

        if (IN_APP_SHORTS.containsKey(pkg)) {
            if (type == AccessibilityEvent.TYPE_VIEW_SCROLLED) {
                if (inShort && allowed && isSwipeToNext(e)) block("Só o vídeo do link. Rolar está bloqueado.", false);
            } else {
                scheduleCheck();
            }
        } else if (FEED_APPS.contains(pkg)) {
            if (!allowed) {
                block(null, true);
            } else if (type == AccessibilityEvent.TYPE_VIEW_SCROLLED && isSwipeToNext(e)) {
                leaveFeedApp();
            }
        } else if (URL_BARS.containsKey(pkg)) {
            scheduleCheck();
        }
    }

    // ---------- Verificação da tela (com limite de frequência) ----------

    private void scheduleCheck() {
        if (checkScheduled) return;
        checkScheduled = true;
        handler.postDelayed(() -> {
            checkScheduled = false;
            try { checkScreen(); } catch (Exception ignoredEx) { }
        }, 250);
    }

    private void checkScreen() {
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null || root.getPackageName() == null) return;
        String pkg = root.getPackageName().toString();
        if (!pkg.equals(currentPkg)) return;

        String label = TAB_LABELS.get(pkg);
        if (label != null) updateCovers(root, label, pkg);

        String[] ids = IN_APP_SHORTS.get(pkg);
        if (ids != null) {
            boolean present = hasBigNode(root, ids);
            if (present && !inShort) {
                if (cameFromLink()) {
                    startAllowedShort();
                } else {
                    block("Vídeos curtos bloqueados", false);
                }
            } else if (!present && inShort) {
                resetShort();
            }
            return;
        }

        String[] barIds = URL_BARS.get(pkg);
        if (barIds != null) checkBrowserUrl(root, barIds);
    }

    private void checkBrowserUrl(AccessibilityNodeInfo root, String[] barIds) {
        AccessibilityNodeInfo bar = firstById(root, barIds);
        if (bar == null || bar.isFocused() || bar.getText() == null) return; // usuário digitando
        String url = bar.getText().toString().trim();

        Matcher m = SHORT_URL.matcher(url);
        if (m.find()) {
            String id = m.group(1);
            if ("audio".equals(id)) return;
            if (browserAllowedId == null) {
                browserAllowedId = id;
            } else if (!browserAllowedId.equals(id)) {
                block("Só o vídeo do link. Rolar está bloqueado.", false);
            }
            return;
        }
        if (FEED_URL.matcher(url).find()) {
            block("Feed de vídeos curtos bloqueado", false);
            return;
        }
        browserAllowedId = null;
    }

    // ---------- TikTok / Kwai ----------

    private void onFeedAppOpened() {
        if (cameFromLink()) {
            startAllowedShort();
        } else {
            allowed = false;
            block("Feed bloqueado. Links de vídeos continuam funcionando.", true);
        }
    }

    private void leaveFeedApp() {
        block("Só o vídeo do link. Rolar está bloqueado.", false);
        handler.postDelayed(() -> {
            if (FEED_APPS.contains(currentPkg)) performGlobalAction(GLOBAL_ACTION_HOME);
        }, 900);
    }

    // ---------- Sessão permitida ----------

    private boolean cameFromLink() {
        SharedPreferences p = getSharedPreferences(PREFS, MODE_PRIVATE);
        if (!p.getBoolean(PREF_ALLOW_LINKS, true)) return false;
        long now = SystemClock.uptimeMillis();
        return !previousPkg.isEmpty()
                && !previousPkg.equals(currentPkg)
                && !launchers.contains(previousPkg)
                && now - enteredPkgAt < LINK_WINDOW_MS;
    }

    private void startAllowedShort() {
        inShort = true;
        allowed = true;
        shortStartedAt = SystemClock.uptimeMillis();
        startIndex = -1;
        accumulatedDy = 0;
    }

    private void resetShort() {
        inShort = false;
        allowed = false;
        startIndex = -1;
        accumulatedDy = 0;
    }

    /** Rolagem vertical de uma área que ocupa quase a tela toda = trocar de vídeo. */
    private boolean isSwipeToNext(AccessibilityEvent e) {
        AccessibilityNodeInfo src = e.getSource();
        if (src == null) return false;
        Rect r = new Rect();
        src.getBoundsInScreen(r);
        int screenH = getResources().getDisplayMetrics().heightPixels;
        if (r.height() < screenH * 0.75f) return false; // ex.: comentários

        int idx = e.getFromIndex();
        if (SystemClock.uptimeMillis() - shortStartedAt < GRACE_MS) {
            if (idx >= 0) startIndex = idx;
            return false;
        }
        if (startIndex < 0 && idx >= 0) startIndex = idx;
        if (idx >= 0 && startIndex >= 0 && idx != startIndex) return true;

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            int dy = e.getScrollDeltaY();
            int dx = e.getScrollDeltaX();
            if (Math.abs(dy) > Math.abs(dx)) accumulatedDy += Math.abs(dy);
            return accumulatedDy > screenH * 0.2f;
        }
        return false;
    }

    // ---------- Ações ----------

    private void block(String message, boolean goHome) {
        long now = SystemClock.uptimeMillis();
        if (now - lastAction < ACTION_DEBOUNCE_MS) return;
        lastAction = now;
        performGlobalAction(goHome ? GLOBAL_ACTION_HOME : GLOBAL_ACTION_BACK);
        resetShort();
        if (message != null && now - lastToast > 3000) {
            lastToast = now;
            Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
        }
    }

    // ---------- Cobrir o botão de Reels / Shorts ----------

    private void updateCovers(AccessibilityNodeInfo root, String label, String pkg) {
        int screenH = getResources().getDisplayMetrics().heightPixels;
        int screenW = getResources().getDisplayMetrics().widthPixels;
        List<Rect> found = new ArrayList<>();
        List<AccessibilityNodeInfo> nodes = root.findAccessibilityNodeInfosByText(label);
        if (nodes != null) {
            for (AccessibilityNodeInfo n : nodes) {
                if (!n.isVisibleToUser() || !matchesLabel(n, label)) continue;
                AccessibilityNodeInfo target = n;
                // usa o item clicável inteiro da barra (ícone + texto)
                for (int i = 0; i < 3 && target != null && !target.isClickable(); i++) target = target.getParent();
                if (target == null) target = n;
                Rect r = new Rect();
                target.getBoundsInScreen(r);
                boolean inBottomBar = r.top > screenH * 0.8f && r.height() < screenH * 0.15f && r.width() < screenW * 0.4f;
                if (inBottomBar && !r.isEmpty()) found.add(r);
            }
        }
        if (found.equals(coverRects)) return;
        removeCovers();
        if (wm == null) return;
        boolean dark = (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
        int color = dark ? (pkg.startsWith("com.google") ? Color.rgb(15, 15, 15) : Color.BLACK) : Color.WHITE;
        for (Rect r : found) {
            View v = new View(this);
            v.setBackgroundColor(color);
            v.setOnTouchListener((view, ev) -> true); // engole o toque
            WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                    r.width(), r.height(),
                    WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                            | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                    PixelFormat.OPAQUE);
            lp.gravity = Gravity.TOP | Gravity.START;
            lp.x = r.left;
            lp.y = r.top;
            try {
                wm.addView(v, lp);
                covers.add(v);
                coverRects.add(r);
            } catch (Exception ignoredEx) { }
        }
    }

    private boolean matchesLabel(AccessibilityNodeInfo n, String label) {
        CharSequence d = n.getContentDescription();
        CharSequence t = n.getText();
        return (d != null && d.toString().trim().equalsIgnoreCase(label))
                || (t != null && t.toString().trim().equalsIgnoreCase(label));
    }

    private void removeCovers() {
        if (wm != null) {
            for (View v : covers) {
                try { wm.removeViewImmediate(v); } catch (Exception ignoredEx) { }
            }
        }
        covers.clear();
        coverRects.clear();
    }

    @Override
    public void onDestroy() {
        removeCovers();
        super.onDestroy();
    }

    // ---------- Utilitários de nós ----------

    private boolean hasBigNode(AccessibilityNodeInfo root, String[] ids) {
        int screenH = getResources().getDisplayMetrics().heightPixels;
        Rect r = new Rect();
        for (String id : ids) {
            List<AccessibilityNodeInfo> nodes = root.findAccessibilityNodeInfosByViewId(id);
            if (nodes == null) continue;
            for (AccessibilityNodeInfo n : nodes) {
                if (!n.isVisibleToUser()) continue;
                n.getBoundsInScreen(r);
                if (r.height() >= screenH * 0.6f) return true;
            }
        }
        return false;
    }

    private AccessibilityNodeInfo firstById(AccessibilityNodeInfo root, String[] ids) {
        for (String id : ids) {
            List<AccessibilityNodeInfo> nodes = root.findAccessibilityNodeInfosByViewId(id);
            if (nodes != null && !nodes.isEmpty()) return nodes.get(0);
        }
        return null;
    }

    @Override
    public void onInterrupt() { }
}
