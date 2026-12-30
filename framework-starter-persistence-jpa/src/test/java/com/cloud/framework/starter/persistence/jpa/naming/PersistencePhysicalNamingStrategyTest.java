package com.cloud.framework.starter.persistence.jpa.naming;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.hibernate.boot.model.naming.Identifier;
import org.junit.jupiter.api.Test;

class PersistencePhysicalNamingStrategyTest {
    @Test
    void shouldStripTheConfiguredObjectSuffixAndApplyPrefixOnlyOnce() {
        PersistencePhysicalNamingStrategy strategy = new PersistencePhysicalNamingStrategy("app_", "_d_o");
        Identifier name = strategy.toPhysicalTableName(Identifier.toIdentifier("OrderItemDO", true), null);
        assertEquals("app_order_item", name.getText());
        assertTrue(name.isQuoted());
        assertEquals("app_order_item", strategy.toPhysicalTableName(name, null).getText());
    }

    @Test
    void shouldMatchNormalizedSuffixLiterallyWithoutWordBoundaries() {
        assertTable("OrderDO", "_d_o", "order");
        assertTable("todo", "_d_o", "to");
        assertTable("Todo", "_d_o", "to");
        assertTable("TODO", "_d_o", "to");
        assertTable("order_item_d_o", "_d_o", "order_item_d_o");
        assertTable("order_item_do", "_d_o", "order_item_");
    }

    @Test
    void shouldNormalizeOnlyTheConfiguredSuffix() {
        assertTable("OrderItemDetail", "_item_detail", "order_item_detail");
        assertTable("OrderItemDetail", "_DETAIL", "order_item_");
        assertTable("OrderItemDO", "_D-O", "order_item");
        assertTable("OrderItemDO", "_D O", "order_item");
        assertTable("OrderItemDO", "", "order_itemdo");
        assertTable("OrderItemDO", " ", "order_itemdo");
        assertTable("OrderItemDO", null, "order_itemdo");
    }

    private void assertTable(String logical, String suffix, String expected) {
        PersistencePhysicalNamingStrategy strategy = new PersistencePhysicalNamingStrategy("app_", suffix);
        Identifier table = strategy.toPhysicalTableName(Identifier.toIdentifier(logical), null);
        assertEquals("app_" + expected, table.getText(), logical);
    }
}
