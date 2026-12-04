package ind.ec.comic.webdav;

import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import ind.ec.comic.config.ComicProperties;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Read-only WebDAV endpoint for existing archive clients. */
@Component
public class WebDavServer {
    private static final Logger log = LoggerFactory.getLogger(WebDavServer.class);
    private static final String REALM = "Default realm";
    private static final String ALLOW = "OPTIONS, GET, HEAD, PROPFIND";
    private static final Pattern DIGEST_PAIR = Pattern.compile("([A-Za-z0-9_-]+)=(?:\"([^\"]*)\"|([^,\\s]+))");
    private static final DateTimeFormatter HTTP_DATE = DateTimeFormatter.RFC_1123_DATE_TIME.withZone(ZoneOffset.UTC);
    private static final SecureRandom RANDOM = new SecureRandom();

    private final ComicProperties comicProperties;
    private final boolean enabled;
    private final int port;
    private final String username;
    private final String password;
    private final String zipsPath;
    private final byte[] nonceSecret = new byte[32];
    private volatile HttpServer server;
    private volatile ExecutorService executor;
    private volatile Map<String, Path> shares = Map.of();

    public WebDavServer(ComicProperties comicProperties,
                        @Value("${webdav.enabled:true}") boolean enabled,
                        @Value("${webdav.port:2000}") int port,
                        @Value("${webdav.username:test}") String username,
                        @Value("${webdav.password:test}") String password,
                        @Value("${webdav.zips-path:}") String zipsPath) {
        this.comicProperties = comicProperties;
        this.enabled = enabled;
        this.port = port;
        this.username = username;
        this.password = password;
        this.zipsPath = zipsPath;
        RANDOM.nextBytes(nonceSecret);
    }

    @PostConstruct
    public void start() {
        if (!enabled) {
            log.info("WebDAV is disabled");
            return;
        }
        try {
            Path zipRoot = (zipsPath == null || zipsPath.isBlank()
                    ? Path.of(comicProperties.getWorkspace()).resolve("zips")
                    : Path.of(zipsPath)).toAbsolutePath().normalize();
            Files.createDirectories(zipRoot);
            Map<String, Path> configured = new LinkedHashMap<>();
            configured.put("Comic", zipRoot.toRealPath());
            shares = Map.copyOf(configured);
            server = HttpServer.create(new InetSocketAddress(port), 0);
            server.createContext("/", this::handle);
            executor = Executors.newFixedThreadPool(4, runnable -> {
                Thread thread = new Thread(runnable, "comic-webdav");
                thread.setDaemon(true);
                return thread;
            });
            server.setExecutor(executor);
            server.start();
            log.info("Read-only WebDAV started on port {} with shares {}", port, shares.keySet());
        } catch (IOException | RuntimeException e) {
            log.error("Could not start WebDAV on port {}. Check whether the port is available.", port, e);
            stop();
        }
    }

    @PreDestroy
    public void stop() {
        HttpServer activeServer = server;
        server = null;
        if (activeServer != null) activeServer.stop(0);
        ExecutorService activeExecutor = executor;
        executor = null;
        if (activeExecutor != null) activeExecutor.shutdownNow();
    }

    private void handle(HttpExchange exchange) {
        try {
            if (!authorized(exchange)) {
                challenge(exchange);
                return;
            }
            String method = exchange.getRequestMethod().toUpperCase(java.util.Locale.ROOT);
            if (method.equals("OPTIONS")) {
                Headers headers = exchange.getResponseHeaders();
                headers.set("DAV", "1");
                headers.set("Allow", ALLOW);
                headers.set("MS-Author-Via", "DAV");
                exchange.sendResponseHeaders(200, -1);
                return;
            }
            ShareTarget target = resolve(exchange.getRequestURI().getPath());
            if (target == null) {
                exchange.sendResponseHeaders(404, -1);
                return;
            }
            if (method.equals("PROPFIND")) {
                propfind(exchange, target);
            } else if (method.equals("GET") || method.equals("HEAD")) {
                download(exchange, target, method.equals("HEAD"));
            } else {
                exchange.getResponseHeaders().set("Allow", ALLOW);
                exchange.sendResponseHeaders(405, -1);
            }
        } catch (SecurityException e) {
            respond(exchange, 403, "Forbidden");
        } catch (IOException e) {
            log.debug("WebDAV request failed: {}", e.getMessage());
            respond(exchange, 500, "Unable to serve WebDAV request");
        } finally {
            exchange.close();
        }
    }

