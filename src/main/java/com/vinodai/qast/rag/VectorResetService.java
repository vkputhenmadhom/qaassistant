package com.vinodai.qast.rag;

import org.springframework.ai.vectorstore.pgvector.autoconfigure.PgVectorStoreProperties;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.util.Assert;

@Service
public class VectorResetService {

    private final JdbcTemplate jdbcTemplate;
    private final String table;

    public VectorResetService(JdbcTemplate jdbcTemplate, PgVectorStoreProperties properties) {
        this.jdbcTemplate = jdbcTemplate;
        this.table = identifier(properties.getSchemaName()) + "." + identifier(properties.getTableName().trim());
    }

    public int reset() {
        return jdbcTemplate.update("DELETE FROM " + table);
    }

    private static String identifier(String name) {
        Assert.isTrue(name != null && name.matches("[A-Za-z_][A-Za-z0-9_]*"),
                "Vector store schema and table names must be simple PostgreSQL identifiers");
        return name;
    }
}
