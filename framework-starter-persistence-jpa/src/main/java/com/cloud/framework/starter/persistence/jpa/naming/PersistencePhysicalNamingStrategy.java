package com.cloud.framework.starter.persistence.jpa.naming;

import com.cloud.framework.persistence.naming.PersistenceTableNaming;
import java.util.Locale;
import lombok.AllArgsConstructor;
import org.hibernate.boot.model.naming.CamelCaseToUnderscoresNamingStrategy;
import org.hibernate.boot.model.naming.Identifier;
import org.hibernate.engine.jdbc.env.spi.JdbcEnvironment;

@AllArgsConstructor
public class PersistencePhysicalNamingStrategy extends CamelCaseToUnderscoresNamingStrategy {
    private final String tablePrefix;
    private final String tableSuffix;

    @Override
    public Identifier toPhysicalTableName(Identifier logicalName, JdbcEnvironment jdbcEnvironment) {
        Identifier tableName = super.toPhysicalTableName(logicalName, jdbcEnvironment);
        if (tableName == null || tableName.getText() == null) {
            return tableName;
        }
        String physicalName = PersistenceTableNaming.apply(
                tableName.getText(),
                tablePrefix,
                matchingSuffix(logicalName.getText(), tableName.getText())
        );
        return Identifier.toIdentifier(physicalName, tableName.isQuoted());
    }

    private String matchingSuffix(String logical, String physical) {
        if (tableSuffix == null || tableSuffix.isBlank()) {
            return null;
        }
        String suffix = tableSuffix.toLowerCase(Locale.ROOT).replaceAll("[-\\s]+", "_");
        if (physical.endsWith(suffix)) {
            return physical.length() > suffix.length() ? suffix : null;
        }
        // Hibernate keeps trailing uppercase DO attached to the previous word.
        if ("_d_o".equals(suffix) || "_do".equals(suffix)) {
            if (physical.endsWith("_do") && physical.length() > 3) {
                return "_do";
            }
            if (logical.endsWith("DO") && logical.length() > 2
                    && Character.isLowerCase(logical.charAt(logical.length() - 3))) {
                return "do";
            }
        }
        return null;
    }
}
