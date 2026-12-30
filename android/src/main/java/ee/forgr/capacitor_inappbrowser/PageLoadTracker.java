package ee.forgr.capacitor_inappbrowser;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Predicate;

/**
 * Matches history commits to the loads they came from. HTML with a base URL commits as a data: URL without content, which only
 * says what MIME type it has, so the load itself has to supply the URL of the page. Main thread only.
 *
 * All live URLs are usable ones, so they are empty for about:blank.
 */
final class PageLoadTracker {

    /** One loadUrl() or loadDataWithBaseURL() call that did not commit yet. */
    static final class Load {

        /** The page this load shows, or empty for HTML on about:blank, which has no site. */
        private final String pageUrl;
        /** What its commit reports, as returned by commitKey(). */
        private final String commitKey;
        /** What getUrl() may report for it besides pageUrl. */
        private final String historyUrl;
        private final boolean html;
        private final int request;
        private boolean started = false;
        // Another page committed that this load may have been canceled for.
        private boolean doubtful = false;

        private Load(String pageUrl, String commitKey, String historyUrl, boolean html, int request) {
            this.pageUrl = pageUrl;
            this.commitKey = commitKey;
            this.historyUrl = historyUrl;
            this.html = html;
            this.request = request;
        }

        boolean isHtml() {
            return html;
        }

        /** Whether only this load can have caused the commit. The page before it may commit the same http(s) URL again. */
        boolean isIdentifiedByCommit() {
            return html || HtmlDataUrlSupport.isDataUrl(pageUrl);
        }

        /** The setUrl() request that was the latest one when the load began. */
        int getRequest() {
            return request;
        }

        private boolean isLive(String liveUrl) {
            return isSameUrl(pageUrl, liveUrl) || isSameUrl(historyUrl, liveUrl);
        }
    }

    /** The page that committed, and its load if that is known. */
    static final class Commit {

        final String pageUrl;
        final Load load;

        private Commit(String pageUrl, Load load) {
            this.pageUrl = pageUrl;
            this.load = load;
        }
    }

    // Oldest first.
    private final List<Load> pendingLoads = new ArrayList<>();
    // HTML pages that committed, which a reload or the history may return to.
    private final Set<String> committedHtmlPages = new HashSet<>();
    // What getUrl() still reported when newer HTML committed, until another page starts or commits.
    private String laggingLiveUrl = "";

    void addUrl(String url, int request) {
        pendingLoads.add(new Load(url, commitKey(url), url, false, request));
    }

    /** baseUrl and historyUrl are empty for about:blank. */
    void addHtml(String baseUrl, String mimeType, String historyUrl, int request) {
        String commitKey = commitKey(HtmlDataUrlSupport.historyUrlOfHtml(mimeType));
        pendingLoads.add(new Load(baseUrl, commitKey, historyUrl, true, request));
    }

    void recordStart(String url, String liveUrl) {
        laggingLiveUrl = "";
        String usable = CapgoInAppBrowserPlugin.usableUrl(url);
        String key = commitKey(usable);
        Load load = select(liveUrl, (candidate) -> !candidate.started && (candidate.isLive(usable) || candidate.commitKey.equals(key)));
        if (load != null) {
            load.started = true;
        }
    }

    /**
     * To be called once per commit of a usable URL. latestNavigationUrl is the canonical URL of the latest navigation that did
     * not commit yet.
     */
    Commit recordCommit(String reportedUrl, String liveUrl, String latestNavigationUrl, String lastCommittedUrl) {
        String key = commitKey(reportedUrl);
        Load load = select(
            liveUrl,
            // An earlier load that may have been canceled needs evidence that it is the one.
            (candidate) -> candidate.commitKey.equals(key) && (!candidate.doubtful || (candidate.started && candidate.isLive(liveUrl)))
        );
        if (load != null) {
            // Navigations commit in order, so older loads were canceled.
            pendingLoads.subList(0, pendingLoads.indexOf(load) + 1).clear();
        }
        if (load != null && load.html) {
            laggingLiveUrl = load.isLive(liveUrl) ? "" : liveUrl;
            if (load.pageUrl.isEmpty()) {
                return new Commit(reportedUrl, load);
            }
            committedHtmlPages.add(htmlPageKey(load.pageUrl, key));
            return new Commit(load.pageUrl, load);
        }
        String pageUrl = load != null ? reportedUrl : knownPageUrl(reportedUrl, key, liveUrl, lastCommittedUrl);
        if (load == null && BundledAssetSupport.canonicalHistoryUrl(pageUrl).equals(latestNavigationUrl)) {
            // A link, a redirect or the history, none of which say whether they are newer than the pending loads.
            // Only HTML needs its load later, to know its page.
            pendingLoads.removeIf((pending) -> !pending.html);
            for (Load pending : pendingLoads) {
                pending.doubtful = true;
            }
        }
        if (!pageUrl.equals(lastCommittedUrl)) {
            laggingLiveUrl = "";
        }
        return new Commit(pageUrl, load);
    }

    /** An explicit about:blank committed, which canceled the loads of earlier requests. */
    void forgetLoadsBefore(int request) {
        pendingLoads.removeIf((load) -> load.request < request);
    }

    /** Without a load, this is a reload, a return through the history or a navigation within the current document. */
    private String knownPageUrl(String reportedUrl, String key, String liveUrl, String lastCommittedUrl) {
        if (liveUrl.isEmpty() || liveUrl.equals(reportedUrl)) {
            return reportedUrl;
        }
        if (!liveUrl.equals(laggingLiveUrl) && committedHtmlPages.contains(htmlPageKey(liveUrl, key))) {
            return liveUrl;
        }
        return committedHtmlPages.contains(htmlPageKey(lastCommittedUrl, key)) ? lastCommittedUrl : reportedUrl;
    }

    /**
     * The live URL is the best evidence, then a reported start. Otherwise the latest load wins, because each load cancels the
     * ones before it.
     */
    private Load select(String liveUrl, Predicate<Load> matches) {
        Load best = null;
        int bestScore = -1;
        for (Load load : pendingLoads) {
            if (!matches.test(load)) {
                continue;
            }
            int score = (load.isLive(liveUrl) ? 2 : 0) + (load.started ? 1 : 0);
            if (score >= bestScore) {
                best = load;
                bestScore = score;
            }
        }
        return best;
    }

    private static boolean isSameUrl(String left, String right) {
        return BundledAssetSupport.historyUrlsEquivalent(left, right);
    }

    private static String htmlPageKey(String pageUrl, String commitKey) {
        return BundledAssetSupport.canonicalHistoryUrl(pageUrl) + " " + commitKey;
    }

    private static String commitKey(String url) {
        String canonical = BundledAssetSupport.canonicalHistoryUrl(url);
        return HtmlDataUrlSupport.isDataUrlWithoutContent(canonical) ? canonical.toLowerCase(Locale.ROOT) : canonical;
    }
}
