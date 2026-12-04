package ind.ec.comic.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import ind.ec.comic.config.ComicProperties;
import ind.ec.comic.service.BookCatalogService.BookEntry;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class BookCatalogServiceTest {

    @TempDir
    Path tempDir;

    private BookCatalogService catalogService;
    private ObjectMapper mapper;

    @BeforeEach
    void setUp() {
        ComicProperties properties = new ComicProperties();
        properties.setWorkspace(tempDir.toString());
        mapper = new ObjectMapper().registerModule(new JavaTimeModule());
        catalogService = new BookCatalogService(properties, mapper);
    }

    @Test
    void defaultsCompletionFlagAndPersistsCatalogWithoutAgeRating() throws Exception {
        BookEntry added = catalogService.add(new BookEntry("1001", "Normal Manga", null, null, null));
        assertThat(added.completed()).isFalse();

        String rawJson = Files.readString(tempDir.resolve("book-catalog.json"));
        assertThat(rawJson).doesNotContain("is18Limit");
    }

    @Test
    void ignoresLegacyAgeRatingFieldsWhenReadingCatalog() throws Exception {
        String legacyJson = """
                [
                  {
                    "code": "legacy-1",
                    "title": "Legacy Manga",
                    "lastParsedAt": null,
                    "lastDownloadedAt": null,
                    "completed": true,
                    "is18Limit": true
                  }
                ]
                """;
        Files.writeString(tempDir.resolve("book-catalog.json"), legacyJson);

        var books = catalogService.list();
        assertThat(books).hasSize(1);
        assertThat(books.get(0).code()).isEqualTo("legacy-1");
        assertThat(books.get(0).completed()).isTrue();
        catalogService.updateCompletion("legacy-1", false);
        assertThat(Files.readString(tempDir.resolve("book-catalog.json"))).doesNotContain("is18Limit");
    }

    @Test
    void preservesCompletionAndTimestampsAcrossCatalogOperations() {
        catalogService.add(new BookEntry("2001", "", null, null, false));

        catalogService.fillTitleIfBlank("2001", "Discovered Title");
        catalogService.markParsed("2001");
        catalogService.markDownloaded("2001");
        BookEntry afterCompletion = catalogService.updateCompletion("2001", true);
        assertThat(afterCompletion.title()).isEqualTo("Discovered Title");
        assertThat(afterCompletion.completed()).isTrue();
        assertThat(afterCompletion.lastParsedAt()).isNotNull();
        assertThat(afterCompletion.lastDownloadedAt()).isNotNull();

        BookEntry afterRename = catalogService.update("2001", new BookEntry("2001", "Renamed", null, null, null));
        assertThat(afterRename.title()).isEqualTo("Renamed");
        assertThat(afterRename.completed()).isTrue();
    }
}
