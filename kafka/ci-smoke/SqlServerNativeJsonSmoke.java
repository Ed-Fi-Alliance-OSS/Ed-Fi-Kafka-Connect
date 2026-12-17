// SPDX-License-Identifier: Apache-2.0
// Licensed to the Ed-Fi Alliance under one or more agreements.
// The Ed-Fi Alliance licenses this file to you under the Apache License, Version 2.0.
// See the LICENSE and NOTICES files in the project root for more information.

import java.util.Map;

import org.apache.kafka.connect.runtime.isolation.PluginClassLoader;
import org.apache.kafka.connect.runtime.isolation.Plugins;

/**
 * Checks what Debezium's SQL Server connector itself can load. Debezium resolves a column converter
 * and the JDBC driver with the connector's class loader, so discovering them elsewhere proves nothing.
 */
public final class SqlServerNativeJsonSmoke {
    private static final String CONNECTOR = "io.debezium.connector.sqlserver.SqlServerConnector";
    private static final String CONNECTOR_DIRECTORY = "/kafka/connect/debezium-connector-sqlserver";

    public static void main(String[] args) throws Exception {
        String expectedDriverJar = args[0];
        Plugins plugins = new Plugins(Map.of("plugin.path", "/kafka/connect"));
        ClassLoader connector = plugins.connectorLoader(CONNECTOR, null);
        if (!(connector instanceof PluginClassLoader isolated) || !isolated.location().contains(CONNECTOR_DIRECTORY)) {
            throw new IllegalStateException("SQL Server connector loaded outside its plugin directory: " + connector);
        }

        Class<?> converter = Class.forName(
                "org.edfi.kafka.connect.converters.SqlServerDocumentCacheJsonConverter", true, connector);
        requireFrom(converter, connector, CONNECTOR_DIRECTORY + "/ed-fi-kafka-connect-sqlserver-converter-");
        Class<?> contract = Class.forName("io.debezium.spi.converter.CustomConverter", false, connector);
        if (!contract.isInstance(converter.getDeclaredConstructor().newInstance())) {
            throw new IllegalStateException("The converter does not implement the connector's CustomConverter");
        }

        Class<?> driver = Class.forName("com.microsoft.sqlserver.jdbc.SQLServerDriver", true, connector);
        requireFrom(driver, connector, CONNECTOR_DIRECTORY + "/" + expectedDriverJar);
        System.out.println("OK: SQL Server connector loads the DocumentCache JSON converter and " + expectedDriverJar);
    }

    private static void requireFrom(Class<?> type, ClassLoader connector, String expectedLocation) {
        String location = type.getProtectionDomain().getCodeSource().getLocation().getPath();
        if (type.getClassLoader() != connector || !location.startsWith(expectedLocation)) {
            throw new IllegalStateException(type.getName() + " loaded from " + location + " by " + type.getClassLoader());
        }
    }
}
