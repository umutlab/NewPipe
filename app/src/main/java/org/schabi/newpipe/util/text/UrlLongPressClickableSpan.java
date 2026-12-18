package org.schabi.newpipe.util.text;

import android.content.Context;
import android.net.Uri;
import android.view.View;

import androidx.annotation.NonNull;

import org.schabi.newpipe.util.external_communication.ShareUtils;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

final class UrlLongPressClickableSpan extends LongPressClickableSpan {

    @NonNull
    private final Context context;
    @NonNull
    private final String url;

    UrlLongPressClickableSpan(@NonNull final Context context,
                              @NonNull final String url) {
        this.context = context;
        this.url = url;
    }

    // UMTTUBE security: links come from untrusted descriptions/comments written by any uploader.
    // Only these schemes may be handed to ACTION_VIEW; e.g. file:// crashes the app
    // (FileUriExposedException) and other schemes may trigger unexpected app components.
    private static final Set<String> ALLOWED_SCHEMES = Collections.unmodifiableSet(
            new HashSet<>(Arrays.asList("http", "https", "mailto", "tel", "geo", "market")));

    static boolean isAllowedScheme(@NonNull final String url) {
        final String scheme = Uri.parse(url.trim()).getScheme();
        return scheme != null && ALLOWED_SCHEMES.contains(scheme.toLowerCase(Locale.ROOT));
    }

    @Override
    public void onClick(@NonNull final View view) {
        if (!InternalUrlsHandler.handleUrlDescriptionTimestamp(context, url)) {
            if (isAllowedScheme(url)) {
                // open exactly what was checked (isAllowedScheme trims the url)
                ShareUtils.openUrlInApp(context, url.trim());
            } else {
                // do not open it, but still let the user see/copy it
                ShareUtils.copyToClipboard(context, url);
            }
        }
    }

    @Override
    public void onLongClick(@NonNull final View view) {
        ShareUtils.copyToClipboard(context, url);
    }
}
