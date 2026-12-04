package ind.ec.comic.service;

import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;

@Service
public class TaskManagerService {
    private static final Pattern BOOK_CODE = Pattern.compile("[A-Za-z0-9_-]{1,80}");
    private final ComicService comicService;
    private final BookCatalogService catalog;
    private final ExecutorService executor;
    private final ConcurrentMap<String, MutableTask> tasks = new ConcurrentHashMap<>();

    public TaskManagerService(ComicService comicService, BookCatalogService catalog, @Qualifier("comicTaskExecutor") ExecutorService executor) {
        this.comicService = comicService;
        this.catalog = catalog;
        this.executor = executor;
    }

    public TaskView submit(TaskRequest request) {
        if (request == null || request.bookCode() == null || !BOOK_CODE.matcher(request.bookCode().trim()).matches())
            throw new IllegalArgumentException("A valid book code is required");
        String type = request.type() == null ? "" : request.type().trim().toLowerCase(Locale.ROOT);
        if (!List.of("parse", "download", "zip").contains(type))
            throw new IllegalArgumentException("Task type must be parse, download, or zip");
        MutableTask task = new MutableTask(UUID.randomUUID().toString(), request.bookCode().trim(), type);
        tasks.put(task.id, task);
        try {
            Future<?> future = executor.submit(() -> run(task));
            task.setFuture(future);
        } catch (RuntimeException e) {
            tasks.remove(task.id);
            throw e;
        }
        return task.snapshot();
    }

    public List<TaskView> list() {
        return tasks.values().stream().map(MutableTask::snapshot)
                .sorted(Comparator.comparing(TaskView::createdAt).reversed()).toList();
    }

    public TaskView get(String id) {
        return required(id).snapshot();
    }

    public TaskView cancel(String id) {
        MutableTask task = required(id);
        task.cancel();
        return task.snapshot();
    }

    private MutableTask required(String id) {
        MutableTask task = tasks.get(id);
        if (task == null) throw new IllegalArgumentException("Task not found: " + id);
        return task;
    }

    private void run(MutableTask task) {
        if (!task.start()) return;
        try {
            ComicService.ProgressReporter reporter = task::progress;
            Map<String,Object> result = switch (task.type) {
                case "parse" -> comicService.parse(task.bookCode, reporter);
                case "download" -> comicService.download(task.bookCode, reporter);
                case "zip" -> comicService.zip(task.bookCode, reporter);
                default -> throw new IllegalStateException("Unsupported task type: " + task.type);
            };
            if (task.type.equals("parse")) {
                catalog.fillTitleIfBlank(task.bookCode, (String) result.get("title"));
                catalog.markParsed(task.bookCode);
            }
            if (task.type.equals("download")) catalog.markDownloaded(task.bookCode);
            if (task.cancelRequested.get() || Thread.currentThread().isInterrupted()) task.cancel();
            else task.complete(result);
        } catch (Exception e) {
            if (task.cancelRequested.get() || Thread.currentThread().isInterrupted() || e instanceof InterruptedException) task.cancel();
            else task.terminate(e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
        } finally {
            Thread.interrupted();
        }
    }

    public record TaskRequest(String bookCode, String type) {}
    public record TaskView(String id, String bookCode, String type, String status, int current, int total,
                           int progressPercent, String message, Instant createdAt, Instant updatedAt,
                           Map<String,Object> result, String error) {}

    private static final class MutableTask {
        private final String id, bookCode, type;
        private final Instant createdAt = Instant.now();
        private final AtomicBoolean cancelRequested = new AtomicBoolean();
        private volatile String status = "pending", message = "等待執行", error;
        private volatile int current, total;
        private volatile Instant updatedAt = createdAt;
        private volatile Map<String,Object> result;
        private volatile Future<?> future;

        private MutableTask(String id, String bookCode, String type) {
            this.id = id;
            this.bookCode = bookCode;
            this.type = type;
        }

        private synchronized void setFuture(Future<?> future) {
            this.future = future;
            if (cancelRequested.get()) future.cancel(true);
        }

        private synchronized boolean start() {
            if (!status.equals("pending")) return false;
            status = "progressing";
            message = "任務開始";
            updatedAt = Instant.now();
            return true;
        }

        private synchronized void progress(int current, int total, String message) {
            if (!status.equals("progressing")) return;
            this.current = current;
            this.total = total;
            this.message = message;
            updatedAt = Instant.now();
        }

        private synchronized void complete(Map<String,Object> result) {
            if (!status.equals("progressing")) return;
            this.result = result;
            status = "done";
            current = total > 0 ? total : current;
            message = "任務完成";
            updatedAt = Instant.now();
        }

        private synchronized void terminate(String reason) {
            if (!status.equals("progressing")) return;
            status = "terminate";
            error = reason;
            message = "任務異常終止";
            updatedAt = Instant.now();
        }

        private synchronized void cancel() {
            if (status.equals("done") || status.equals("terminate") || status.equals("cancel")) return;
            cancelRequested.set(true);
            status = "cancel";
            message = "任務已取消";
            updatedAt = Instant.now();
            if (future != null) future.cancel(true);
        }

        private synchronized TaskView snapshot() {
            int percent = total > 0 ? Math.min(100, (int) ((long) current * 100 / total)) : status.equals("done") ? 100 : 0;
            return new TaskView(id, bookCode, type, status, current, total, percent, message,
                    createdAt, updatedAt, result, error);
        }
    }
}
