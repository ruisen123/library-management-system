package com.library.support;

import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;

/** 在 Spring 容器刷新（数据源建连）之前先建好测试库并导入种子。 */
public class TestDbInitializer implements ApplicationContextInitializer<ConfigurableApplicationContext> {

    @Override
    public void initialize(ConfigurableApplicationContext applicationContext) {
        TestDb.reset();
    }
}