    private ShareTarget resolve(String requestPath) throws IOException {
        for (var share : shares.entrySet()) {
            String prefix = "/" + share.getKey();
            if (!requestPath.equals(prefix) && !requestPath.startsWith(prefix + "/")) continue;
            String relative = requestPath.substring(prefix.length());
            while (relative.startsWith("/")) relative = relative.substring(1);
            Path root = share.getValue().toRealPath();
            Path requested = root.resolve(relative).normalize();
            if (!requested.startsWith(root)) throw new SecurityException("Path escaped share root");
            if (!Files.exists(requested, LinkOption.NOFOLLOW_LINKS)) return null;
            Path real = requested.toRealPath();
            if (!real.startsWith(root)) throw new SecurityException("Symlink escaped share root");
            return new ShareTarget(share.getKey(), root, real);
        }
        return null;
    }

    private void download(HttpExchange exchange, ShareTarget target, boolean head) throws IOException {
        if (!Files.isRegularFile(target.path())) {
            exchange.sendResponseHeaders(Files.isDirectory(target.path()) ? 405 : 404, -1);
            return;
        }
        long length = Files.size(target.path());
        Headers headers = exchange.getResponseHeaders();
        headers.set("Content-Type", contentType(target.path()));
        headers.set("Content-Length", Long.toString(length));
        headers.set("Content-Disposition", "attachment; filename=\"" + target.path().getFileName().toString().replace("\"", "") + "\"");
        if (head) {
            exchange.sendResponseHeaders(200, -1);
            return;
        }
        exchange.sendResponseHeaders(200, length);
        try (var input = Files.newInputStream(target.path()); var output = exchange.getResponseBody()) {
            input.transferTo(output);
        }
    }

    private void propfind(HttpExchange exchange, ShareTarget target) throws IOException {
        if (!Files.exists(target.path())) {
            exchange.sendResponseHeaders(404, -1);
            return;
        }
        String depth = exchange.getRequestHeaders().getFirst("Depth");
        if (depth == null || depth.isBlank()) depth = "infinity";
        List<Path> entries = new ArrayList<>();
        entries.add(target.path());
        if (Files.isDirectory(target.path()) && !depth.equals("0")) {
            int maxDepth = depth.equalsIgnoreCase("1") ? 1 : Integer.MAX_VALUE;
            try (var walk = Files.walk(target.path(), maxDepth)) {
                walk.skip(1).forEach(entries::add);
            }
        }
        StringBuilder xml = new StringBuilder("<?xml version=\"1.0\" encoding=\"utf-8\"?><d:multistatus xmlns:d=\"DAV:\">");
        for (Path entry : entries) appendResponse(xml, target.share(), target.root(), entry);
        xml.append("</d:multistatus>");
        byte[] bytes = xml.toString().getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("DAV", "1");
        exchange.getResponseHeaders().set("Content-Type", "application/xml; charset=utf-8");
        exchange.sendResponseHeaders(207, bytes.length);
        try (var output = exchange.getResponseBody()) { output.write(bytes); }
    }

    private void appendResponse(StringBuilder xml, String share, Path root, Path entry) throws IOException {
        boolean directory = Files.isDirectory(entry);
        String relative = root.relativize(entry).toString();
        String href = "/" + share + (relative.isEmpty() ? "/" : "/" + encodePath(relative));
        if (directory && !href.endsWith("/")) href += "/";
        String displayName = relative.isEmpty() ? share : entry.getFileName().toString();
        String modified = HTTP_DATE.format(Files.getLastModifiedTime(entry).toInstant());
        xml.append("<d:response><d:href>").append(xmlEscape(href)).append("</d:href><d:propstat><d:prop>")
                .append("<d:displayname>").append(xmlEscape(displayName)).append("</d:displayname><d:resourcetype>");
        if (directory) xml.append("<d:collection/>");
        xml.append("</d:resourcetype><d:getlastmodified>").append(modified).append("</d:getlastmodified>");
        if (!directory) xml.append("<d:getcontentlength>").append(Files.size(entry)).append("</d:getcontentlength><d:getcontenttype>")
                .append(contentType(entry)).append("</d:getcontenttype>");
        xml.append("</d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response>");
    }

