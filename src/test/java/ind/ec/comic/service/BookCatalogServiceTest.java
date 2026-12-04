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
    void defaultsIs18LimitToFalseAndPersistsExactJsonPropertyName() throws Exception {
        BookEntry added = catalogService.add(new BookEntry("1001", "Normal Manga", null, null, null, null));
        assertThat(added.completed()).isFalse();
        assertThat(added.is18Limit()).isFalse();

        BookEntry adult = catalogService.add(new BookEntry("1002", "Adult Manga", null, null, true, true));
        assertThat(adult.completed()).isTrue();
        assertThat(adult.is18Limit()).isTrue();

        String rawJson = Files.readString(tempDir.resolve("book-catalog.json"));
        assertThat(rawJson).contains("\"is18Limit\" : false");
        assertThat(rawJson).contains("\"is18Limit\" : true");
    }

    @Test
    void normalizesLegacyCatalogEntriesMissingIs18LimitToFalse() throws Exception {
        String legacyJson = """
                [
                  {
                    "code": "legacy-1",
                    "title": "Legacy Manga",
                    "lastParsedAt": null,
                    "lastDownloadedAt": null,
                    "completed": true
                  }
                ]
                """;
        Files.writeString(tempDir.resolve("book-catalog.json"), legacyJson);

        var books = catalogService.list();
        assertThat(books).hasSize(1);
        assertThat(books.get(0).code()).isEqualTo("legacy-1");
        assertThat(books.get(0).completed()).isTrue();
        assertThat(books.get(0).is18Limit()).isFalse();
    }

    @Test
    void preservesAndUpdatesIs18LimitAcrossCatalogOperations() {
        catalogService.add(new BookEntry("2001", "", null, null, false, true));

        catalogService.fillTitleIfBlank("2001", "Discovered Title");
        catalogService.markParsed("2001");
        catalogService.markDownloaded("2001");
        BookEntry afterCompletion = catalogService.updateCompletion("2001", true);
        assertThat(afterCompletion.title()).isEqualTo("Discovered Title");
        assertThat(afterCompletion.completed()).isTrue();
        assertThat(afterCompletion.is18Limit()).isTrue();
        assertThat(afterCompletion.lastParsedAt()).isNotNull();
        assertThat(afterCompletion.lastDownloadedAt()).isNotNull();

        // Update title with null is18Limit preserves existing true value.
        BookEntry afterRename = catalogService.update("2001", new BookEntry("2001", "Renamed", null, null, null, null));
        assertThat(afterRename.title()).isEqualTo("Renamed");
        assertThat(afterRename.completed()).isTrue();
        assertThat(afterRename.is18Limit()).isTrue();

        // Toggle is18Limit explicitly to false.
        BookEntry afterToggle = catalogService.updateIs18Limit("2001", false);
        assertThat(afterToggle.is18Limit()).isFalse();
        assertThat(afterToggle.completed()).isTrue();
        assertThat(afterToggle.title()).isEqualTo("Renamed");
    }
}
