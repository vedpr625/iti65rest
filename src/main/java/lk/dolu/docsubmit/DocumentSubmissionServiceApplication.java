package lk.dolu.docsubmit;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
public class DocumentSubmissionServiceApplication {
    public static void main(String[] args) {
        SpringApplication.run(DocumentSubmissionServiceApplication.class, args);
    }
}
