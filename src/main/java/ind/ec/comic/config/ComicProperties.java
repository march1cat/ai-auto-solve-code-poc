package ind.ec.comic.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "comic")
public class ComicProperties {
    private String workspace = "./comic-workspace";
    private Source source = new Source();
    public String getWorkspace() { return workspace; }
    public void setWorkspace(String workspace) { this.workspace = workspace; }
    public Source getSource() { return source; }
    public void setSource(Source source) { this.source = source; }
    public static class Source {
        private String bookUrl, readerUrl, readerFallbackUrl, imageDomainPrefix = ".", userAgent, titleSelector, chapterSelector, chapterPageSelector, imageSelector, nextSelector, imageAttribute;
        private Duration timeout = Duration.ofSeconds(20), requestDelay = Duration.ofSeconds(2);
        public String getBookUrl(){return bookUrl;} public void setBookUrl(String v){bookUrl=v;}
        public String getReaderUrl(){return readerUrl;} public void setReaderUrl(String v){readerUrl=v;}
        public String getReaderFallbackUrl(){return readerFallbackUrl;} public void setReaderFallbackUrl(String v){readerFallbackUrl=v;}
        public String getImageDomainPrefix(){return imageDomainPrefix;} public void setImageDomainPrefix(String v){imageDomainPrefix=v;}
        public String getUserAgent(){return userAgent;} public void setUserAgent(String v){userAgent=v;}
        public Duration getTimeout(){return timeout;} public void setTimeout(Duration v){timeout=v;}
        public Duration getRequestDelay(){return requestDelay;} public void setRequestDelay(Duration v){requestDelay=v;}
        public String getTitleSelector(){return titleSelector;} public void setTitleSelector(String v){titleSelector=v;}
        public String getChapterSelector(){return chapterSelector;} public void setChapterSelector(String v){chapterSelector=v;}
        public String getChapterPageSelector(){return chapterPageSelector;} public void setChapterPageSelector(String v){chapterPageSelector=v;}
        public String getImageSelector(){return imageSelector;} public void setImageSelector(String v){imageSelector=v;}
        public String getNextSelector(){return nextSelector;} public void setNextSelector(String v){nextSelector=v;}
        public String getImageAttribute(){return imageAttribute;} public void setImageAttribute(String v){imageAttribute=v;}
    }
}
