package com.vinodai.qast.rag;

import com.vinodai.qast.api.dto.IngestResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.reader.markdown.MarkdownDocumentReader;
import org.springframework.ai.reader.markdown.config.MarkdownDocumentReaderConfig;
import org.springframework.ai.transformer.splitter.TokenTextSplitter;
import org.springframework.ai.vectorstore.EmbeddedDocument;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.ai.vectorstore.filter.FilterExpressionBuilder;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.support.ResourcePatternResolver;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.util.List;


@Service
public class IngestionService {

    private static final Logger logger = LoggerFactory.getLogger(IngestionService.class);

    private final ResourcePatternResolver resourcePatternResolver;
    private final String corpusLocation;
    // Baseline chunk settings for later retrieval comparisons.
    private final TokenTextSplitter splitter = TokenTextSplitter.builder()
            .withChunkSize(200)
            .withChunkOverlap(50)
            .build();

    private final VectorStore vectorStore;
    private final EmbeddingModel embeddingModel;

    public IngestionService(ResourcePatternResolver resourcePatternResolver,
                            VectorStore vectorStore,
                            EmbeddingModel embeddingModel,
                            @Value("${app.corpus-location}") String corpusLocation) {
        this.resourcePatternResolver = resourcePatternResolver;
        this.vectorStore = vectorStore;
        this.embeddingModel = embeddingModel;
        this.corpusLocation = corpusLocation;
    }

    public IngestResult ingest() throws IOException {
        var resources = resourcePatternResolver.getResources(corpusLocation);
        int filesProcessed = 0;
        int chunksStored = 0;

        for (var resource : resources) {
            String source = resource.getFilename();
            try {
                logger.info("Found resource: {}", source);
                var documents = new MarkdownDocumentReader(resource, MarkdownDocumentReaderConfig.builder()
                        .withAdditionalMetadata("source", source)
                        .build()).get();

                for (Document document : documents) {
                    var text = document.getText();
                    logger.info("Document metadata: {}", document.getMetadata());
                    logger.info("Document text (first 100 chars): {}",
                            text.substring(0, Math.min(100, text.length())));
                }

                List<Document> chunks = splitter.apply(documents);
                List<EmbeddedDocument> embeddedChunks = chunks.stream()
                        .map(chunk -> new EmbeddedDocument(chunk, embeddingModel.embed(chunk)))
                        .toList();
                vectorStore.delete(new FilterExpressionBuilder().eq("source", source).build());
                if (!embeddedChunks.isEmpty()) {
                    vectorStore.upsert(embeddedChunks);
                }
                filesProcessed++;
                chunksStored += chunks.size();
                logger.info("Replaced source {} with {} chunks", source, chunks.size());
            } catch (RuntimeException e) {
                logger.error("Ingestion failed for {} after {} files; earlier files remain stored",
                        source, filesProcessed, e);
                throw e;
            }
        }

        return new IngestResult(filesProcessed, chunksStored);
    }

}
