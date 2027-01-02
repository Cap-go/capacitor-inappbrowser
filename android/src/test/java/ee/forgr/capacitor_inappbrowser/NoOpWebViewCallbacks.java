package ee.forgr.capacitor_inappbrowser;

import com.getcapacitor.JSObject;

abstract class NoOpWebViewCallbacks implements WebViewCallbacks {

    @Override
    public void urlChangeEvent(String url) {}

    @Override
    public void closeEvent(String url) {}

    @Override
    public void hideEvent(String url, JSObject screenshot) {}

    @Override
    public void pageLoaded() {}

    @Override
    public void pageLoadStart() {}

    @Override
    public void pageLoadProgress(double progress) {}

    @Override
    public void pageLoadError() {}

    @Override
    public void customSchemeIntercepted(String url, boolean opened) {}

    @Override
    public void deepLinkPrevented(String url) {}

    @Override
    public void javascriptCallback(String message) {}

    @Override
    public void consoleMessage(String level, String message, String source, Integer line, Integer column) {}

    @Override
    public void buttonNearDoneClicked() {}

    @Override
    public void confirmBtnClicked(String url) {}

    @Override
    public void screenshotTaken(JSObject screenshot) {}

    @Override
    public void downloadStarted(String downloadId, String sourceUrl) {}

    @Override
    public void downloadProgress(String downloadId, long bytesReceived, long bytesExpected, String fileName) {}

    @Override
    public void downloadCancelled(String downloadId, String sourceUrl) {}

    @Override
    public void downloadCompleted(
        String downloadId,
        String sourceUrl,
        String fileName,
        String mimeType,
        String path,
        String localUrl,
        String handledBy
    ) {}

    @Override
    public void downloadFailed(String downloadId, String sourceUrl, String fileName, String mimeType, String error) {}

    @Override
    public void proxyRequestEvent(
        String requestId,
        String phase,
        String url,
        String method,
        String headersJson,
        String body,
        Integer status,
        String responseHeadersJson,
        String responseBody,
        String webviewId
    ) {}
}
