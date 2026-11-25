package com.vinodai.qast.rag;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.InOrder;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.ai.vectorstore.filter.Filter;
import org.springframework.ai.vectorstore.filter.FilterExpressionBuilder;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class IngestionServiceTests {

    @TempDir
    Path corpus;

    @Test
    void embedsBeforeReplacingChunksOnEveryRun() throws IOException {
        writeNote("note.md");
        EmbeddingModel embeddingModel = mock(EmbeddingModel.class);
        VectorStore vectorStore = mock(VectorStore.class);
        when(embeddingModel.embed(any(Document.class))).thenReturn(new float[]{1.0f, 2.0f});
        IngestionService service = service(vectorStore, embeddingModel);

        var first = service.ingest();
        var second = service.ingest();

        assertEquals(1, first.files());
        assertTrue(first.chunks() > 1);
        assertEquals(first, second);

        InOrder order = inOrder(embeddingModel, vectorStore);
        for (int run = 0; run < 2; run++) {
            order.verify(embeddingModel, times(first.chunks())).embed(any(Document.class));
            order.verify(vectorStore).delete(new FilterExpressionBuilder().eq("source", "note.md").build());
            order.verify(vectorStore).upsert(any());
        }
        verify(vectorStore, times(2)).upsert(argThat(chunks -> chunks.size() == first.chunks()
                && chunks.stream().allMatch(chunk -> "note.md".equals(chunk.document().getMetadata().get("source"))
                && Arrays.equals(new float[]{1.0f, 2.0f}, chunk.embedding()))));
        verify(vectorStore, never()).add(any());
    }

    @Test
    void embeddingFailureLeavesOldChunksUntouched() throws IOException {
        writeNote("note.md");
        EmbeddingModel embeddingModel = mock(EmbeddingModel.class);
        VectorStore vectorStore = mock(VectorStore.class);
        when(embeddingModel.embed(any(Document.class))).thenReturn(new float[]{1.0f, 2.0f})
                .thenThrow(new IllegalStateException("Titan unavailable"));

        assertThrows(IllegalStateException.class, () -> service(vectorStore, embeddingModel).ingest());

        verify(vectorStore, never()).delete(any(Filter.Expression.class));
        verify(vectorStore, never()).upsert(any());
    }

    @Test
    void emptyCorpusReturnsZeroCounts() throws IOException {
        EmbeddingModel embeddingModel = mock(EmbeddingModel.class);
        VectorStore vectorStore = mock(VectorStore.class);

        var result = service(vectorStore, embeddingModel).ingest();

        assertEquals(0, result.files());
        assertEquals(0, result.chunks());
        verifyNoInteractions(embeddingModel, vectorStore);
    }

    private IngestionService service(VectorStore vectorStore, EmbeddingModel embeddingModel) {
        return new IngestionService(new PathMatchingResourcePatternResolver(), vectorStore, embeddingModel,
                corpus.toUri() + "*.md");
    }

    private void writeNote(String filename) throws IOException {
        Files.writeString(corpus.resolve(filename), "# Example\n\n" + "Some useful information. ".repeat(200));
    }
}
