package ind.ec.comic.config;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class TaskConfiguration {
    @Bean(name = "comicTaskExecutor", destroyMethod = "shutdownNow")
    public ExecutorService comicTaskExecutor() {
        return Executors.newFixedThreadPool(3, runnable -> {
            Thread thread = new Thread(runnable, "comic-task");
            thread.setDaemon(true);
            return thread;
        });
    }
}
