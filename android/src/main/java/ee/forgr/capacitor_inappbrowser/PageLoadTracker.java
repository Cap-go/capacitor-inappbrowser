package ee.forgr.capacitor_inappbrowser;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Predicate;

/**
 * Matches history commits to the documents they show. HTML with a base URL commits as a data: URL without content, which only
 * says what MIME type it has, so the load or the history entry it came from has to supply the URL of the page. Main thread only.
 *
 * All live URLs are usable ones, so they are empty for about:blank.
 */
final class PageLoadTracker {

    /** What identifies a document. Several documents may share a commit key. */
    private static final class Document {

        /** The page it shows, or empty for HTML on about:blank, which has no site. */
        final String pageUrl;
        /** What its commit reports, as returned by commitKey(). */
        final String commitKey;
        /** What getUrl() may report for it besides pageUrl. Null if the load gave none, for which WebView uses about:blank. */
        final String historyUrl;
        final boolean html;

        Document(String pageUrl, String commitKey, String historyUrl, boolean html) {
            this.pageUrl = pageUrl;
            this.commitKey = commitKey;
            this.historyUrl = historyUrl;
            this.html = html;
        }

        boolean isLive(String liveUrl) {
            return isSameUrl(pageUrl, liveUrl) || isSameUrl(historyUrl == null ? "" : historyUrl, liveUrl);
        }

        /** Unlike getUrl(), a start never reports about:blank for a document that only lacks a history URL. */
        boolean isStartedBy(String startedUrl) {
            return isSameUrl(pageUrl, startedUrl) || isSameUrl(historyUrl, startedUrl);
        }

        /** Whether its commit alone does not tell which document it is. */
        boolean isAmbiguous() {
            return html || HtmlDataUrlSupport.isDataUrlWithoutContent(commitKey);
        }

        /** HTML loaded on about:blank, which may also commit as about:blank instead of its data: URL. */
        boolean isBlankHtml() {
            return html && pageUrl.isEmpty();
        }

        boolean isSameDocument(Document other) {
            return commitKey.equals(other.commitKey) && html == other.html && isSameUrl(pageUrl, other.pageUrl);
        }

        String committedUrl(String reportedUrl) {
            return html && !pageUrl.isEmpty() ? pageUrl : reportedUrl;
        }
    }

    /** A navigation that did not commit yet: a loadUrl() or loadDataWithBaseURL() call, or a return to a committed document. */
    static final class Load {

        private final Document document;
        private final int request;
        // A reload or the history, which is only known from its start.
        private final boolean isReturn;
        // Position among all reported starts, or 0 before its own.
        private int startOrder = 0;
        // Another page committed that this load may have been canceled for.
        private boolean doubtful = false;
        // Another document committed since this load was requested.
        private boolean survivedCommit = false;

        private Load(Document document, int request, boolean isReturn) {
            this.document = document;
            this.request = request;
            this.isReturn = isReturn;
        }

        boolean isHtml() {
            return document.html;
        }

        /** Whether only this load can have caused the commit. The page before it may commit the same http(s) URL again. */
        boolean isIdentifiedByCommit() {
            return document.html || HtmlDataUrlSupport.isDataUrl(document.pageUrl);
        }

        /** The setUrl() request that was the latest one when the load began. */
        int getRequest() {
            return request;
        }

