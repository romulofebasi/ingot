package br.com.febasi.ingot.prebuilt;

import br.com.febasi.ingot.IngotException;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Release assets of public GitHub repositories (ADR-0027 rule 6): for a source
 * {@code https://github.com/<owner>/<repo>[.git]}, the asset is
 * {@code <base>/<owner>/<repo>/releases/download/<tag>/<asset>}. Requests are anonymous: no
 * credential is read, sent or logged. Redirects are followed by hand, at most
 * {@value #MAX_REDIRECTS}, and only to {@code https} URLs or back to the base's own origin.
 */
public final class GitHubReleases implements ReleaseAssets {
    private static final Pattern SOURCE = Pattern.compile(
            "https://github\\.com/([A-Za-z0-9][A-Za-z0-9-]{0,38})/([A-Za-z0-9._-]{1,100}?)(?:\\.git)?");
    private static final Pattern ASSET = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._+-]{0,250}");
    static final int MAX_REDIRECTS = 5;

    private final URI base;
    private final Duration timeout;
    private final HttpClient client;

    /** Public github.com. */
    public GitHubReleases() {
        this(URI.create("https://github.com"), Duration.ofSeconds(60));
    }

    /**
     * Assets served under {@code base} with GitHub's layout, such as a local server in tests.
     *
     * @param timeout for connecting and for each response
     */
    public GitHubReleases(URI base, Duration timeout) {
        this.base = URI.create(base.toString().replaceAll("/+$", ""));
        this.timeout = timeout;
        this.client = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).connectTimeout(timeout).build();
    }

    @Override
    public Optional<byte[]> fetch(String source, String tag, String asset, long maxBytes) {
        Matcher m = SOURCE.matcher(source);
        if (!m.matches() || m.group(2).equals(".") || m.group(2).equals("..")) {
            return Optional.empty();
        }
        if (!ASSET.matcher(asset).matches() || tag.isEmpty() || tag.startsWith("/") || tag.contains("..")) {
            throw new IllegalArgumentException("not an asset of a release: " + tag + " " + asset);
        }
        URI uri = URI.create(base + "/" + m.group(1) + "/" + m.group(2) + "/releases/download/" + encode(tag) + "/" + asset);
        String where = "the asset " + asset + " of " + m.group(1) + "/" + m.group(2) + " " + tag;
        for (int hop = 0; hop <= MAX_REDIRECTS; hop++) {
            HttpResponse<InputStream> r = send(uri, where);
            int status = r.statusCode();
            if (status == 200) {
                return read(r, maxBytes, where);
            }
            close(r);
            if (status == 404 || status == 410) {
                return Optional.empty();
            }
            if (status == 301 || status == 302 || status == 303 || status == 307 || status == 308) {
                String location = r.headers().firstValue("location").orElseThrow(
                        () -> new IngotException("the host answered " + status + " without a location for " + where));
                URI next = uri.resolve(location);
                if (!"https".equals(next.getScheme()) && !sameOrigin(next, base)) {
                    throw new IngotException("the host redirected " + where + " to a URL that is not https; it is not followed");
                }
                uri = next;
                continue;
            }
            throw new IngotException("the host answered " + status + " for " + where);
        }
        throw new IngotException("the host redirected " + where + " more than " + MAX_REDIRECTS + " times");
    }

    private HttpResponse<InputStream> send(URI uri, String where) {
        HttpRequest request = HttpRequest.newBuilder(uri).timeout(timeout).header("User-Agent", "ingot")
                .header("Accept", "application/octet-stream").GET().build();
        try {
            return client.send(request, HttpResponse.BodyHandlers.ofInputStream());
        } catch (IOException e) {
            throw new IngotException("cannot download " + where + ": " + e.getMessage(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IngotException("interrupted while downloading " + where, e);
        }
    }

    private static Optional<byte[]> read(HttpResponse<InputStream> r, long maxBytes, String where) {
        long declared = r.headers().firstValueAsLong("content-length").orElse(-1);
        if (declared > maxBytes) {
            close(r);
            return Optional.empty();
        }
        try (InputStream in = r.body()) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[65536];
            long total = 0;
            for (int n = in.read(buffer); n >= 0; n = in.read(buffer)) {
                total += n;
                if (total > maxBytes) {
                    return Optional.empty();
                }
                out.write(buffer, 0, n);
            }
            return Optional.of(out.toByteArray());
        } catch (IOException e) {
            throw new IngotException("cannot download " + where + ": " + e.getMessage(), e);
        }
    }

    private static void close(HttpResponse<InputStream> r) {
        try {
            r.body().close();
        } catch (IOException e) {
            // Nothing was read from it.
        }
    }

    private static boolean sameOrigin(URI a, URI b) {
        return a.getScheme() != null && a.getScheme().equals(b.getScheme()) && a.getHost() != null && a.getHost().equals(b.getHost())
                && a.getPort() == b.getPort();
    }

    /** Percent-encodes a tag for a URL path, keeping the slashes of a subdirectory package's tag (ADR-0016). */
    static String encode(String tag) {
        StringBuilder sb = new StringBuilder();
        for (byte b : tag.getBytes(StandardCharsets.UTF_8)) {
            int c = b & 0xff;
            if ((c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '-' || c == '.' || c == '_'
                    || c == '~' || c == '/') {
                sb.append((char) c);
            } else {
                sb.append('%').append(String.format(Locale.ROOT, "%02X", c));
            }
        }
        return sb.toString();
    }
}
