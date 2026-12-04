package ind.ec.comic.api;

import ind.ec.comic.service.ComicService;
import ind.ec.comic.service.BookCatalogService;
import ind.ec.comic.service.BookCatalogService.BookEntry;
import ind.ec.comic.service.BookCatalogService.CompletionRequest;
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
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api")
public class ComicController {
    private final ComicService service;
    private final BookCatalogService catalog;
    private final TaskManagerService taskManager;

    public ComicController(
            ComicService service,
            BookCatalogService catalog,
            TaskManagerService taskManager) {
        this.service = service;
        this.catalog = catalog;
        this.taskManager = taskManager;
    }

    @GetMapping("/books")
    public java.util.List<BookEntry> books() {
        return catalog.list();
    }

    @GetMapping("/books/{bookCode}/metadata")
    public Map<String,Object> bookMetadata(@PathVariable String bookCode) {
        return service.bookMetadata(bookCode);
    }

    @GetMapping("/books/{bookCode}/archives")
    public java.util.List<ComicService.ArchiveInfo> archives(@PathVariable String bookCode) {
        return service.listArchives(bookCode);
    }

    @GetMapping("/books/{bookCode}/archives/{archiveName}")
    public ResponseEntity<FileSystemResource> archive(
            @PathVariable String bookCode, @PathVariable String archiveName) throws IOException {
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
    public BookEntry updateBook(@PathVariable String bookCode, @RequestBody BookEntry entry) {
        return catalog.update(bookCode, entry);
    }

    @DeleteMapping("/books/{bookCode}")
    @ResponseStatus(org.springframework.http.HttpStatus.NO_CONTENT)
    public void deleteBook(@PathVariable String bookCode) {
        catalog.delete(bookCode);
    }

    @PutMapping("/books/{bookCode}/completion")
    public BookEntry updateCompletion(
            @PathVariable String bookCode, @RequestBody CompletionRequest request) {
        return catalog.updateCompletion(bookCode, request.completed());
    }

    @GetMapping("/tasks")
    public java.util.List<TaskView> tasks() {
        return taskManager.list();
    }

    @PostMapping("/tasks")
    @ResponseStatus(org.springframework.http.HttpStatus.ACCEPTED)
    public TaskView submitTask(@RequestBody TaskRequest request) {
        return taskManager.submit(request);
    }

    @GetMapping("/tasks/{taskId}")
    public TaskView task(@PathVariable String taskId) {
        TaskView task = taskManager.get(taskId);
        return task;
    }

    @PostMapping("/tasks/{taskId}/cancel")
    public TaskView cancelTask(@PathVariable String taskId) {
        TaskView task = taskManager.get(taskId);
        return taskManager.cancel(taskId);
    }

    @GetMapping("/health") public Map<String,Object> health(){ return Map.of("status", "UP"); }

    @PostMapping("/books/{bookCode}/parse")
    public Map<String,Object> parse(@PathVariable String bookCode) {
        Map<String,Object> result = service.parse(bookCode);
        catalog.fillTitleIfBlank(bookCode, (String) result.get("title"));
        catalog.markParsed(bookCode);
        return result;
    }

    @GetMapping("/books/{bookCode}/chapters/{chapterCode}/image-urls")
    public Map<String,Object> imageUrls(
            @PathVariable String bookCode, @PathVariable String chapterCode) {
        return service.chapterImageUrls(bookCode, chapterCode);
    }

    @PostMapping("/books/{bookCode}/download")
    public Map<String,Object> download(@PathVariable String bookCode) {
        Map<String,Object> result = service.download(bookCode);
        catalog.markDownloaded(bookCode);
        return result;
    }

    @GetMapping("/books/{bookCode}/download/progress")
    public ComicService.DownloadProgress downloadProgress(@PathVariable String bookCode) {
        return service.downloadProgress(bookCode);
    }

    @GetMapping("/books/{bookCode}/incomplete")
    public Map<String,Object> incomplete(@PathVariable String bookCode) {
        return service.incomplete(bookCode);
    }

    @PostMapping("/books/{bookCode}/zip")
    public Map<String,Object> zip(@PathVariable String bookCode) {
        return service.zip(bookCode);
    }

    @PostMapping("/books/index") public Map<String,Object> index(){ return service.exportIndex(); }

}
