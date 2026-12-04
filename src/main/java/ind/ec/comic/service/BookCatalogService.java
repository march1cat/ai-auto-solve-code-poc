package ind.ec.comic.service;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import ind.ec.comic.config.ComicProperties;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;

@Service
public class BookCatalogService {
    private static final Pattern CODE = Pattern.compile("[A-Za-z0-9_-]{1,80}");
    private final Path catalogFile;
    private final ObjectMapper mapper;

    public BookCatalogService(ComicProperties properties, ObjectMapper mapper) {
        this.catalogFile = Path.of(properties.getWorkspace()).toAbsolutePath().normalize().resolve("book-catalog.json");
        this.mapper = mapper;
    }

    public synchronized List<BookEntry> list() {
        if (!Files.exists(catalogFile)) return List.of();
        try {
            return mapper.readValue(catalogFile.toFile(), new TypeReference<List<BookEntry>>() {}).stream()
                    .map(this::normalize)
                    .sorted(Comparator.comparing(BookEntry::code, String.CASE_INSENSITIVE_ORDER)).toList();
        } catch (IOException e) {
            throw new IllegalStateException("Unable to read book catalog: " + e.getMessage(), e);
        }
    }

    public synchronized List<BookEntry> list(boolean include18Limited) {
        List<BookEntry> all = list();
        if (include18Limited) return all;
        return all.stream().filter(book -> !Boolean.TRUE.equals(book.is18Limit())).toList();
    }

    public synchronized boolean is18Limit(String code) {
        if (code == null || code.isBlank()) return false;
        String trimmed = code.trim();
        return list().stream()
                .filter(book -> book.code().equalsIgnoreCase(trimmed))
                .findFirst()
                .map(book -> Boolean.TRUE.equals(book.is18Limit()))
                .orElse(false);
    }

    public synchronized BookEntry add(BookEntry entry) {
        validate(entry);
        if (list().stream().anyMatch(book -> book.code().equalsIgnoreCase(entry.code())))
            throw new IllegalStateException("Code already exists: " + entry.code());
        var books = new java.util.ArrayList<>(list());
        books.add(clean(entry));
        save(books);
        return clean(entry);
    }

    public synchronized BookEntry update(String code, BookEntry entry) {
        validateCode(code);
        if (entry == null || entry.title() == null || entry.title().isBlank())
            throw new IllegalArgumentException("Book title is required");
        var books = new java.util.ArrayList<>(list());
        int index = -1;
        for (int i = 0; i < books.size(); i++) if (books.get(i).code().equalsIgnoreCase(code)) { index = i; break; }
        if (index < 0) throw new IllegalArgumentException("Book code not found: " + code);
        BookEntry previous = books.get(index);
        BookEntry updated = new BookEntry(previous.code(), entry.title().trim(), previous.lastParsedAt(),
                previous.lastDownloadedAt(),
                entry.completed() == null ? previous.completed() : entry.completed(),
                entry.is18Limit() == null ? previous.is18Limit() : entry.is18Limit());
        books.set(index, updated);
        save(books);
        return updated;
    }

    public synchronized void delete(String code) {
        var books = new java.util.ArrayList<>(list());
        if (!books.removeIf(book -> book.code().equalsIgnoreCase(code))) throw new IllegalArgumentException("Book code not found: " + code);
        save(books);
    }

    public synchronized void markParsed(String code) { markTimestamp(code, Instant.now(), true); }
    public synchronized void markDownloaded(String code) { markTimestamp(code, Instant.now(), false); }

    public synchronized void fillTitleIfBlank(String code, String discoveredTitle) {
        if (discoveredTitle == null || discoveredTitle.isBlank()) return;
        var books = new java.util.ArrayList<>(list());
        for (int i = 0; i < books.size(); i++) {
            BookEntry book = books.get(i);
            if (!book.code().equalsIgnoreCase(code) || (book.title() != null && !book.title().isBlank())) continue;
            books.set(i, new BookEntry(book.code(), discoveredTitle.trim(), book.lastParsedAt(),
                    book.lastDownloadedAt(), book.completed(), book.is18Limit()));
            save(books);
            return;
        }
    }

