package com.vinodai.qast.api;

import com.vinodai.qast.api.dto.IngestResult;
import com.vinodai.qast.rag.IngestionService;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;

@RestController
public class IngestController {

    private final IngestionService ingestionService;

    public IngestController(IngestionService ingestionService) {
        this.ingestionService = ingestionService;
    }

    @PostMapping("/admin/ingest")
    public IngestResult ingest() throws IOException {
        return ingestionService.ingest();
    }
}