    private boolean authorized(HttpExchange exchange) {
        String header = exchange.getRequestHeaders().getFirst("Authorization");
        if (header == null || !header.startsWith("Digest ")) return false;
        Map<String, String> values = parseDigest(header.substring(7));
        String user = values.get("username"), realm = values.get("realm"), nonce = values.get("nonce");
        String uri = values.get("uri"), response = values.get("response"), qop = values.get("qop");
        String nc = values.get("nc"), cnonce = values.get("cnonce");
        if (!username.equals(user) || !REALM.equals(realm) || nonce == null || uri == null || response == null
                || !"auth".equalsIgnoreCase(qop) || nc == null || cnonce == null
                || !exchange.getRequestURI().toString().equals(uri) || !validNonce(nonce)
                || !opaque().equals(values.get("opaque"))) return false;
        String ha1 = md5(username + ":" + REALM + ":" + password);
        String ha2 = md5(exchange.getRequestMethod() + ":" + uri);
        String expected = md5(ha1 + ":" + nonce + ":" + nc + ":" + cnonce + ":" + qop + ":" + ha2);
        return MessageDigest.isEqual(expected.getBytes(StandardCharsets.US_ASCII), response.toLowerCase(java.util.Locale.ROOT).getBytes(StandardCharsets.US_ASCII));
    }

    private Map<String, String> parseDigest(String header) {
        Map<String, String> values = new LinkedHashMap<>();
        Matcher matcher = DIGEST_PAIR.matcher(header);
        while (matcher.find()) values.put(matcher.group(1), matcher.group(2) != null ? matcher.group(2) : matcher.group(3));
        return values;
    }

    private void challenge(HttpExchange exchange) throws IOException {
        String nonce = createNonce();
        exchange.getResponseHeaders().set("WWW-Authenticate", "Digest realm=\"" + REALM + "\", nonce=\"" + nonce
                + "\", opaque=\"" + opaque() + "\", qop=\"auth\", algorithm=MD5");
        exchange.getResponseHeaders().set("DAV", "1");
        exchange.sendResponseHeaders(401, -1);
    }

    private String createNonce() {
        byte[] random = new byte[18];
        RANDOM.nextBytes(random);
        String payload = Instant.now().toEpochMilli() + ":" + Base64.getUrlEncoder().withoutPadding().encodeToString(random);
        return payload + ":" + hmac(payload);
    }

    private boolean validNonce(String nonce) {
        String[] parts = nonce.split(":", 3);
        if (parts.length != 3) return false;
        try {
            long issuedAt = Long.parseLong(parts[0]);
            long age = Instant.now().toEpochMilli() - issuedAt;
            return age >= 0 && age <= 300_000 && MessageDigest.isEqual(hmac(parts[0] + ":" + parts[1]).getBytes(StandardCharsets.US_ASCII), parts[2].getBytes(StandardCharsets.US_ASCII));
        } catch (NumberFormatException e) { return false; }
    }

    private String hmac(String value) {
        try {
            var mac = javax.crypto.Mac.getInstance("HmacSHA256");
            mac.init(new javax.crypto.spec.SecretKeySpec(nonceSecret, "HmacSHA256"));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(mac.doFinal(value.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.GeneralSecurityException e) { throw new IllegalStateException(e); }
    }

    private String opaque() { return md5(REALM); }
    private String md5(String value) {
        try {
            byte[] bytes = MessageDigest.getInstance("MD5").digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder result = new StringBuilder(bytes.length * 2);
            for (byte b : bytes) result.append(String.format("%02x", b & 0xff));
            return result.toString();
        } catch (java.security.NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }

    private String encodePath(String path) {
        return java.util.Arrays.stream(path.replace('\\', '/').split("/"))
                .map(segment -> URLEncoder.encode(segment, StandardCharsets.UTF_8).replace("+", "%20"))
                .collect(java.util.stream.Collectors.joining("/"));
    }

    private String contentType(Path path) {
        if (path.getFileName().toString().toLowerCase(java.util.Locale.ROOT).endsWith(".zip")) return "application/zip";
        return "application/octet-stream";
    }

    private String xmlEscape(String value) {
        return value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;").replace("'", "&apos;");
    }

    private void respond(HttpExchange exchange, int status, String message) {
        try {
            byte[] bytes = message.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "text/plain; charset=utf-8");
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
        } catch (IOException ignored) { }
    }

    private record ShareTarget(String share, Path root, Path path) {}
}