    public synchronized BookEntry updateCompletion(String code, boolean completed) {
        var books = new java.util.ArrayList<>(list());
        for (int i = 0; i < books.size(); i++) {
            BookEntry book = books.get(i);
            if (!book.code().equalsIgnoreCase(code)) continue;
            BookEntry updated = new BookEntry(book.code(), book.title(), book.lastParsedAt(), book.lastDownloadedAt(),
                    completed, book.is18Limit());
            books.set(i, updated);
            save(books);
            return updated;
        }
        throw new IllegalArgumentException("Book code not found: " + code);
    }

    public synchronized BookEntry updateIs18Limit(String code, boolean is18Limit) {
        var books = new java.util.ArrayList<>(list());
        for (int i = 0; i < books.size(); i++) {
            BookEntry book = books.get(i);
            if (!book.code().equalsIgnoreCase(code)) continue;
            BookEntry updated = new BookEntry(book.code(), book.title(), book.lastParsedAt(), book.lastDownloadedAt(),
                    book.completed(), is18Limit);
            books.set(i, updated);
            save(books);
            return updated;
        }
        throw new IllegalArgumentException("Book code not found: " + code);
    }

    private void markTimestamp(String code, Instant timestamp, boolean parsed) {
        var books = new java.util.ArrayList<>(list());
        for (int i = 0; i < books.size(); i++) {
            BookEntry book = books.get(i);
            if (!book.code().equalsIgnoreCase(code)) continue;
            books.set(i, parsed
                    ? new BookEntry(book.code(), book.title(), timestamp, book.lastDownloadedAt(), book.completed(), book.is18Limit())
                    : new BookEntry(book.code(), book.title(), book.lastParsedAt(), timestamp, book.completed(), book.is18Limit()));
            save(books);
            return;
        }
    }

    private BookEntry normalize(BookEntry entry) {
        return new BookEntry(entry.code(), entry.title(), entry.lastParsedAt(), entry.lastDownloadedAt(),
                entry.completed() == null ? Boolean.FALSE : entry.completed(),
                entry.is18Limit() == null ? Boolean.FALSE : entry.is18Limit());
    }

    private void validate(BookEntry entry) {
        if (entry == null) throw new IllegalArgumentException("A valid book code is required");
        validateCode(entry.code());
    }

    private void validateCode(String code) {
        if (code == null || !CODE.matcher(code.trim()).matches())
            throw new IllegalArgumentException("Code must contain 1 to 80 letters, digits, underscores, or hyphens");
    }

    private BookEntry clean(BookEntry entry) {
        return new BookEntry(entry.code().trim(), entry.title() == null ? "" : entry.title().trim(), null, null,
                entry.completed() == null ? Boolean.FALSE : entry.completed(),
                entry.is18Limit() == null ? Boolean.FALSE : entry.is18Limit());
    }

    private void save(List<BookEntry> books) {
        try {
            Files.createDirectories(catalogFile.getParent());
            Path temp = catalogFile.resolveSibling(catalogFile.getFileName() + ".tmp");
            mapper.writerWithDefaultPrettyPrinter().writeValue(temp.toFile(), books);
            try { Files.move(temp, catalogFile, java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE); }
            catch (java.nio.file.AtomicMoveNotSupportedException e) { Files.move(temp, catalogFile, java.nio.file.StandardCopyOption.REPLACE_EXISTING); }
        } catch (IOException e) {
            throw new IllegalStateException("Unable to save book catalog: " + e.getMessage(), e);
        }
    }

    public record BookEntry(
            String code,
            String title,
            Instant lastParsedAt,
            Instant lastDownloadedAt,
            Boolean completed,
            @JsonProperty("is18Limit") Boolean is18Limit) {}
    public record CompletionRequest(boolean completed) {}
    public record Is18LimitRequest(@JsonProperty("is18Limit") boolean is18Limit) {}
}
