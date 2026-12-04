package ind.ec.comic.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import ind.ec.comic.config.ComicProperties;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ComicServiceTest {

    private static final String ALPHABET = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ";
    // Hex for synthetic tokens index 4..1: "img" (696d67), "cdn" (63646e), "ex." (65782e), "jpg" (6a7067)
    private static final String PACKED_TOKENS_HEX = "696d6763646e65782e6a7067";
    private static final String TRAILING_SUFFIX_47 = "abcdefghijklmnopqrstuvwxyzabcdefghijklmnopqrstu";
    private static final String SAMPLE_IMAGE_CODE_A = "AAAbbbCCCdddEEEfffGGGhhhIIIjjjKKKlllMMMn";
    private static final String SAMPLE_IMAGE_CODE_B = "XYZ1234567890abcdefghijKLMNOPQRSTUVWXYZa";
    private static final String SAMPLE_DECOY_100 = "50_1c7_g55_I_36bfm3985R53W_Hh_U_a8n799b__mqh7W3d_PEUW2zp_70fK6_G8aHRk0y1lze3146__2s4ja842M1bvUEB00r7";

    @TempDir
    Path tempDir;

    private ComicService comicService;

    @BeforeEach
    void setUp() throws Exception {
        ComicProperties properties = new ComicProperties();
        properties.setWorkspace(tempDir.toString());
        properties.getSource().setRequestDelay(Duration.ZERO);
        comicService = new ComicService(properties, new ObjectMapper());
    }

    // -------------------------------------------------------------------------
    // Layout 1: (0, 40, 42, 44) -> image, pages, host, chapter
    // -------------------------------------------------------------------------

    @Test
    void parsesLayout1ImagePagesHostChapterForTwoChapterComic() {
        String table = buildRecord(0, 40, 42, 44, SAMPLE_IMAGE_CODE_A, 108, 72, 1, '0')
                + buildRecord(0, 40, 42, 44, SAMPLE_IMAGE_CODE_B, 100, 72, 2, '0')
                + PACKED_TOKENS_HEX
                + TRAILING_SUFFIX_47;
        String html = """
                <script>
                var chs=2;var ti=1001;
                var fz='%s';
                var tbl='%s';
                </script>
                """.formatted(SAMPLE_DECOY_100, table);

        List<String> ch1 = comicService.parseChapterHtml(html, "Book 1001", "https://source.example.com/online/new-1001.html?ch=1", "1001", "1");
        assertThat(ch1).hasSize(108);
        assertThat(ch1.get(0)).isEqualTo("https://img7.cdnex.cdn/2/1001/1/001_AAA.jpg");

        List<String> ch2 = comicService.parseChapterHtml(html, "Book 1001", "https://source.example.com/online/new-1001.html?ch=2", "1001", "2");
        assertThat(ch2).hasSize(100);
        assertThat(ch2.get(0)).isEqualTo("https://img7.cdnex.cdn/2/1001/2/001_XYZ.jpg");
    }

    @Test
    void parsesLayout1SingleChapterOneshotWhosePackedTableIsShort() {
        String table = buildRecord(0, 40, 42, 44, SAMPLE_IMAGE_CODE_A, 108, 72, 1, '0')
                + PACKED_TOKENS_HEX
                + TRAILING_SUFFIX_47;
        String html = """
                <script>
                var chs=1;var ti=1002;
                var fz='%s';
                var tbl='%s';
                </script>
                """.formatted(SAMPLE_DECOY_100, table);

        List<String> ch1 = comicService.parseChapterHtml(html, "Oneshot", "https://source.example.com/online/new-1002.html?ch=1", "1002", "1");
        assertThat(ch1).hasSize(108);
        assertThat(ch1.get(0)).isEqualTo("https://img7.cdnex.cdn/2/1002/1/001_AAA.jpg");
    }

    // -------------------------------------------------------------------------
    // Layout 2: (2, 42, 0, 44) -> host, image, pages, chapter
    // -------------------------------------------------------------------------

    @Test
    void parsesLayout2HostImagePagesChapter() {
        String table = buildRecord(2, 42, 0, 44, SAMPLE_IMAGE_CODE_A, 18, 73, 1, '0')
                + buildRecord(2, 42, 0, 44, SAMPLE_IMAGE_CODE_B, 24, 75, 2, '0')
                + PACKED_TOKENS_HEX
                + TRAILING_SUFFIX_47;
        String html = "<script>var chs=2;var ti=2002;var cs='" + table + "';</script>";

        List<String> ch1 = comicService.parseChapterHtml(html, "Layout 2", "https://source.example.com/online/new-2002.html?ch=1", "2002", "1");
        assertThat(ch1).hasSize(18);
        assertThat(ch1.get(0)).isEqualTo("https://img7.cdnex.cdn/3/2002/1/001_AAA.jpg");

        List<String> ch2 = comicService.parseChapterHtml(html, "Layout 2", "https://source.example.com/online/new-2002.html?ch=2", "2002", "2");
        assertThat(ch2).hasSize(24);
        assertThat(ch2.get(0)).isEqualTo("https://img7.cdnex.cdn/5/2002/2/001_XYZ.jpg");
    }

    // -------------------------------------------------------------------------
    // Layout 3: (0, 42, 44, 40) -> image, chapter, pages, host
    // -------------------------------------------------------------------------

    @Test
    void parsesLayout3ImageChapterPagesHost() {
        String table = buildRecord(0, 42, 44, 40, SAMPLE_IMAGE_CODE_A, 30, 82, 1, '0')
                + buildRecord(0, 42, 44, 40, SAMPLE_IMAGE_CODE_B, 15, 84, 2, '0')
                + PACKED_TOKENS_HEX
                + TRAILING_SUFFIX_47;
        String html = "<script>var chs=2;var ti=3003;var cs='" + table + "';</script>";

        List<String> ch1 = comicService.parseChapterHtml(html, "Layout 3", "https://source.example.com/online/new-3003.html?ch=1", "3003", "1");
        assertThat(ch1).hasSize(30);
        assertThat(ch1.get(0)).isEqualTo("https://img8.cdnex.cdn/2/3003/1/001_AAA.jpg");

        List<String> ch2 = comicService.parseChapterHtml(html, "Layout 3", "https://source.example.com/online/new-3003.html?ch=2", "3003", "2");
        assertThat(ch2).hasSize(15);
        assertThat(ch2.get(0)).isEqualTo("https://img8.cdnex.cdn/4/3003/2/001_XYZ.jpg");
    }

    // -------------------------------------------------------------------------
    // Layout 4: (6, 0, 2, 4) -> current native reader: pages, host, chapter, image
    // -------------------------------------------------------------------------

    @Test
    void parsesLayout4PagesHostChapterImageWithCurrentNativeOffsets() {
        String table = buildRecord(6, 0, 2, 4, SAMPLE_IMAGE_CODE_A, 102, 74, 1, '0')
                + buildRecord(6, 0, 2, 4, SAMPLE_IMAGE_CODE_B, 103, 74, 2, '0')
                + buildRecord(6, 0, 2, 4, SAMPLE_IMAGE_CODE_A, 104, 72, 3, '0')
                + PACKED_TOKENS_HEX
                + TRAILING_SUFFIX_47;
        String html = """
                <script>
                var chs=3;var ti=4004;
                var tbl='%s';
                for (var i=0;i<3;i++){
                    var p=lc(sub(tbl,i*(step-1)+0,2));
                    var h=lc(sub(tbl,i*(step-2)+2,2));
                    var c=lc(sub(tbl,i*(step+1)+4,2));
                    var m=lc(sub(tbl,i*(step+1)+6));
                    var s=lc(sub(tbl,i*(step-1)+46,1));
                }
                </script>
                """.formatted(table);

        List<String> ch1 = comicService.parseChapterHtml(html, "Sample Book Vol 1", "https://source.example.com/online/new-4004.html?ch=1", "4004", "1");
        assertThat(ch1).hasSize(102);
        assertThat(ch1.get(0)).isEqualTo("https://img7.cdnex.cdn/4/4004/1/001_AAA.jpg");
        assertThat(ch1.get(101)).isEqualTo("https://img7.cdnex.cdn/4/4004/1/102_bbb.jpg");

        List<String> ch2 = comicService.parseChapterHtml(html, "Sample Book Vol 2", "https://source.example.com/online/new-4004.html?ch=2", "4004", "2");
        assertThat(ch2).hasSize(103);
        assertThat(ch2.get(0)).isEqualTo("https://img7.cdnex.cdn/4/4004/2/001_XYZ.jpg");

        List<String> ch3 = comicService.parseChapterHtml(html, "Sample Book Vol 3", "https://source.example.com/online/new-4004.html?ch=3", "4004", "3");
        assertThat(ch3).hasSize(104);
        assertThat(ch3.get(0)).isEqualTo("https://img7.cdnex.cdn/2/4004/3/001_AAA.jpg");
    }

    // -------------------------------------------------------------------------
    // Layout 5: (6, 4, 0, 2) -> current native reader: host, chapter, pages, image
    // -------------------------------------------------------------------------

    @Test
    void parsesLayout5HostChapterPagesImageWithCurrentNativeOffsets() {
        StringBuilder records = new StringBuilder();
        for (int ch = 1; ch <= 15; ch++) {
            String img = (ch == 15) ? SAMPLE_IMAGE_CODE_B : SAMPLE_IMAGE_CODE_A;
            records.append(buildRecord(6, 4, 0, 2, img, 15, 74, ch, '0'));
        }
        String table = records + PACKED_TOKENS_HEX + TRAILING_SUFFIX_47;
        String html = """
                <script>
                var chs=15;var ti=5005;
                var tbl='%s';
                for (var i=0;i<15;i++){
                    var a=lc(sub(tbl,i*(step-1)+0,2));
                    var b=lc(sub(tbl,i*(step-1)+2,2));
                    var c=lc(sub(tbl,i*(step-1)+4,2));
                    var d=lc(sub(tbl,i*(step-1)+6));
                    var e=lc(sub(tbl,i*(step-1)+46,1));
                }
                </script>
                """.formatted(table);

        List<String> ch1 = comicService.parseChapterHtml(html, "Layout 5", "https://source.example.com/online/new-5005.html?ch=1", "5005", "1");
        assertThat(ch1).hasSize(15);
        assertThat(ch1.get(0)).isEqualTo("https://img7.cdnex.cdn/4/5005/1/001_AAA.jpg");

        // Verifies requesting chapter 15 does not collide with chapter 10's pageCount=15 under layout (6, 0, 2, 4).
        List<String> ch15 = comicService.parseChapterHtml(html, "Layout 5", "https://source.example.com/online/new-5005.html?ch=15", "5005", "15");
        assertThat(ch15).hasSize(15);
        assertThat(ch15.get(0)).isEqualTo("https://img7.cdnex.cdn/4/5005/15/001_XYZ.jpg");
    }

    // -------------------------------------------------------------------------
    // Layout 6: (4, 0, 2, 44) -> legacy native reader: pages, host, image, chapter
    // -------------------------------------------------------------------------

    @Test
    void parsesLayout6PagesHostImageChapterWithLegacyNativeOffsets() {
        String table = buildRecord(4, 0, 2, 44, SAMPLE_IMAGE_CODE_A, 22, 71, 1, '0')
                + buildRecord(4, 0, 2, 44, SAMPLE_IMAGE_CODE_B, 19, 76, 2, '0')
                + PACKED_TOKENS_HEX
                + TRAILING_SUFFIX_47;
        String html = """
                <script>
                var chs=2;var ti=6006;
                var tbl='%s';
                for (var i=0;i<2;i++){
                    var p=lc(sub(tbl,i*(step-1)+0,2));
                    var h=lc(sub(tbl,i*(step-1)+2,2));
                    var m=lc(sub(tbl,i*(step-1)+4));
                    var c=lc(sub(tbl,i*(step-1)+44,2));
                }
                </script>
                """.formatted(table);

        List<String> ch1 = comicService.parseChapterHtml(html, "Layout 6", "https://source.example.com/online/new-6006.html?ch=1", "6006", "1");
        assertThat(ch1).hasSize(22);
        assertThat(ch1.get(0)).isEqualTo("https://img7.cdnex.cdn/1/6006/1/001_AAA.jpg");

        List<String> ch2 = comicService.parseChapterHtml(html, "Layout 6", "https://source.example.com/online/new-6006.html?ch=2", "6006", "2");
        assertThat(ch2).hasSize(19);
        assertThat(ch2.get(0)).isEqualTo("https://img7.cdnex.cdn/6/6006/2/001_XYZ.jpg");
    }

    // -------------------------------------------------------------------------
    // Layout 7: (2, 42, 44, 0) -> chapter, image, pages, host
    // -------------------------------------------------------------------------

    @Test
    void parsesLayout7ChapterImagePagesHostWithAlternativeNativeOffsets() {
        String table = buildRecord(2, 42, 44, 0, SAMPLE_IMAGE_CODE_A, 25, 74, 1, '0')
                + PACKED_TOKENS_HEX
                + TRAILING_SUFFIX_47;
        String html = """
                <script>
                var chs=112;var ti=7007;
                var tbl='%s';
                for (var i=0;i<74;i++){
                    var c=lc(sub(tbl,i*47+0,2));
                    var m=lc(sub(tbl,i*47+2));
                    var p=lc(sub(tbl,i*47+42,2));
                    var h=lc(sub(tbl,i*47+44,2));
                    var s=lc(sub(tbl,i*47+46,1));
                }
                </script>
                """.formatted(table);

        List<String> images = comicService.parseChapterHtml(html, "Layout 7", "https://source.example.com/online/new-7007.html?ch=1", "7007", "1");
        assertThat(images).hasSize(25);
        assertThat(images.get(0)).isEqualTo("https://img7.cdnex.cdn/4/7007/1/001_AAA.jpg");
    }

    // -------------------------------------------------------------------------
    // Special decoding formats: part suffix, multi-digit host, Z-encoded pair, custom domain prefix, page salt/padding
    // -------------------------------------------------------------------------

    @Test
    void parsesChapterPartSuffixCaseInsensitively() {
        String table = buildRecord(0, 40, 42, 44, SAMPLE_IMAGE_CODE_A, 12, 74, 10, 'a')
                + PACKED_TOKENS_HEX
                + TRAILING_SUFFIX_47;
        String html = "<script>var chs=1;var ti=7001;var cs='" + table + "';</script>";

        List<String> images = comicService.parseChapterHtml(html, "Part Chapter", "https://source.example.com/online/new-7001.html?ch=10A", "7001", "10A");
        assertThat(images).hasSize(12);
        assertThat(images.get(0)).isEqualTo("https://img7.cdnex.cdn/4/7001/10a/001_AAA.jpg");
    }

    @Test
    void parsesMultiDigitHostCodeUsingFirstTwoDecimalDigits() {
        String table = buildRecord(0, 40, 42, 44, SAMPLE_IMAGE_CODE_A, 5, 2369, 1, '0')
                + PACKED_TOKENS_HEX
                + TRAILING_SUFFIX_47;
        String html = "<script>var chs=1;var ti=7002;var cs='" + table + "';</script>";

        List<String> images = comicService.parseChapterHtml(html, "Multi-digit Host", "https://source.example.com/online/new-7002.html?ch=1", "7002", "1");
        assertThat(images).hasSize(5);
        assertThat(images.get(0)).isEqualTo("https://img2.cdnex.cdn/3/7002/1/001_AAA.jpg");
    }

    @Test
    void appliesConfiguredImageDomainPrefix() throws Exception {
        ComicProperties props = new ComicProperties();
        props.setWorkspace(tempDir.toString());
        props.getSource().setImageDomainPrefix(".v2");
        ComicService customPrefixService = new ComicService(props, new ObjectMapper());

        String table = buildRecord(0, 40, 42, 44, SAMPLE_IMAGE_CODE_A, 2, 74, 1, '0')
                + PACKED_TOKENS_HEX
                + TRAILING_SUFFIX_47;
        String html = "<script>var chs=1;var ti=7003;var cs='" + table + "';</script>";

        List<String> images = customPrefixService.parseChapterHtml(html, "Custom Prefix", "https://source.example.com/online/new-7003.html?ch=1", "7003", "1");
        assertThat(images).hasSize(2);
        assertThat(images.get(0)).isEqualTo("https://img7.v2cdnex.cdn/4/7003/1/001_AAA.jpg");
    }

    @Test
    void parsesZEncodedPairAndPageSaltPaddingAcross100Pages() {
        // 'Z' + 'b' decodes to 8000 + 1 = 8001 in the reader's lc() decoder.
        String imageCode = "0123456789abcdefghijklmnopqrstuvwxyzABCD";
        String table = buildRecord(0, 40, 42, 44, imageCode, 101, 74, 8001, '0')
                + PACKED_TOKENS_HEX
                + TRAILING_SUFFIX_47;
        String html = "<script>var chs=1;var ti=8001;var cs='" + table + "';</script>";

        List<String> images = comicService.parseChapterHtml(html, "Z Pair", "https://source.example.com/online/new-8001.html?ch=8001", "8001", "8001");
        assertThat(images).hasSize(101);
        assertThat(images.get(0)).isEqualTo("https://img7.cdnex.cdn/4/8001/8001/001_012.jpg");
        assertThat(images.get(9)).isEqualTo("https://img7.cdnex.cdn/4/8001/8001/010_rst.jpg");
        assertThat(images.get(10)).isEqualTo("https://img7.cdnex.cdn/4/8001/8001/011_123.jpg");
        assertThat(images.get(99)).isEqualTo("https://img7.cdnex.cdn/4/8001/8001/100_ABC.jpg");
        assertThat(images.get(100)).isEqualTo("https://img7.cdnex.cdn/4/8001/8001/101_012.jpg");
    }

    // -------------------------------------------------------------------------
    // Catalog page formats + dual reader endpoint fallback (via local HttpServer)
    // -------------------------------------------------------------------------

    @Test
    void parsesCatalogWithMetaTitleVolumeAndChapterIdOrOnclickAndFallsBackToSecondaryReader() throws Exception {
        String table = buildRecord(0, 40, 42, 44, SAMPLE_IMAGE_CODE_A, 3, 74, 1, '0')
                + buildRecord(0, 40, 42, 44, SAMPLE_IMAGE_CODE_B, 2, 72, 2, 'a')
                + PACKED_TOKENS_HEX
                + TRAILING_SUFFIX_47;
        String readerHtml = "<html><head><title>Reader</title></head><body><script>var chs=2;var ti=4242;var cs='" + table + "';</script></body></html>";
        String catalogHtml = """
                <html>
                <head>
                  <meta name="name" content="測試漫畫名稱" />
                </head>
                <body>
                  <a href="#" id="c1" class="Ch">第1話</a>
                  <a href="#" onclick="cview('4242-2a.html',58,0);return false;" class="Vol">單行本 2a 卷</a>
                  <a href="#" id="c3" class="Ch">   </a>
                  <a href="#" class="Ch">缺少代碼章節</a>
                </body>
                </html>
                """;

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        try {
            server.createContext("/html/4242.html", exchange -> sendHtml(exchange, 200, catalogHtml));
            server.createContext("/primary/new-4242.html", exchange -> sendHtml(exchange, 500, "primary failed"));
            server.createContext("/fallback/new-4242.html", exchange -> sendHtml(exchange, 200, readerHtml));
            server.start();

            String base = "http://127.0.0.1:" + server.getAddress().getPort();
            ComicProperties props = new ComicProperties();
            props.setWorkspace(tempDir.toString());
            props.getSource().setBookUrl(base + "/html/{bookCode}.html");
            props.getSource().setReaderUrl(base + "/primary/new-{bookCode}.html?ch={chapterCode}");
            props.getSource().setReaderFallbackUrl(base + "/fallback/new-{bookCode}.html?ch={chapterCode}");
            props.getSource().setUserAgent("EcComicTest/1.0");
            props.getSource().setTitleSelector("meta[name=name]");
            props.getSource().setChapterSelector("a.Ch, a.Vol");
            props.getSource().setRequestDelay(Duration.ZERO);
            ComicService localService = new ComicService(props, new ObjectMapper());

            Map<String, Object> result = localService.parse("4242");

            assertThat(result.get("title")).isEqualTo("測試漫畫名稱");
            assertThat(result.get("chapterLinks")).isEqualTo(4);
            assertThat(result.get("chaptersCreated")).isEqualTo(2);

            Path bookDir = tempDir.resolve("books/4242");
            assertThat(Files.readString(bookDir.resolve("meta.txt"))).contains("測試漫畫名稱");
            assertThat(Files.readAllLines(bookDir.resolve("0001.txt"))).containsExactly(
                    "# 第1話",
                    "1,https://img7.cdnex.cdn/4/4242/1/001_AAA.jpg",
                    "2,https://img7.cdnex.cdn/4/4242/1/002_bbb.jpg",
                    "3,https://img7.cdnex.cdn/4/4242/1/003_CCC.jpg"
            );
            assertThat(Files.readAllLines(bookDir.resolve("vol-0001.txt"))).containsExactly(
                    "# 單行本 2a 卷",
                    "1,https://img7.cdnex.cdn/2/4242/2a/001_XYZ.jpg",
                    "2,https://img7.cdnex.cdn/2/4242/2a/002_123.jpg"
            );
            assertThat(Files.readString(bookDir.resolve("chapters.json")))
                    .contains("\"chapter\" : \"0001\"", "\"sourceCode\" : \"1\"")
                    .contains("\"chapter\" : \"vol-0001\"", "\"sourceCode\" : \"2a\"");
        } finally {
            server.stop(0);
        }
    }

    @Test
    void parsesCatalogTitleFromTextElementWhenTitleSelectorMatchesText() throws Exception {
        String table = buildRecord(0, 40, 42, 44, SAMPLE_IMAGE_CODE_A, 1, 74, 1, '0')
                + PACKED_TOKENS_HEX
                + TRAILING_SUFFIX_47;
        String readerHtml = "<script>var chs=1;var ti=4343;var cs='" + table + "';</script>";
        String catalogHtml = """
                <html>
                <body>
                  <h1 class="book-title">純文字標題作品</h1>
                  <a href="#" id="c1" class="Ch">第1話</a>
                </body>
                </html>
                """;

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        try {
            server.createContext("/html/4343.html", exchange -> sendHtml(exchange, 200, catalogHtml));
            server.createContext("/reader/new-4343.html", exchange -> sendHtml(exchange, 200, readerHtml));
            server.start();

            String base = "http://127.0.0.1:" + server.getAddress().getPort();
            ComicProperties props = new ComicProperties();
            props.setWorkspace(tempDir.toString());
            props.getSource().setBookUrl(base + "/html/{bookCode}.html");
            props.getSource().setReaderUrl(base + "/reader/new-{bookCode}.html?ch={chapterCode}");
            props.getSource().setReaderFallbackUrl("");
            props.getSource().setUserAgent("EcComicTest/1.0");
            props.getSource().setTitleSelector("h1.book-title");
            props.getSource().setChapterSelector("a.Ch, a.Vol");
            props.getSource().setRequestDelay(Duration.ZERO);
            ComicService localService = new ComicService(props, new ObjectMapper());

            Map<String, Object> result = localService.parse("4343");
            assertThat(result.get("title")).isEqualTo("純文字標題作品");
            assertThat(result.get("chaptersCreated")).isEqualTo(1);
        } finally {
            server.stop(0);
        }
    }

    // -------------------------------------------------------------------------
    // Error cases
    // -------------------------------------------------------------------------

    @Test
    void throwsSourceUnavailableWhenReaderPageHasNoChapterTable() {
        String html = "<html><head><title>Error</title></head><body>var chs=2; var ti=1001;</body></html>";

        assertThatThrownBy(() -> comicService.parseChapterHtml(html, "Error", "https://source.example.com/online/new-1001.html?ch=1", "1001", "1"))
                .isInstanceOf(SourceUnavailableException.class)
                .hasMessageContaining("did not contain its chapter data");
    }

    @Test
    void throwsSourceUnavailableWhenReaderComicIdDoesNotMatchRequestedBookCode() {
        String table = buildRecord(0, 40, 42, 44, SAMPLE_IMAGE_CODE_A, 10, 74, 1, '0')
                + PACKED_TOKENS_HEX
                + TRAILING_SUFFIX_47;
        String html = "<script>var chs=1;var ti=9999;var cs='" + table + "';</script>";

        assertThatThrownBy(() -> comicService.parseChapterHtml(html, "Wrong Book", "https://source.example.com/online/new-1234.html?ch=1", "1234", "1"))
                .isInstanceOf(SourceUnavailableException.class)
                .hasMessageContaining("did not match 1234");
    }

    @Test
    void throwsSourceUnavailableWhenRequestedChapterIsMissingFromTable() {
        String table = buildRecord(0, 40, 42, 44, SAMPLE_IMAGE_CODE_A, 10, 74, 1, '0')
                + PACKED_TOKENS_HEX
                + TRAILING_SUFFIX_47;
        String html = "<script>var chs=1;var ti=1234;var cs='" + table + "';</script>";

        assertThatThrownBy(() -> comicService.parseChapterHtml(html, "Missing Chapter", "https://source.example.com/online/new-1234.html?ch=99", "1234", "99"))
                .isInstanceOf(SourceUnavailableException.class)
                .hasMessageContaining("Chapter 99 was not present");
    }

    // -------------------------------------------------------------------------
    // Test helpers
    // -------------------------------------------------------------------------

    private static String encodePair(int value) {
        if (value >= 8000 && value < 8052) {
            return "Z" + ALPHABET.charAt(value - 8000);
        }
        int high = value / 52;
        int low = value % 52;
        return "" + ALPHABET.charAt(high) + ALPHABET.charAt(low);
    }

    private static String buildRecord(
            int imageOffset,
            int pageCountOffset,
            int hostOffset,
            int chapterOffset,
            String imageCode,
            int pageCount,
            int host,
            int chapter,
            char part) {
        char[] record = new char[47];
        java.util.Arrays.fill(record, '0');
        imageCode.getChars(0, 40, record, imageOffset);
        encodePair(pageCount).getChars(0, 2, record, pageCountOffset);
        encodePair(host).getChars(0, 2, record, hostOffset);
        encodePair(chapter).getChars(0, 2, record, chapterOffset);
        record[46] = part;
        return new String(record);
    }

    private static void sendHtml(com.sun.net.httpserver.HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "text/html; charset=UTF-8");
        exchange.sendResponseHeaders(status, bytes.length);
        try (var out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }
}
