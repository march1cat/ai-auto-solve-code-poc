package ind.ec.comic.api;

import ind.ec.comic.config.KeycloakProperties;
import ind.ec.comic.security.SecurityConfig;
import ind.ec.comic.service.ComicService;
import ind.ec.comic.service.BookCatalogService;
import ind.ec.comic.service.BookCatalogService.BookEntry;
import ind.ec.comic.service.BookCatalogService.CompletionRequest;
import ind.ec.comic.service.BookCatalogService.Is18LimitRequest;
import ind.ec.comic.service.TaskManagerService;
import ind.ec.comic.service.TaskManagerService.TaskRequest;
import ind.ec.comic.service.TaskManagerService.TaskView;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.Map;
import org.springframework.core.io.FileSystemResource;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api")
public class ComicController {
    private final ComicService service;
    private final BookCatalogService catalog;
    private final TaskManagerService taskManager;
    private final KeycloakProperties keycloakProperties;

    public ComicController(
            ComicService service,
            BookCatalogService catalog,
            TaskManagerService taskManager,
            KeycloakProperties keycloakProperties) {
        this.service = service;
        this.catalog = catalog;
        this.taskManager = taskManager;
        this.keycloakProperties = keycloakProperties;
    }

    @GetMapping("/books")
    public java.util.List<BookEntry> books(Authentication authentication) {
        return catalog.list(canView18Limited(authentication));
    }

    @GetMapping("/books/{bookCode}/metadata")
    public Map<String,Object> bookMetadata(@PathVariable String bookCode, Authentication authentication) {
        requireBookAccess(bookCode, authentication);
        return service.bookMetadata(bookCode);
    }

    @GetMapping("/books/{bookCode}/archives")
    public java.util.List<ComicService.ArchiveInfo> archives(@PathVariable String bookCode, Authentication authentication) {
        requireBookAccess(bookCode, authentication);
        return service.listArchives(bookCode);
    }

    @GetMapping("/books/{bookCode}/archives/{archiveName}")
    public ResponseEntity<FileSystemResource> archive(
            @PathVariable String bookCode, @PathVariable String archiveName, Authentication authentication) throws IOException {
        requireBookAccess(bookCode, authentication);
        try {
            Path path = service.archiveFile(bookCode, archiveName);
            return ResponseEntity.ok().contentType(MediaType.APPLICATION_OCTET_STREAM).contentLength(Files.size(path))
                    .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename(path.getFileName().toString()).build().toString())
                    .body(new FileSystemResource(path));
        } catch (NoSuchFileException e) { return ResponseEntity.notFound().build(); }
    }

    @PostMapping("/books")
    @ResponseStatus(org.springframework.http.HttpStatus.CREATED)
    public BookEntry addBook(@RequestBody BookEntry entry) {
        return catalog.add(entry);
    }

    @PutMapping("/books/{bookCode}")
    public BookEntry updateBook(@PathVariable String bookCode, @RequestBody BookEntry entry, Authentication authentication) {
        requireBookAccess(bookCode, authentication);
        return catalog.update(bookCode, entry);
    }

    @DeleteMapping("/books/{bookCode}")
    @ResponseStatus(org.springframework.http.HttpStatus.NO_CONTENT)
    public void deleteBook(@PathVariable String bookCode, Authentication authentication) {
        requireBookAccess(bookCode, authentication);
        catalog.delete(bookCode);
    }

    @PutMapping("/books/{bookCode}/completion")
    public BookEntry updateCompletion(
            @PathVariable String bookCode, @RequestBody CompletionRequest request, Authentication authentication) {
        requireBookAccess(bookCode, authentication);
        return catalog.updateCompletion(bookCode, request.completed());
    }

    @PutMapping("/books/{bookCode}/is18limit")
    public BookEntry updateIs18Limit(
            @PathVariable String bookCode, @RequestBody Is18LimitRequest request, Authentication authentication) {
        requireBookAccess(bookCode, authentication);
        return catalog.updateIs18Limit(bookCode, request.is18Limit());
    }

    @GetMapping("/tasks")
    public java.util.List<TaskView> tasks(Authentication authentication) {
        boolean include18Limited = canView18Limited(authentication);
        if (include18Limited) {
            return taskManager.list();
        }
        return taskManager.list().stream()
                .filter(task -> !catalog.is18Limit(task.bookCode()))
                .toList();
    }

    @PostMapping("/tasks")
    @ResponseStatus(org.springframework.http.HttpStatus.ACCEPTED)
    public TaskView submitTask(@RequestBody TaskRequest request, Authentication authentication) {
        if (request != null && request.bookCode() != null) {
            requireBookAccess(request.bookCode(), authentication);
        }
        return taskManager.submit(request);
    }

    @GetMapping("/tasks/{taskId}")
    public TaskView task(@PathVariable String taskId, Authentication authentication) {
        TaskView task = taskManager.get(taskId);
        requireBookAccess(task.bookCode(), authentication);
        return task;
    }

    @PostMapping("/tasks/{taskId}/cancel")
    public TaskView cancelTask(@PathVariable String taskId, Authentication authentication) {
        TaskView task = taskManager.get(taskId);
        requireBookAccess(task.bookCode(), authentication);
        return taskManager.cancel(taskId);
    }

    @GetMapping("/health") public Map<String,Object> health(){ return Map.of("status", "UP"); }

    @PostMapping("/books/{bookCode}/parse")
    public Map<String,Object> parse(@PathVariable String bookCode, Authentication authentication) {
        requireBookAccess(bookCode, authentication);
        Map<String,Object> result = service.parse(bookCode);
        catalog.fillTitleIfBlank(bookCode, (String) result.get("title"));
        catalog.markParsed(bookCode);
        return result;
    }

    @GetMapping("/books/{bookCode}/chapters/{chapterCode}/image-urls")
    public Map<String,Object> imageUrls(
            @PathVariable String bookCode, @PathVariable String chapterCode, Authentication authentication) {
        requireBookAccess(bookCode, authentication);
        return service.chapterImageUrls(bookCode, chapterCode);
    }

    @PostMapping("/books/{bookCode}/download")
    public Map<String,Object> download(@PathVariable String bookCode, Authentication authentication) {
        requireBookAccess(bookCode, authentication);
        Map<String,Object> result = service.download(bookCode);
        catalog.markDownloaded(bookCode);
        return result;
    }

    @GetMapping("/books/{bookCode}/download/progress")
    public ComicService.DownloadProgress downloadProgress(@PathVariable String bookCode, Authentication authentication) {
        requireBookAccess(bookCode, authentication);
        return service.downloadProgress(bookCode);
    }

    @GetMapping("/books/{bookCode}/incomplete")
    public Map<String,Object> incomplete(@PathVariable String bookCode, Authentication authentication) {
        requireBookAccess(bookCode, authentication);
        return service.incomplete(bookCode);
    }

    @PostMapping("/books/{bookCode}/zip")
    public Map<String,Object> zip(@PathVariable String bookCode, Authentication authentication) {
        requireBookAccess(bookCode, authentication);
        return service.zip(bookCode);
    }

    @PostMapping("/books/index") public Map<String,Object> index(){ return service.exportIndex(); }

    private boolean canView18Limited(Authentication authentication) {
        return SecurityConfig.canView18Limited(authentication, keycloakProperties);
    }

    private void requireBookAccess(String bookCode, Authentication authentication) {
        if (!canView18Limited(authentication) && catalog.is18Limit(bookCode)) {
            throw new AccessDeniedException("需要 allow-18-limited 角色才能存取此 18+ 限制級作品");
        }
    }
}
