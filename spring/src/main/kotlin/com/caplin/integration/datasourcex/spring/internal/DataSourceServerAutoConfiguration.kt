package com.caplin.integration.datasourcex.spring.internal

import com.caplin.integration.datasourcex.spring.BindingSettings
import com.caplin.integration.datasourcex.spring.DataSourceConfigurationProperties
import com.caplin.integration.datasourcex.util.LifecycleDataSource
import org.springframework.beans.factory.ObjectProvider
import org.springframework.boot.autoconfigure.AutoConfiguration
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean
import org.springframework.context.annotation.Bean

@AutoConfiguration
internal class DataSourceServerAutoConfiguration {
    @ConditionalOnMissingBean
    @Bean
    fun dataSourceMessageHandler(): DataSourceMessageHandler = DataSourceMessageHandler()

    @ConditionalOnMissingBean
    @Bean
    fun dataSourceServerBootstrap(
        dataSource: LifecycleDataSource,
        dataSourceMessageHandler: DataSourceMessageHandler,
        dataSourceInfo: DataSourceInfo,
        dataSourceConfigurationProperties: DataSourceConfigurationProperties,
        settings: ObjectProvider<BindingSettings<*>>,
    ): DataSourceServerBootstrap =
        DataSourceServerBootstrap(
            dataSource,
            dataSourceMessageHandler,
            dataSourceInfo,
            dataSourceConfigurationProperties.decodeUsernameObjectMappings,
            settings.orderedStream().toList(),
        )
}
