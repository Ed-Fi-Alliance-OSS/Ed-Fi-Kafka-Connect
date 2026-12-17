// SPDX-License-Identifier: Apache-2.0
// Licensed to the Ed-Fi Alliance under one or more agreements.
// The Ed-Fi Alliance licenses this file to you under the Apache License, Version 2.0.
// See the LICENSE and NOTICES files in the project root for more information.

package org.edfi.kafka.connect.converters;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.OptionalInt;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;

import org.apache.kafka.common.config.ConfigException;
import org.apache.kafka.connect.data.Schema;
import org.apache.kafka.connect.data.SchemaBuilder;
import org.apache.kafka.connect.data.Struct;
import org.apache.kafka.connect.errors.DataException;

import io.debezium.spi.converter.CustomConverter;
import io.debezium.spi.converter.RelationalColumn;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.Logger;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.Property;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SqlServerDocumentCacheJsonConverterTest {

    private static final String TABLE = "edfi_cdc.dms.DocumentCache";
    private static final String COLUMN = "DocumentJson";
    // microsoft.sql.Types.JSON; the converter must not depend on the driver's numeric code.
    private static final int JSON_JDBC_TYPE = -159;

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "  "})
    void Given_Missing_Table_Config_Should_Fail(final String table) {
        final Properties props = new Properties();
        if (table != null) {
            props.setProperty(SqlServerDocumentCacheJsonConverter.TABLE_CONFIG, table);
        }

        assertThatThrownBy(() -> new SqlServerDocumentCacheJsonConverter().configure(props))
                .isInstanceOf(ConfigException.class)
                .hasMessageContaining(SqlServerDocumentCacheJsonConverter.TABLE_CONFIG);
    }

    @Test
    void Given_Unconfigured_Converter_Should_Fail() {
        final SqlServerDocumentCacheJsonConverter converter = new SqlServerDocumentCacheJsonConverter();

        assertThatThrownBy(() -> converter.converterFor(column(TABLE, COLUMN, "json", false), (schema, c) -> { }))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void Given_Native_Json_Column_On_Configured_Table_Should_Register_Plain_Required_String() {
        final Registration registration = register(column(TABLE, COLUMN, "json", false));

        final Schema schema = registration.schema();
        assertThat(schema.type()).isEqualTo(Schema.Type.STRING);
        assertThat(schema.isOptional()).isFalse();
        assertThat(schema.name()).isNull();
        assertThat(schema.version()).isNull();
        assertThat(schema.parameters()).isNull();
        assertThat(schema.defaultValue()).isNull();
    }

    @Test
    void Given_Upper_Case_Type_Name_Should_Register() {
        assertThat(register(column(TABLE, COLUMN, "JSON", false)).isRegistered()).isTrue();
    }

    @ParameterizedTest
    @MethodSource("otherColumns")
    void Given_Any_Other_Column_Should_Leave_Debezium_Default_Handling(final RelationalColumn column) {
        assertThat(register(column).isRegistered()).isFalse();
    }

    @Test
    void Given_Native_Json_Column_On_Another_Table_Should_Warn_With_Both_Names() {
        final List<String> warnings = warningsFrom(column("EDFI_CDC.dms.DocumentCache", COLUMN, "json", false));

        assertThat(warnings).singleElement().asString()
                .contains("EDFI_CDC.dms.DocumentCache.DocumentJson")
                .contains("configured for table " + TABLE);
    }

    @Test
    void Given_Columns_That_Are_Not_Native_Document_Json_Should_Not_Warn() {
        assertThat(warningsFrom(column("edfi_cdc.dms.Document", "DocumentUuid", "uniqueidentifier", false))).isEmpty();
        assertThat(warningsFrom(column("edfi_cdc.dms.Document", COLUMN, "nvarchar", false))).isEmpty();
        assertThat(warningsFrom(column(TABLE, COLUMN, "json", false))).isEmpty();
    }

    @Test
    void Given_Json_Text_Should_Publish_The_Same_String() {
        final String json = "{\"schoolId\":255901,\"nameOfInstitution\":\"Grand Bend High School\"}";

        assertThat(register(column(TABLE, COLUMN, "json", false)).convert(json)).isSameAs(json);
    }

    @Test
    void Given_Json_Text_Beyond_Sql_Server_Inline_Limits_Should_Publish_It_Unchanged() {
        final StringBuilder builder = new StringBuilder("{\"addresses\":[");
        for (int i = 0; i < 2000; i++) {
            builder.append(i == 0 ? "" : ",")
                    .append("{\"streetNumberName\":\"").append(i).append(" Main Street\"}");
        }
        final String json = builder.append("]}").toString();
        // Past both the 4,000-character nvarchar(n) ceiling and SQL Server's 65,536-byte LOB replication default.
        assertThat(json.length()).isGreaterThan(65536);

        final Object converted = register(column(TABLE, COLUMN, "json", false)).convert(json);

        assertThat(converted).isEqualTo(json);
    }

    @Test
    void Given_Registered_Schema_Should_Accept_Converted_Value_In_A_Debezium_Row() {
        final Registration registration = register(column(TABLE, COLUMN, "json", false));
        final Schema row = SchemaBuilder.struct().field(COLUMN, registration.schema()).build();

        final Struct struct = new Struct(row).put(COLUMN, registration.convert("{\"a\":1}"));

        struct.validate();
        assertThat(struct.getString(COLUMN)).isEqualTo("{\"a\":1}");
    }

    @Test
    void Given_Null_In_Required_Column_Should_Publish_Unavailable_Marker() {
        assertThat(register(column(TABLE, COLUMN, "json", false)).convert(null))
                .isEqualTo("__debezium_unavailable_value");
    }

    @Test
    void Given_Debezium_Unavailable_Sentinel_Should_Publish_Unavailable_Marker() {
        assertThat(register(column(TABLE, COLUMN, "json", false)).convert(new Object()))
                .isEqualTo("__debezium_unavailable_value");
        assertThat(register(column(TABLE, COLUMN, "json", true)).convert(new Object()))
                .isEqualTo("__debezium_unavailable_value");
    }

    @Test
    void Given_Null_In_Nullable_Column_Should_Publish_Null() {
        assertThat(register(column(TABLE, COLUMN, "json", true)).convert(null)).isNull();
    }

    @ParameterizedTest
    @MethodSource("unsupportedValues")
    void Given_Value_That_Is_Not_Json_Text_Should_Fail(final Object value) {
        final Registration registration = register(column(TABLE, COLUMN, "json", false));

        assertThatThrownBy(() -> registration.convert(value))
                .isInstanceOf(DataException.class)
                .hasMessageContaining(value.getClass().getName())
                .hasMessageNotContaining("secret");
    }

    private static Stream<Arguments> otherColumns() {
        return Stream.of(
                Arguments.of(column("edfi_other.dms.DocumentCache", COLUMN, "json", false)),
                Arguments.of(column("edfi_cdc.other.DocumentCache", COLUMN, "json", false)),
                Arguments.of(column("edfi_cdc.dms.Document", COLUMN, "json", false)),
                Arguments.of(column("EDFI_CDC.DMS.DOCUMENTCACHE", COLUMN, "json", false)),
                Arguments.of(column("dms.DocumentCache", COLUMN, "json", false)),
                Arguments.of(column(TABLE, "documentjson", "json", false)),
                Arguments.of(column(TABLE, "StreamEtag", "json", false)),
                Arguments.of(column(TABLE, COLUMN, "nvarchar", false)),
                Arguments.of(column(TABLE, COLUMN, null, false)));
    }

    private static Stream<Arguments> unsupportedValues() {
        return Stream.of(
                Arguments.of((Object) "{\"secret\":1}".getBytes(StandardCharsets.UTF_8)),
                Arguments.of(new StringBuilder("{\"secret\":1}")),
                Arguments.of(42));
    }

    private static List<String> warningsFrom(final RelationalColumn column) {
        final List<String> warnings = new ArrayList<>();
        final AbstractAppender appender = new AbstractAppender("warnings", null, null, true, Property.EMPTY_ARRAY) {
            @Override
            public void append(final LogEvent event) {
                if (event.getLevel() == Level.WARN) {
                    warnings.add(event.getMessage().getFormattedMessage());
                }
            }
        };
        final Logger logger = (Logger) LogManager.getLogger(SqlServerDocumentCacheJsonConverter.class);
        appender.start();
        logger.addAppender(appender);
        logger.setLevel(Level.WARN);
        try {
            register(column);
        } finally {
            logger.removeAppender(appender);
        }
        return warnings;
    }

    private static Registration register(final RelationalColumn column) {
        final Properties props = new Properties();
        // Debezium passes the converter its own prefix subset, which includes the implementation type.
        props.setProperty("type", SqlServerDocumentCacheJsonConverter.class.getName());
        props.setProperty(SqlServerDocumentCacheJsonConverter.TABLE_CONFIG, TABLE);
        final SqlServerDocumentCacheJsonConverter converter = new SqlServerDocumentCacheJsonConverter();
        converter.configure(props);

        final Registration registration = new Registration();
        converter.converterFor(column, registration);
        return registration;
    }

    private static RelationalColumn column(
            final String table,
            final String name,
            final String typeName,
            final boolean optional) {
        return new RelationalColumn() {
            @Override
            public String name() {
                return name;
            }

            @Override
            public String dataCollection() {
                return table;
            }

            @Override
            public int jdbcType() {
                return JSON_JDBC_TYPE;
            }

            @Override
            public int nativeType() {
                return JSON_JDBC_TYPE;
            }

            @Override
            public String typeName() {
                return typeName;
            }

            @Override
            public String typeExpression() {
                return typeName;
            }

            @Override
            public OptionalInt length() {
                return OptionalInt.empty();
            }

            @Override
            public OptionalInt scale() {
                return OptionalInt.empty();
            }

            @Override
            public boolean isOptional() {
                return optional;
            }

            @Override
            public Object defaultValue() {
                return null;
            }

            @Override
            public boolean hasDefaultValue() {
                return false;
            }
        };
    }

    private static final class Registration implements CustomConverter.ConverterRegistration<SchemaBuilder> {

        private final AtomicReference<SchemaBuilder> fieldSchema = new AtomicReference<>();
        private final AtomicReference<CustomConverter.Converter> converter = new AtomicReference<>();

        @Override
        public void register(final SchemaBuilder schema, final CustomConverter.Converter valueConverter) {
            assertThat(fieldSchema.getAndSet(schema)).as("single registration").isNull();
            converter.set(valueConverter);
        }

        boolean isRegistered() {
            return fieldSchema.get() != null;
        }

        Schema schema() {
            return fieldSchema.get().build();
        }

        Object convert(final Object value) {
            return converter.get().convert(value);
        }
    }
}
