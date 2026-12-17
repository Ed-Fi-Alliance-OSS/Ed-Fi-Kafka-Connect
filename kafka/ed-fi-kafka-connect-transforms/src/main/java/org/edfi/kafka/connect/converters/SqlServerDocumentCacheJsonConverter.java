// SPDX-License-Identifier: Apache-2.0
// Licensed to the Ed-Fi Alliance under one or more agreements.
// The Ed-Fi Alliance licenses this file to you under the Apache License, Version 2.0.
// See the LICENSE and NOTICES files in the project root for more information.

package org.edfi.kafka.connect.converters;

import java.util.Properties;

import org.apache.kafka.common.config.ConfigException;
import org.apache.kafka.connect.data.SchemaBuilder;
import org.apache.kafka.connect.errors.DataException;

import io.debezium.spi.converter.CustomConverter;
import io.debezium.spi.converter.RelationalColumn;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Debezium column converter for the SQL Server native {@code json} {@code dms.DocumentCache.DocumentJson}
 * column.
 *
 * <p>Debezium 3.6 has no mapping for the SQL Server {@code json} JDBC type and drops such a column from the
 * change event. This converter claims exactly that column on the configured table and publishes it as the
 * plain, non-optional Kafka Connect {@code STRING} that {@code DocumentState} already pins for the earlier
 * {@code nvarchar(max)} column, so the physical type change does not alter the public message contract.
 *
 * <p>Debezium loads column converters with the source connector's class loader, so this class ships in the
 * Debezium SQL Server connector plugin directory rather than with the isolated Ed-Fi transforms.
 */
public final class SqlServerDocumentCacheJsonConverter implements CustomConverter<SchemaBuilder, RelationalColumn> {

    public static final String TABLE_CONFIG = "table";

    static final String DOCUMENT_JSON_COLUMN = "DocumentJson";
    static final String NATIVE_JSON_TYPE_NAME = "json";

    /**
     * Debezium's unavailable-value marker, as pinned by the connector's {@code unavailable.value.placeholder}
     * and rejected by {@code DocumentState} wherever a document is required.
     */
    static final String UNAVAILABLE_VALUE = "__debezium_unavailable_value";

    private static final Logger LOGGER = LoggerFactory.getLogger(SqlServerDocumentCacheJsonConverter.class);

    private String table;

    @Override
    public void configure(final Properties props) {
        final String configuredTable = props.getProperty(TABLE_CONFIG);
        if (configuredTable == null || configuredTable.isBlank()) {
            throw new ConfigException(TABLE_CONFIG, configuredTable,
                    "must be the DocumentCache table as <database>.<schema>.<table>");
        }
        table = configuredTable;
    }

    @Override
    public void converterFor(final RelationalColumn column, final ConverterRegistration<SchemaBuilder> registration) {
        if (table == null) {
            throw new IllegalStateException("SqlServerDocumentCacheJsonConverter was not configured");
        }
        if (!DOCUMENT_JSON_COLUMN.equals(column.name())
                || !NATIVE_JSON_TYPE_NAME.equalsIgnoreCase(column.typeName())) {
            return;
        }
        if (!table.equals(column.dataCollection())) {
            // Debezium drops the column, and the failure it causes later does not name this setting.
            LOGGER.warn("Ignoring native JSON column {}.{}: the converter is configured for table {}, "
                    + "and the name must match exactly, including case",
                    column.dataCollection(), DOCUMENT_JSON_COLUMN, table);
            return;
        }

        final boolean optional = column.isOptional();
        // Debezium marks the field optional itself when the column is nullable.
        registration.register(SchemaBuilder.string(), value -> jsonText(value, optional));
        LOGGER.info("Publishing native JSON column {}.{} as a Kafka Connect STRING", table, DOCUMENT_JSON_COLUMN);
    }

    private static Object jsonText(final Object value, final boolean optional) {
        if (value instanceof String) {
            return value;
        }
        if (value == null && optional) {
            return null;
        }
        if (value == null || value.getClass() == Object.class) {
            // SQL Server CDC can leave a large value out of an update's before image, and Debezium signals
            // an unavailable value with a bare Object. A required string cannot carry null, so publish the
            // marker instead: DocumentState ignores it in a before image and fails closed anywhere else.
            return UNAVAILABLE_VALUE;
        }
        throw new DataException(
                "Unsupported SQL Server DocumentCache JSON value type " + value.getClass().getName());
    }
}
