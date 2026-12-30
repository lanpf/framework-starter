package com.cloud.framework.starter.persistence.mybatisplus;

import com.baomidou.mybatisplus.annotation.DbType;
import com.baomidou.mybatisplus.extension.plugins.MybatisPlusInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.DynamicTableNameInnerInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.InnerInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.PaginationInnerInterceptor;
import com.cloud.framework.kernel.error.FrameworkException;
import com.cloud.framework.persistence.PersistenceProperties;
import com.cloud.framework.persistence.error.PersistenceError;
import com.cloud.framework.persistence.naming.PersistenceTableNaming;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;

@AutoConfiguration
@ConditionalOnClass(MybatisPlusInterceptor.class)
public class PersistenceMybatisPlusAutoConfiguration {
    public static final String PAGINATION_INNER_INTERCEPTOR_BEAN_NAME = "paginationInnerInterceptor";
    public static final String DYNAMIC_TABLE_NAME_INNER_INTERCEPTOR_BEAN_NAME = "dynamicTableNameInnerInterceptor";

    @Bean
    @ConditionalOnMissingBean
    @ConfigurationProperties(prefix = "framework.persistence")
    public PersistenceProperties persistenceProperties() {
        return new PersistenceProperties();
    }

    @Bean
    @ConditionalOnMissingBean
    public MybatisPlusInterceptor mybatisPlusInterceptor(ObjectProvider<InnerInterceptor> innerInterceptors) {
        MybatisPlusInterceptor interceptor = new MybatisPlusInterceptor();
        innerInterceptors.orderedStream().forEach(interceptor::addInnerInterceptor);
        return interceptor;
    }

    @Bean(name = PAGINATION_INNER_INTERCEPTOR_BEAN_NAME)
    @ConditionalOnMissingBean(name = PAGINATION_INNER_INTERCEPTOR_BEAN_NAME)
    public InnerInterceptor paginationInnerInterceptor(PersistenceProperties properties) {
        DbType dbType = DbType.getDbType(properties.getDatabase());
        if (dbType == DbType.OTHER) {
            throw new FrameworkException(
                    PersistenceError.UNSUPPORTED_DATABASE,
                    "Unsupported framework.persistence.database: " + properties.getDatabase()
            );
        }
        return new PaginationInnerInterceptor(dbType);
    }

    @Bean(name = DYNAMIC_TABLE_NAME_INNER_INTERCEPTOR_BEAN_NAME)
    @ConditionalOnMissingBean(name = DYNAMIC_TABLE_NAME_INNER_INTERCEPTOR_BEAN_NAME)
    @Order(Ordered.HIGHEST_PRECEDENCE)
    public InnerInterceptor dynamicTableNameInnerInterceptor(PersistenceProperties properties) {
        return new DynamicTableNameInnerInterceptor(
                (sql, tableName) -> PersistenceTableNaming.apply(
                        tableName,
                        properties.getNaming().getTablePrefix(),
                        properties.getNaming().getTableSuffix()
                )
        );
    }
}
