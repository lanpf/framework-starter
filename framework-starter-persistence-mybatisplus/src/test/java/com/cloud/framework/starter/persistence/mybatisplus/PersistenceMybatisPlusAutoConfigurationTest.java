package com.cloud.framework.starter.persistence.mybatisplus;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.baomidou.mybatisplus.annotation.DbType;
import com.baomidou.mybatisplus.extension.plugins.MybatisPlusInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.DynamicTableNameInnerInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.InnerInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.PaginationInnerInterceptor;
import com.cloud.framework.kernel.error.FrameworkException;
import com.cloud.framework.persistence.PersistenceProperties;
import com.cloud.framework.persistence.error.PersistenceError;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.core.annotation.Order;

class PersistenceMybatisPlusAutoConfigurationTest {
    @Test
    void shouldRewriteOnlyTheConfiguredTableSuffixInSql() {
        PersistenceProperties properties = new PersistenceProperties();
        properties.getNaming().setTablePrefix("app_");
        properties.getNaming().setTableSuffix("_item_detail");
        DynamicTableNameInnerInterceptor naming = assertInstanceOf(DynamicTableNameInnerInterceptor.class,
                new PersistenceMybatisPlusAutoConfiguration().dynamicTableNameInnerInterceptor(properties));
        assertEquals("select * from app_orders where label = 'orders_item_detail'",
                naming.changeTable("select * from orders_item_detail where label = 'orders_item_detail'"));
        properties.getNaming().setTableSuffix("_d_o");
        assertEquals("select * from app_todo", naming.changeTable("select * from todo"));
    }

    @Test
    void shouldRejectAnUnsupportedDatabase() {
        PersistenceProperties properties = new PersistenceProperties();
        properties.setDatabase("unknown-engine");
        FrameworkException failure = assertThrows(FrameworkException.class,
                () -> new PersistenceMybatisPlusAutoConfiguration().paginationInnerInterceptor(properties));
        assertEquals(PersistenceError.UNSUPPORTED_DATABASE.getErrorCode(), failure.getErrorCode());
    }

    @Test
    void shouldApplyNamingBeforeCustomInterceptorsAndPaginateLast() {
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext(
                Customization.class, PersistenceMybatisPlusAutoConfiguration.class)) {
            List<InnerInterceptor> chain = context.getBean(MybatisPlusInterceptor.class).getInterceptors();
            assertEquals(3, chain.size());
            DynamicTableNameInnerInterceptor naming = assertInstanceOf(DynamicTableNameInnerInterceptor.class, chain.get(0));
            assertEquals("app_order_item", naming.getTableNameHandler().dynamicTableName("", "order_item_d_o"));
            assertEquals("app_order_item", naming.getTableNameHandler().dynamicTableName("", "app_order_item"));
            assertEquals(context.getBean("customInterceptor"), chain.get(1));
            assertEquals(DbType.POSTGRE_SQL, assertInstanceOf(PaginationInnerInterceptor.class, chain.get(2)).getDbType());
        }
    }

    static class Customization {
        @Bean
        PersistenceProperties properties() {
            PersistenceProperties properties = new PersistenceProperties();
            properties.setDatabase("postgresql");
            properties.getNaming().setTablePrefix("app_");
            return properties;
        }

        @Bean
        @Order(10)
        InnerInterceptor customInterceptor() {
            return new InnerInterceptor() {};
        }
    }
}
