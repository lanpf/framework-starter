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
    void shouldRespectWordBoundariesAndPreserveOrdinaryNames() {
        assertTable("todo", "_d_o", "todo");
        assertTable("Todo", "_d_o", "todo");
        assertTable("TODO", "_d_o", "todo");
        assertTable("OrderItemDO", "_d_o", "order_item");
        assertTable("order_item_d_o", "_d_o", "order_item");
        assertTable("order_item_do", "_d_o", "order_item");
        assertTable("OrderItemDetail", "_item_detail", "order");
        assertTable("OrderItemDetail", "_ITEM-DETAIL", "order");
        assertTable("OrderItemDetail", "_item detail", "order");
        assertTable("OrderItemDetail", "", "order_item_detail");
        assertTable("OrderItemDetail", null, "order_item_detail");
    }

    private void assertTable(String logical, String suffix, String expected) {
        PersistencePhysicalNamingStrategy strategy = new PersistencePhysicalNamingStrategy("app_", suffix);
        Identifier table = strategy.toPhysicalTableName(Identifier.toIdentifier(logical), null);
        assertEquals("app_" + expected, table.getText(), logical);
    }
}
