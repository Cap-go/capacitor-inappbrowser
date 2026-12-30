package android.webkit;

// WebResourceError has a package-private constructor in the Android SDK.
public final class TestWebResourceError extends WebResourceError {

    @Override
    public CharSequence getDescription() {
        return "Page load timed out";
    }

    @Override
    public int getErrorCode() {
        return WebViewClient.ERROR_TIMEOUT;
    }
}
