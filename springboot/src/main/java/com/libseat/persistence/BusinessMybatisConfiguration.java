package com.libseat.persistence;

import com.baomidou.mybatisplus.annotation.DbType;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.extension.plugins.MybatisPlusInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.PaginationInnerInterceptor;
import com.baomidou.mybatisplus.spring.MybatisSqlSessionFactoryBean;
import com.libseat.entity.*;
import java.util.UUID;
import javax.sql.DataSource;
import org.apache.ibatis.session.SqlSessionFactory;
import org.apache.ibatis.session.LocalCacheScope;
import org.apache.ibatis.session.ExecutorType;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.*;

/** Uses the existing business datasource and transactionManager; production Mappers use the business template. */
@org.mybatis.spring.annotation.MapperScan(basePackages="com.libseat.persistence.mapper", sqlSessionTemplateRef="businessSqlSessionTemplate")
@Configuration(proxyBeanMethods = false)
public class BusinessMybatisConfiguration {
    @Bean(name="transactionManager")
    @Primary
    public org.springframework.jdbc.support.JdbcTransactionManager transactionManager(@Qualifier("dataSource") DataSource source) {
        return new org.springframework.jdbc.support.JdbcTransactionManager(source);
    }

    @Bean
    public SqlSessionFactory businessSqlSessionFactory(@Qualifier("dataSource") DataSource source) throws Exception {
        var configuration = new MybatisConfiguration();
        configuration.setMapUnderscoreToCamelCase(true);
        configuration.setLocalCacheScope(LocalCacheScope.STATEMENT);
        configuration.setCacheEnabled(false);
        configuration.setDefaultExecutorType(ExecutorType.SIMPLE);
        configuration.getTypeHandlerRegistry().register(UUID.class, UuidTypeHandler.class);
        register(configuration, UserRole.class); register(configuration, UserStatus.class);
        register(configuration, SeatArea.class); register(configuration, SeatStatus.class);
        register(configuration, ReservationStatus.class); register(configuration, WaitlistStatus.class);
        register(configuration, TokenType.class); register(configuration, ChangeRequestStatus.class);
        register(configuration, NotificationType.class);
        var pagination = new PaginationInnerInterceptor(DbType.POSTGRE_SQL);
        pagination.setMaxLimit(100L); pagination.setOverflow(false);
        var interceptor = new MybatisPlusInterceptor(); interceptor.addInnerInterceptor(pagination);
        var factory = new MybatisSqlSessionFactoryBean();
        factory.setMapperLocations(new org.springframework.core.io.support.PathMatchingResourcePatternResolver().getResources("classpath*:mapper/*.xml"));
        factory.setDataSource(source); factory.setConfiguration(configuration); factory.setPlugins(interceptor);
        return factory.getObject();
    }
    private static <E extends Enum<E>> void register(MybatisConfiguration configuration, Class<E> type) {
        configuration.getTypeHandlerRegistry().register(type, new PostgresEnumTypeHandler<>(type));
    }
    @Bean
    public SqlSessionTemplate businessSqlSessionTemplate(@Qualifier("businessSqlSessionFactory") SqlSessionFactory factory) {
        return new SqlSessionTemplate(factory);
    }
}
