package com.vinodai.qast.rag;

import org.junit.jupiter.api.Test;
import org.springframework.ai.vectorstore.pgvector.autoconfigure.PgVectorStoreProperties;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class VectorResetServiceTests {

    @Test
    void deletesFromConfiguredVectorTable() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        PgVectorStoreProperties properties = new PgVectorStoreProperties();
        properties.setSchemaName("public");
        properties.setTableName("custom_vectors");
        when(jdbc.update("DELETE FROM public.custom_vectors")).thenReturn(7);

        assertEquals(7, new VectorResetService(jdbc, properties).reset());
        verify(jdbc).update("DELETE FROM public.custom_vectors");
    }

    @Test
    void rejectsUnsafeTableNames() {
        PgVectorStoreProperties properties = new PgVectorStoreProperties();
        properties.setTableName("vectors; DROP TABLE other");

        assertThrows(IllegalArgumentException.class, () -> new VectorResetService(mock(JdbcTemplate.class), properties));
    }
}