        private boolean isStarted() {
            return startOrder > 0;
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
    // Documents with an ambiguous commit that a reload or the history may return to.
    private final List<Document> committedDocuments = new ArrayList<>();
    // The document of the latest commit. It stays the current one until there is evidence of another.
    private Document current = null;
    // What getUrl() reported at the latest commit, or null once it changed. Until then it says nothing about newer navigations,
    // because it may still lag behind.
    private String liveUrlAtCommit = null;
    // Whether getUrl() reported the current document at its commit or since. Until then a change may be it catching up with
    // earlier navigations.
    private boolean liveUrlCaughtUp = false;
    private int starts = 0;
    private int latestBlankStart = 0;

    void addUrl(String url, int request) {
        pendingLoads.add(new Load(new Document(url, commitKey(url), url, false), request, false));
    }

    /** baseUrl and historyUrl are empty for about:blank. historyUrl is null if the load has none. */
    void addHtml(String baseUrl, String mimeType, String historyUrl, int request) {
        String commitKey = commitKey(HtmlDataUrlSupport.historyUrlOfHtml(mimeType));
        pendingLoads.add(new Load(new Document(baseUrl, commitKey, historyUrl, true), request, false));
    }

    void recordStart(String url, String liveUrl) {
        observeLiveUrl(liveUrl);
        starts++;
        String usable = CapgoInAppBrowserPlugin.usableUrl(url);
        if (usable.isEmpty()) {
            latestBlankStart = starts;
        }
        String key = commitKey(usable);
        Load load = select(
            liveUrl,
            (candidate) ->
                !candidate.isReturn &&
                !candidate.isStarted() &&
                (candidate.document.isStartedBy(usable) || candidate.document.commitKey.equals(key))
        );
        if (load == null) {
            load = select(liveUrl, (candidate) -> !candidate.isReturn && candidate.doubtful && candidate.document.isStartedBy(usable));
        }
        if (load != null) {
            load.startOrder = starts;
            // Its data: URL alone does not tell it apart from other HTML.
            load.doubtful &= !load.document.isStartedBy(usable);
        }
        for (Document document : committedDocuments) {
            if (document.isStartedBy(usable)) {
                addReturn(document);
            }
        }
    }

    /** The start may belong to a return to this document, unless a pending load of the same one explains it. */
    private void addReturn(Document document) {
        pendingLoads.removeIf((load) -> load.isReturn && load.document == document);
        for (Load load : pendingLoads) {
            if (load.isStarted() && !load.doubtful && load.document.isSameDocument(document)) {
                return;
            }
        }
        Load load = new Load(document, 0, true);
        load.startOrder = starts;
        pendingLoads.add(load);
    }

    /**
     * To be called once per commit of a usable URL. latestNavigationUrl is the canonical URL of the latest navigation that did
     * not commit yet.
     */
    Commit recordCommit(String reportedUrl, String liveUrl, String latestNavigationUrl) {
        observeLiveUrl(liveUrl);
        String key = commitKey(reportedUrl);
        Load load = select(
            liveUrl,
            // An earlier load that may have been canceled needs evidence that it is the one.
            (candidate) ->
                candidate.document.commitKey.equals(key) &&
                !mayRepeatCurrentCommit(candidate, liveUrl) &&
                (!candidate.doubtful || (candidate.isStarted() && candidate.document.isLive(liveUrl)))
        );
        return recordCommit(
            load,
            load != null ? load.document : documentWithoutLoad(reportedUrl, key, liveUrl),
            reportedUrl,
            liveUrl,
            latestNavigationUrl
        );
    }

    /**
     * HTML on about:blank may commit as about:blank, like any blank page, so only its own start tells about it. Returns null
     * without one.
     */
    Commit recordBlankHtmlCommit(String liveUrl, String latestNavigationUrl) {
        observeLiveUrl(liveUrl);
        Load load = liveUrl.isEmpty()
            ? select(liveUrl, (candidate) -> candidate.document.isBlankHtml() && candidate.isStarted() && candidate.document != current)
            : null;
        return load != null ? recordCommit(load, load.document, load.document.commitKey, liveUrl, latestNavigationUrl) : null;
    }

    private Commit recordCommit(Load load, Document document, String reportedUrl, String liveUrl, String latestNavigationUrl) {
        String pageUrl = document.committedUrl(reportedUrl);
        if (load != null) {
            // Navigations commit in order, so returns that started earlier were canceled.
            forgetReturnsUntil(load.startOrder);
        }
        if (load != null && !load.isReturn) {
            pendingLoads.subList(0, pendingLoads.indexOf(load) + 1).clear();
            if (document.isAmbiguous()) {
                remember(document);
            }
        } else if (isLatestNavigation(load, pageUrl, latestNavigationUrl)) {
            // A link, a redirect or the history, none of which say whether they are newer than the pending loads.
            // Only HTML needs its load later, to know its page.
            pendingLoads.removeIf((pending) -> pending.isReturn || !pending.isHtml());
            for (Load pending : pendingLoads) {
                pending.doubtful = true;
            }
        }
        for (Load pending : pendingLoads) {
            pending.survivedCommit = true;
        }
        if (document != current) {
            // A document that is only known from its commit was told apart by a blank live URL.
            liveUrlCaughtUp = document.isLive(liveUrl) || (load == null && liveUrl.isEmpty());
        }
        current = document;
        liveUrlAtCommit = liveUrl;
        return new Commit(pageUrl, load != null && !load.isReturn ? load : null);
    }

    /** about:blank committed, so nothing that started before it will. It may be a late callback, so the document stays. */
    void recordBlankCommit(String liveUrl) {
        observeLiveUrl(liveUrl);
        liveUrlCaughtUp |= liveUrl.isEmpty();
        forgetReturnsUntil(latestBlankStart);
    }

    /** An explicit about:blank committed, which canceled the loads of earlier requests. */
    void forgetLoadsBefore(int request) {
        pendingLoads.removeIf((load) -> load.request < request);
    }

    private void observeLiveUrl(String liveUrl) {
        if (!liveUrl.equals(liveUrlAtCommit)) {
            liveUrlAtCommit = null;
        }
        liveUrlCaughtUp |= current != null && current.isLive(liveUrl);
    }

    /**
     * Whether the commit may just as well be another one of the current document. That is so for a load that was already
     * pending when that document committed, until its start or the live URL tells about it.
     */
    private boolean mayRepeatCurrentCommit(Load load, String liveUrl) {
        if (!load.survivedCommit || load.isStarted() || !current.commitKey.equals(load.document.commitKey)) {
            return false;
        }
        boolean isLiveUrlEvidence = liveUrlCaughtUp && !liveUrl.equals(liveUrlAtCommit) && !current.isLive(liveUrl);
        return !isLiveUrlEvidence || !load.document.isLive(liveUrl);
    }

    private void forgetReturnsUntil(int startOrder) {
        pendingLoads.removeIf((load) -> load.isReturn && load.startOrder <= startOrder);
    }

    private void remember(Document document) {
        committedDocuments.removeIf(document::isSameDocument);
        committedDocuments.add(document);
    }

    private static boolean isLatestNavigation(Load load, String pageUrl, String latestNavigationUrl) {
        // HTML on about:blank starts as about:blank, for which there is no navigation URL.
        String startedUrl = load != null ? load.document.pageUrl : pageUrl;
        return BundledAssetSupport.canonicalHistoryUrl(startedUrl).equals(latestNavigationUrl);
    }

    /** Without a load or a start, this is a navigation within the current document, or one that only the live URL tells about. */
    private Document documentWithoutLoad(String reportedUrl, String key, String liveUrl) {
        boolean isCurrentKey = current != null && current.commitKey.equals(key);
        // While getUrl() lags behind the current document, a change of it says nothing about a newer navigation.
        if (isCurrentKey && (!liveUrlCaughtUp || liveUrl.equals(liveUrlAtCommit) || current.isLive(liveUrl))) {
            return current;
        }
        for (Document document : committedDocuments) {
            if (document.commitKey.equals(key) && isSameUrl(document.pageUrl, liveUrl)) {
                return document;
            }
        }
        // Any other live URL belongs to a navigation that did not commit. A blank one, or the data: URL, may be this commit's.
        if (isCurrentKey && !liveUrl.isEmpty() && !isSameUrl(reportedUrl, liveUrl)) {
            return current;
        }
        return new Document(reportedUrl, key, reportedUrl, false);
    }

    /**
     * A live URL that changed since the latest commit is the best evidence, then a reported start. Otherwise the latest load
     * wins, because each load cancels the ones before it.
     */
    private Load select(String liveUrl, Predicate<Load> matches) {
        boolean isLiveUrlNew = !liveUrl.equals(liveUrlAtCommit);
        Load best = null;
        int bestScore = -1;
        for (Load load : pendingLoads) {
            if (!matches.test(load)) {
                continue;
            }
            int score = (isLiveUrlNew && load.document.isLive(liveUrl) ? 2 : 0) + (load.isStarted() ? 1 : 0);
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

    private static String commitKey(String url) {
        String canonical = BundledAssetSupport.canonicalHistoryUrl(url);
        return HtmlDataUrlSupport.isDataUrlWithoutContent(canonical) ? canonical.toLowerCase(Locale.ROOT) : canonical;
    }
}
