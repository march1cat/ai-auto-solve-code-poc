package ind.ec.comic.service;

import ind.ec.comic.config.ComicProperties;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.*;
import java.net.URI;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import java.util.regex.Matcher;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.springframework.stereotype.Service;

@Service
public class ComicService {
    @FunctionalInterface
    public interface ProgressReporter {
        void update(int current, int total, String message);
    }
    private static final ProgressReporter NO_PROGRESS = (current, total, message) -> { };
    private static final Pattern CODE = Pattern.compile("[A-Za-z0-9_-]{1,80}");
    private static final List<ReaderRecordLayout> READER_RECORD_LAYOUTS = List.of(
            new ReaderRecordLayout(0, 40, 42, 44), // image, pages, host, chapter
            new ReaderRecordLayout(2, 42, 0, 44),  // host, image, pages, chapter
            new ReaderRecordLayout(0, 42, 44, 40), // image, chapter, pages, host
            new ReaderRecordLayout(6, 0, 2, 4), // current reader: image, pages, host, chapter
            new ReaderRecordLayout(6, 4, 0, 2), // current reader: image, host, chapter, pages
            // Legacy reader variant using pages, host, image, chapter ordering.
            // Without this layout, chapter 1 is found but rejected as "Invalid chapter data";
            // check for this record order first when that error appears again.
            new ReaderRecordLayout(4, 0, 2, 44),
            new ReaderRecordLayout(2, 42, 44, 0)
    );
    private final Path root, books, storage, zips, errors;
    private final ComicProperties properties;
    private final ObjectMapper mapper;
    private final HttpClient http;
    private final Map<String, DownloadProgress> downloadProgress = new ConcurrentHashMap<>();

    public ComicService(ComicProperties properties, ObjectMapper mapper) throws IOException {
        this.properties = properties;
        this.mapper = mapper;
        root = Path.of(properties.getWorkspace()).toAbsolutePath().normalize();
        books = Files.createDirectories(root.resolve("books"));
        storage = Files.createDirectories(root.resolve("storage"));
        zips = Files.createDirectories(root.resolve("zips"));
        errors = Files.createDirectories(root.resolve("error"));
        http = HttpClient.newBuilder().connectTimeout(properties.getSource().getTimeout()).followRedirects(HttpClient.Redirect.NORMAL).build();
    }

    public Map<String,Object> parse(String code) {
        return parse(code, NO_PROGRESS);
    }

    public Map<String,Object> parse(String code, ProgressReporter progress) {
        Path book = bookDir(code);
        try {
            Files.createDirectories(book);
            String url = properties.getSource().getBookUrl().replace("{bookCode}", code);
            Document doc = getPage(url);
            String title = firstText(doc, properties.getSource().getTitleSelector());
            if (title.isBlank()) {
                Element titleElement = doc.selectFirst(properties.getSource().getTitleSelector());
                if (titleElement != null) title = titleElement.attr("content").trim();
            }
            String metadataTitle = title.isBlank() ? code : title;
            Path meta = book.resolve("meta.txt");
            if (!Files.exists(meta)) Files.writeString(meta, "{\"name\":" + json(metadataTitle) + "}\r\n", StandardCharsets.UTF_8);
            var links = doc.select(properties.getSource().getChapterSelector());
            if (links.isEmpty()) throw new IllegalStateException("No chapter links found; review comic.source.chapter-selector and the source page response");
            int created = 0, chapterNumber = 0, volumeNumber = 0, processed = 0;
            List<ChapterInfo> chapterInfo = new ArrayList<>();
            int total = links.size();
            progress.update(0, total, "正在整理章節清單");
            for (Element link : links) {
                checkInterrupted();
                processed++;
                String chapterTitle = link.text().replaceAll("\\s+", " ").trim();
                boolean volume = link.hasClass("Vol");
                String chapterId = volume
                        ? String.format(Locale.ROOT, "vol-%04d", ++volumeNumber)
                        : String.format(Locale.ROOT, "%04d", ++chapterNumber);
                Path chapterFile = book.resolve(chapterId + ".txt");
                if (chapterTitle.isBlank()) {
                    progress.update(processed, total, "略過空白章節");
                    continue;
                }
                String chapterCode = chapterCode(link);
                if (chapterCode.isBlank()) {
                    progress.update(processed, total, "略過缺少來源代碼的章節");
                    continue;
                }
                chapterInfo.add(new ChapterInfo(chapterId, chapterTitle, chapterCode));
                if (Files.exists(chapterFile)) {
                    updateChapterHeader(chapterFile, chapterTitle);
                    progress.update(processed, total, "已存在：" + chapterTitle);
                    continue;
                }
                List<String> images = parseChapter(readerUrls(code, chapterCode), code, chapterCode, url);
                StringBuilder lines = new StringBuilder("# ").append(chapterTitle).append("\r\n");
                for (int i = 0; i < images.size(); i++) lines.append(i + 1).append(',').append(images.get(i)).append("\r\n");
                Files.writeString(chapterFile, lines, StandardCharsets.UTF_8);
                created++;
                progress.update(processed, total, "已解析：" + chapterTitle);
                delay();
            }
            mapper.writerWithDefaultPrettyPrinter().writeValue(book.resolve("chapters.json").toFile(), chapterInfo);
            return Map.of("bookCode", code, "title", title, "chapterLinks", links.size(), "chaptersCreated", created, "metadataDirectory", book.toString());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Could not parse book " + code + ": " + e.getMessage(), e);
        } catch (IOException e) {
            throw new IllegalStateException("Could not parse book " + code + ": " + e.getMessage(), e);
        }
    }

    public Map<String,Object> chapterImageUrls(String code, String chapterCode) {
        bookDir(code);
        if (!chapterCode.matches("[0-9]+[A-Za-z]?")) throw new IllegalArgumentException("Invalid chapter code");
        String bookUrl = properties.getSource().getBookUrl().replace("{bookCode}", code);
        try {
            List<String> images = parseChapter(readerUrls(code, chapterCode), code, chapterCode, bookUrl);
            return Map.of("bookCode", code, "chapterCode", chapterCode, "pageCount", images.size(), "imageUrls", images);
        } catch (IOException e) {
            throw new IllegalStateException("Could not read chapter " + chapterCode + ": " + e.getMessage(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while reading chapter " + chapterCode, e);
        }
    }

    private List<String> parseChapter(List<String> urls, String bookCode, String chapterCode, String referer) throws IOException, InterruptedException {
        List<String> failures = new ArrayList<>();
        for (String url : urls) {
            try {
                return parseChapterFromUrl(url, bookCode, chapterCode, referer);
            } catch (IOException | SourceUnavailableException e) {
                failures.add(url + " -> " + e.getMessage());
            }
        }
        throw new SourceUnavailableException("Reader endpoints failed for book " + bookCode + " chapter " + chapterCode
                + ": " + String.join("; ", failures));
    }

    private List<String> readerUrls(String bookCode, String chapterCode) {
        var urls = new LinkedHashSet<String>();
        for (String template : List.of(properties.getSource().getReaderUrl(),
                Objects.toString(properties.getSource().getReaderFallbackUrl(), ""))) {
            if (template == null || template.isBlank()) continue;
            urls.add(template.replace("{bookCode}", bookCode).replace("{chapterCode}", chapterCode));
        }
        if (urls.isEmpty()) throw new IllegalStateException("No reader URL is configured");
        return List.copyOf(urls);
    }

    private List<String> parseChapterFromUrl(String url, String bookCode, String chapterCode, String referer) throws IOException, InterruptedException {
        Document doc = getPage(url, referer);
        return parseChapterHtml(doc.html(), doc.title(), doc.location(), bookCode, chapterCode);
    }

    List<String> parseChapterHtml(String html, String responseTitleRaw, String location, String bookCode, String chapterCode) {
        boolean legacyNativeOffsetLayout = usesLegacyNativeReaderOffsets(html);
        boolean currentNativeOffsetLayout = usesCurrentNativeReaderOffsets(html);
        boolean alternativeNativeOffsetLayout = usesAlternativeNativeReaderOffsets(html);
        Matcher countMatcher = Pattern.compile("var\\s+chs\\s*=\\s*(\\d+)").matcher(html);
        Matcher idMatcher = Pattern.compile("var\\s+ti\\s*=\\s*(\\d+)").matcher(html);
        int count = countMatcher.find() ? Integer.parseInt(countMatcher.group(1)) : -1;
        String comicId = idMatcher.find() ? idMatcher.group(1) : "";
        String table = count > 0 ? extractChapterTable(html, count) : "";
        if (table.isBlank() || count <= 0 || comicId.isBlank()) {
            String responseTitle = responseTitleRaw == null || responseTitleRaw.isBlank() ? "(no title)" : responseTitleRaw;
            throw new SourceUnavailableException("Reader response for book " + bookCode + " chapter " + chapterCode
                    + " did not contain its chapter data (returned title: " + responseTitle + ", URL: " + location + ")");
        }
        if (!comicId.equals(bookCode)) throw new SourceUnavailableException("Reader response comic id " + comicId + " did not match " + bookCode);
        int entryIndex = -1, pageCount = -1;
        String imageCode = "", hostCode = "", chapter = "", part = "";
        boolean matchingChapterFound = false;
        String requested = chapterCode.toLowerCase(Locale.ROOT);
        String recordTable = table;
        List<ReaderRecordLayout> layoutOrder = READER_RECORD_LAYOUTS.stream()
                .sorted(Comparator.comparingInt((ReaderRecordLayout layout) -> {
                    int score = recordLayoutScore(recordTable, count, layout);
                    if (currentNativeOffsetLayout && layout.imageOffset() == 6) score += 100_000;
                    if (alternativeNativeOffsetLayout && layout.imageOffset() == 2 && layout.chapterOffset() == 0) score += 100_000;
                    if (legacyNativeOffsetLayout && layout.imageOffset() == 4 && layout.pageCountOffset() == 0
                            && layout.hostOffset() == 2 && layout.chapterOffset() == 44) score += 100_000;
                    return score;
                }).reversed())
                .toList();
        for (ReaderRecordLayout layout : layoutOrder) {
            for (int i = 0; i < count; i++) {
                int base = i * 47;
                if (base + 47 > table.length()) break;
                String recordPart = table.substring(base + 46, base + 47);
                String recordChapter = Integer.toString(decodePair(table.substring(base + layout.chapterOffset(), base + layout.chapterOffset() + 2)));
                String value = recordChapter + (!recordPart.equals("0") ? recordPart : "");
                if (!value.equalsIgnoreCase(requested)) continue;
                matchingChapterFound = true;
                int recordPageCount = decodePair(table.substring(base + layout.pageCountOffset(), base + layout.pageCountOffset() + 2));
                int recordHost = decodePair(table.substring(base + layout.hostOffset(), base + layout.hostOffset() + 2));
                String recordImageCode = table.substring(base + layout.imageOffset(), base + layout.imageOffset() + 40);
                // Host codes may decode to multiple digits (e.g. 2369);
                // the reader uses the first two decimal digits as the host/bucket pair.
                if (recordPageCount < 1 || recordPageCount > 500 || recordHost < 10 || recordHost > 9999
                        || !recordImageCode.matches("[A-Za-z0-9_]{40}")) continue;
                entryIndex = i;
                pageCount = recordPageCount;
                imageCode = recordImageCode;
                hostCode = Integer.toString(recordHost);
                chapter = recordChapter;
                part = recordPart;
                break;
            }
            if (entryIndex >= 0) break;
        }
        if (entryIndex < 0) {
            if (matchingChapterFound) throw new SourceUnavailableException("Invalid chapter data for chapter " + chapterCode);
            throw new SourceUnavailableException("Chapter " + chapterCode + " was not present in the reader chapter table");
        }
        if (!part.equals("0")) chapter += part;
        String domainPrefix = properties.getSource().getImageDomainPrefix();
        if (domainPrefix == null || domainPrefix.isBlank()) domainPrefix = ".";
        String domain = packedToken(table, 4) + hostCode.substring(0, 1) + domainPrefix
                + packedToken(table, 3) + packedToken(table, 2) + packedToken(table, 3);
        String bucket = hostCode.length() > 1 ? hostCode.substring(1, 2) : "";
        String extension = packedToken(table, 1);
        var images = new ArrayList<String>();
        for (int page = 1; page <= pageCount; page++) {
            int codeOffset = ((page - 1) / 10 % 10) + (((page - 1) % 10) * 3);
            String salt = imageCode.substring(codeOffset, codeOffset + 3);
            String label = page < 10 ? "00" + page : page < 100 ? "0" + page : Integer.toString(page);
            images.add("https://" + domain + "/" + bucket + "/" + bookCode + "/" + chapter + "/" + label + "_" + salt + "." + extension);
        }
        return images;
    }

    private String chapterCode(Element link) {
        String id = link.id();
        if (id.matches("c[0-9]+[A-Za-z]?")) return id.substring(1);
        Matcher matcher = Pattern.compile("cview\\(['\\\"]([^'\\\"]+)['\\\"]").matcher(link.attr("onclick"));
        if (!matcher.find()) return "";
        String file = matcher.group(1).substring(matcher.group(1).lastIndexOf('/') + 1);
        Matcher code = Pattern.compile("^[A-Za-z0-9_-]+-([0-9]+[A-Za-z]?)\\.html$").matcher(file);
        return code.find() ? code.group(1) : "";
    }

    private int decodePair(String pair) {
        String alphabet = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ";
        if (pair.length() != 2) return -1;
        int high = alphabet.indexOf(pair.charAt(0)), low = alphabet.indexOf(pair.charAt(1));
        // Match the reader's lc() decoder exactly: it still uses a valid first
        // character when the second character is not in the alphabet.
        if (pair.charAt(0) == 'Z') return 8000 + low;
        return high * 52 + low;
    }

    private boolean usesLegacyNativeReaderOffsets(String html) {
        return hasNativeReaderField(html, 0, ",\\s*2")
                && hasNativeReaderField(html, 2, ",\\s*2")
                && hasNativeReaderField(html, 4, "")
                && hasNativeReaderField(html, 44, ",\\s*2");
    }

    private boolean usesCurrentNativeReaderOffsets(String html) {
        return hasNativeReaderField(html, 0, ",\\s*2")
                && hasNativeReaderField(html, 2, ",\\s*2")
                && hasNativeReaderField(html, 4, ",\\s*2")
                && hasNativeReaderField(html, 6, "")
                && hasNativeReaderField(html, 46, ",\\s*1");
    }

    private boolean usesAlternativeNativeReaderOffsets(String html) {
        return hasNativeReaderField(html, 0, ",\\s*2")
                && hasNativeReaderField(html, 2, "")
                && hasNativeReaderField(html, 42, ",\\s*2")
                && hasNativeReaderField(html, 44, ",\\s*2")
                && hasNativeReaderField(html, 46, ",\\s*1");
    }

    private boolean hasNativeReaderField(String html, int offset, String length) {
        Pattern pattern = Pattern.compile("lc\\s*\\(\\s*[A-Za-z_$][\\w$]*\\s*\\(\\s*[A-Za-z_$][\\w$]*\\s*,\\s*i\\s*\\*\\s*\\(\\s*[A-Za-z_$][\\w$]*\\s*[+-]\\s*\\d+\\s*\\)\\s*\\+\\s*"
                + offset + length + "\\s*\\)\\s*\\)");
        return pattern.matcher(html).find();
    }

    private int recordLayoutScore(String table, int count, ReaderRecordLayout layout) {
        int score = 0;
        Set<String> distinctChapters = new HashSet<>();
        int previousChapter = -1;
        for (int i = 0; i < count; i++) {
            int base = i * 47;
            if (base + 47 > table.length()) break;
            int pageCount = decodePair(table.substring(base + layout.pageCountOffset(), base + layout.pageCountOffset() + 2));
            int host = decodePair(table.substring(base + layout.hostOffset(), base + layout.hostOffset() + 2));
            int chapter = decodePair(table.substring(base + layout.chapterOffset(), base + layout.chapterOffset() + 2));
            String imageCode = table.substring(base + layout.imageOffset(), base + layout.imageOffset() + 40);
            String part = table.substring(base + 46, base + 47);
            if (pageCount >= 1 && pageCount <= 500 && host >= 10 && host <= 9999
                    && chapter >= 1 && imageCode.matches("[A-Za-z0-9_]{40}")) {
                score += 10;
                if (distinctChapters.add(chapter + ":" + part)) {
                    score += 5;
                }
                if (previousChapter > 0 && chapter > previousChapter) {
                    score += 5;
                }
                previousChapter = chapter;
            }
        }
        return score;
    }

    private String extractChapterTable(String html, int count) {
        Matcher tableMatcher = Pattern.compile("['\\\"]([A-Za-z0-9_]{110,})['\\\"]").matcher(html);
        String bestValid = "";
        String longest = "";
        while (tableMatcher.find()) {
            String candidate = tableMatcher.group(1);
            if (candidate.length() > longest.length()) longest = candidate;
            if (hasValidPackedTokens(candidate) && candidate.length() > bestValid.length()) bestValid = candidate;
        }
        return !bestValid.isBlank() ? bestValid : longest;
    }

    private boolean hasValidPackedTokens(String table) {
        for (int index = 1; index <= 4; index++) {
            String token = packedToken(table, index);
            if (token.length() != 3 || !token.matches("[A-Za-z0-9.-]{3}")) {
                return false;
            }
        }
        return true;
    }

    private String packedToken(String table, int index) {
        int start = table.length() - 47 - index * 6;
        if (start < 0 || start + 6 > table.length()) return "";
        String hex = table.substring(start, start + 6);
        StringBuilder decoded = new StringBuilder(3);
        for (int i = 0; i < 6; i += 2) {
            try { decoded.append((char) Integer.parseInt(hex.substring(i, i + 2), 16)); }
            catch (NumberFormatException e) { return ""; }
        }
        return decoded.toString();
    }

    public Map<String,Object> download(String code) {
        return download(code, NO_PROGRESS);
    }

    public Map<String,Object> download(String code, ProgressReporter progress) {
        Path book = bookDir(code), destination = storage.resolve(code);
        int current = 0;
        downloadProgress.put(code, new DownloadProgress("preparing", current, 0));
        try {
            Files.createDirectories(destination);
            int downloaded = 0, skipped = 0, failed = 0;
            List<DownloadTask> tasks = new ArrayList<>();
            for (Path meta : chapterFiles(book)) {
                String chapter = meta.getFileName().toString().replaceFirst("\\.txt$", "");
                Path chapterFolder = Files.createDirectories(destination.resolve(chapter));
                for (String line : Files.readAllLines(meta, StandardCharsets.UTF_8)) {
                    String[] parts = line.split(",", 2);
                    if (line.startsWith("# ") || parts.length != 2 || parts[1].isBlank() || parts[1].contains("None")) continue;
                    String page = String.format(Locale.ROOT, "%03d.jpg", Integer.parseInt(parts[0].trim()));
                    Path file = chapterFolder.resolve(page);
                    if (Files.exists(file)) { skipped++; continue; }
                    tasks.add(new DownloadTask(chapter, page, file, parts[1].trim()));
                }
            }
            downloadProgress.put(code, new DownloadProgress("running", current, tasks.size()));
            progress.update(0, tasks.size(), "待下載頁數已計算");
            for (DownloadTask task : tasks) {
                checkInterrupted();
                try {
                    HttpRequest request = HttpRequest.newBuilder(URI.create(task.url())).timeout(properties.getSource().getTimeout()).header("User-Agent", properties.getSource().getUserAgent()).GET().build();
                    HttpResponse<byte[]> response = http.send(request, HttpResponse.BodyHandlers.ofByteArray());
                    if (response.statusCode() / 100 != 2) throw new IOException("HTTP " + response.statusCode());
                    Files.write(task.file(), response.body()); downloaded++;
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw e;
                } catch (Exception ex) {
                    failed++;
                    Files.writeString(errors.resolve(code + "-" + task.chapter() + "-" + task.page() + ".txt"), ex.toString());
                } finally {
                    current++;
                    downloadProgress.put(code, new DownloadProgress("running", current, tasks.size()));
                    progress.update(current, tasks.size(), task.chapter() + " / " + task.page());
                }
                delay();
            }
            downloadProgress.put(code, new DownloadProgress("completed", current, tasks.size()));
            return Map.of("bookCode", code, "downloaded", downloaded, "skipped", skipped, "failed", failed, "directory", destination.toString());
        } catch (IOException | InterruptedException | RuntimeException e) {
            DownloadProgress previous = downloadProgress.get(code);
            downloadProgress.put(code, new DownloadProgress("failed", current, previous == null ? 0 : previous.total()));
            if (e instanceof InterruptedException) Thread.currentThread().interrupt();
            throw new IllegalStateException(e.getMessage(), e);
        }
    }

    public DownloadProgress downloadProgress(String code) {
        bookDir(code);
        return downloadProgress.getOrDefault(code, new DownloadProgress("idle", 0, 0));
    }

    private record DownloadTask(String chapter, String page, Path file, String url) {}
    public record DownloadProgress(String status, int current, int total) {}

    public Map<String,Object> incomplete(String code) {
        Path book = bookDir(code), folder = storage.resolve(code);
        var result = new ArrayList<Map<String,Object>>();
        for (Path meta : chapterFiles(book)) {
            String chapter = meta.getFileName().toString().replaceFirst("\\.txt$", "");
            Path dir = folder.resolve(chapter);
            long expected = 0;
            try { expected = Files.readAllLines(meta).stream().filter(s -> s.matches("[0-9]+,.*") && !s.contains("None")).count(); } catch (IOException ignored) {}
            long actual = 0;
            try (var stream = Files.exists(dir) ? Files.list(dir) : java.util.stream.Stream.<Path>empty()) { actual = stream.filter(Files::isRegularFile).count(); } catch (IOException ignored) {}
            if (actual < expected) result.add(Map.of("chapter", chapter, "expectedImages", expected, "foundImages", actual, "folder", dir.toString()));
        }
        return Map.of("bookCode", code, "incompleteChapters", result);
    }

    public Map<String,Object> bookMetadata(String code) {
        Path book = bookDir(code);
        Map<String,ChapterInfo> knownInfo = new HashMap<>();
        Path chapterIndex = book.resolve("chapters.json");
        if (Files.exists(chapterIndex)) {
            try {
                for (ChapterInfo info : mapper.readValue(chapterIndex.toFile(), new TypeReference<List<ChapterInfo>>() {})) knownInfo.put(info.chapter(), info);
            } catch (IOException e) {
                throw new IllegalStateException("Unable to read chapter index: " + e.getMessage(), e);
            }
        }
        List<Map<String,Object>> chapters = new ArrayList<>();
        for (Path meta : chapterFiles(book)) {
            String chapter = meta.getFileName().toString().replaceFirst("\\.txt$", "");
            List<Map<String,Object>> pages = new ArrayList<>();
            try {
                for (String line : Files.readAllLines(meta, StandardCharsets.UTF_8)) {
                    String[] parts = line.split(",", 2);
                    if (parts.length != 2 || parts[1].isBlank() || parts[1].contains("None")) continue;
                    try {
                        pages.add(Map.of("page", Integer.parseInt(parts[0].trim()), "imageUrl", parts[1].trim()));
                    } catch (NumberFormatException ignored) { }
                }
            } catch (IOException e) {
                throw new IllegalStateException("Unable to read chapter metadata " + chapter + ": " + e.getMessage(), e);
            }
            ChapterInfo info = knownInfo.get(chapter);
            chapters.add(Map.of("chapter", chapter, "title", info == null ? "" : info.title(), "sourceCode", info == null ? "" : info.sourceCode(), "pageCount", pages.size(), "pages", pages));
        }
        return Map.of("bookCode", code, "title", readTitle(book), "chapterCount", chapters.size(), "chapters", chapters);
    }

    private record ChapterInfo(String chapter, String title, String sourceCode) {}
    private record ReaderRecordLayout(int imageOffset, int pageCountOffset, int hostOffset, int chapterOffset) {}
    public record ArchiveInfo(String fileName, long sizeBytes, java.time.Instant lastModified) {}

    public Map<String,Object> zip(String code) {
        return zip(code, NO_PROGRESS);
    }

    public Map<String,Object> zip(String code, ProgressReporter progress) {
        Path book = bookDir(code), source = storage.resolve(code);
        Path output = zipDirectory(book);
        try {
            Files.createDirectories(output);
            int created = 0;
            List<Path> chapterDirs;
            try (var chapters = Files.list(source)) {
                chapterDirs = chapters.filter(Files::isDirectory).sorted().toList();
            }
            int total = chapterDirs.size();
            int current = 0;
            progress.update(current, total, "待建立 ZIP 數量已計算");
            for (Path chapter : chapterDirs) {
                    checkInterrupted();
                    Path zip = output.resolve(chapter.getFileName() + ".zip");
                    if (Files.exists(zip)) { current++; progress.update(current, total, "已存在：" + zip.getFileName()); continue; }
                    try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(zip))) {
                        try (var files = Files.walk(chapter)) {
                            for (Path file : files.filter(Files::isRegularFile).toList()) {
                                checkInterrupted();
                                out.putNextEntry(new ZipEntry(chapter.relativize(file).toString().replace('\\', '/')));
                                Files.copy(file, out); out.closeEntry();
                            }
                        }
                    }
                    created++;
                    current++;
                    progress.update(current, total, "已打包：" + zip.getFileName());
            }
            return Map.of("bookCode", code, "zipDirectory", output.toString(), "archivesCreated", created);
        } catch (IOException e) { throw new IllegalStateException("Unable to create archives: " + e.getMessage(), e); }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new IllegalStateException("ZIP operation cancelled", e); }
    }

    public List<ArchiveInfo> listArchives(String code) {
        Path book = bookDir(code);
        if (!Files.isDirectory(book)) throw new IllegalArgumentException("Book metadata not found: " + code);
        Path output = zipDirectory(book);
        if (!Files.isDirectory(output)) return List.of();
        try (var files = Files.list(output)) {
            return files.filter(Files::isRegularFile)
                    .filter(path -> path.getFileName().toString().matches("(?:[0-9]{4}|vol-[0-9]{4})\\.zip"))
                    .sorted(Comparator.comparing(path -> path.getFileName().toString()))
                    .map(path -> {
                        try { return new ArchiveInfo(path.getFileName().toString(), Files.size(path), Files.getLastModifiedTime(path).toInstant()); }
                        catch (IOException e) { throw new IllegalStateException("Unable to read archive metadata: " + e.getMessage(), e); }
                    }).toList();
        } catch (IOException e) { throw new IllegalStateException("Unable to list ZIP archives: " + e.getMessage(), e); }
    }

    public Path archiveFile(String code, String archiveName) throws IOException {
        if (archiveName == null || !archiveName.matches("(?:[0-9]{4}|vol-[0-9]{4})\\.zip"))
            throw new java.nio.file.NoSuchFileException("Archive not found");
        Path book = bookDir(code);
        if (!Files.isDirectory(book)) throw new java.nio.file.NoSuchFileException("Book not found");
        Path output = zipDirectory(book);
        Path archive = output.resolve(archiveName).normalize();
        if (!archive.startsWith(output) || !Files.isRegularFile(archive))
            throw new java.nio.file.NoSuchFileException("Archive not found");
        return archive;
    }

    private Path zipDirectory(Path book) {
        Path output = zips.resolve(safeName(readTitle(book))).normalize();
        if (!output.startsWith(zips)) throw new IllegalArgumentException("Invalid ZIP directory");
        return output;
    }

    public Map<String,Object> exportIndex() {
        try {
            var lines = new ArrayList<String>();
            try (var dirs = Files.list(books)) {
                for (Path dir : dirs.filter(Files::isDirectory).sorted().toList()) {
                    String code = dir.getFileName().toString();
                    long count; try (var files = Files.list(storage.resolve(code))) { count = files.filter(Files::isDirectory).count(); } catch (IOException ex) { count = 0; }
                    lines.add(code + ": " + readTitle(dir) + " " + count);
                }
            }
            Path index = zips.resolve("index.txt"); Files.writeString(index, String.join("\r\n", lines), StandardCharsets.UTF_8);
            return Map.of("books", lines.size(), "file", index.toString());
        } catch (IOException e) { throw new IllegalStateException(e.getMessage(), e); }
    }

    private Document getPage(String url) throws IOException, InterruptedException {
        return getPage(url, null);
    }
    private Document getPage(String url, String referer) throws IOException, InterruptedException {
        HttpRequest.Builder requestBuilder = HttpRequest.newBuilder(URI.create(url)).timeout(properties.getSource().getTimeout()).header("User-Agent", properties.getSource().getUserAgent());
        if (referer != null && !referer.isBlank()) requestBuilder.header("Referer", referer);
        HttpRequest request = requestBuilder.GET().build();
        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (response.statusCode() / 100 != 2) throw new IOException("HTTP " + response.statusCode() + " for " + url);
        return Jsoup.parse(response.body(), url);
    }
    private void delay() throws InterruptedException { Duration d = properties.getSource().getRequestDelay(); if (d != null && !d.isZero() && !d.isNegative()) Thread.sleep(d.toMillis()); }
    private void checkInterrupted() throws InterruptedException { if (Thread.currentThread().isInterrupted()) throw new InterruptedException("Operation cancelled"); }
    private Path bookDir(String code) { if (!CODE.matcher(code).matches()) throw new IllegalArgumentException("Invalid book code"); Path path = books.resolve(code).normalize(); if (!path.startsWith(books)) throw new IllegalArgumentException("Invalid book code"); return path; }
    private List<Path> chapterFiles(Path dir) { if (!Files.isDirectory(dir)) throw new IllegalArgumentException("Book metadata not found: " + dir.getFileName()); try (var files = Files.list(dir)) { return files.filter(p -> p.getFileName().toString().matches("(?:[0-9]{4}|vol-[0-9]{4})\\.txt")).sorted(Comparator.comparing((Path p) -> p.getFileName().toString().startsWith("vol-") ? 0 : 1).thenComparing(p -> p.getFileName().toString())).toList(); } catch(IOException e) { throw new IllegalStateException(e.getMessage(), e); } }
    private void updateChapterHeader(Path chapterFile, String chapterTitle) throws IOException {
        String content = Files.readString(chapterFile, StandardCharsets.UTF_8);
        String header = "# " + chapterTitle;
        if (content.startsWith("# ")) {
            int lineEnd = content.indexOf('\n');
            String existingHeader = lineEnd < 0 ? content.replaceFirst("\\r$", "") : content.substring(0, lineEnd).replaceFirst("\\r$", "");
            if (existingHeader.equals(header)) return;
            content = lineEnd < 0 ? "" : content.substring(lineEnd + 1);
        }
        Files.writeString(chapterFile, header + "\r\n" + content, StandardCharsets.UTF_8);
    }
    private String readTitle(Path dir) { try { String first = Files.readAllLines(dir.resolve("meta.txt")).stream().findFirst().orElse(""); var m = java.util.regex.Pattern.compile("\\\"name\\\"\\s*:\\s*\\\"(.*?)\\\"").matcher(first); return m.find() ? m.group(1) : dir.getFileName().toString(); } catch(Exception e) { return dir.getFileName().toString(); } }
    private String firstText(Document doc, String selector) { Element e=doc.selectFirst(selector); return e==null ? "" : e.text().trim(); }
    private String safeName(String value) { return value.replaceAll("[\\\\/:*?\"<>|]", "_").trim(); }
    private String json(String s) { return "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\r", "\\r").replace("\n", "\\n") + "\""; }
}
