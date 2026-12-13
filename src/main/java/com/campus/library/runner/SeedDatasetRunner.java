package com.campus.library.runner;

import com.campus.library.config.AppProperties;
import com.campus.library.service.SeedDatasetService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

/**
 * 按启动参数初始化数据库，并按需发布已登记的 OBS 演示对象。
 */
@Component
public class SeedDatasetRunner implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(SeedDatasetRunner.class);

    private final SeedDatasetService seedDatasetService;
    private final SeedObsDemo seedObsDemo;
    private final AppProperties appProperties;
    private final ObjectMapper objectMapper;

    public SeedDatasetRunner(
            SeedDatasetService seedDatasetService,
            SeedObsDemo seedObsDemo,
            AppProperties appProperties,
            ObjectMapper objectMapper
    ) {
        this.seedDatasetService = seedDatasetService;
        this.seedObsDemo = seedObsDemo;
        this.appProperties = appProperties;
        this.objectMapper = objectMapper;
    }

    @Override
    public void run(ApplicationArguments args) throws Exception {
        boolean reset = args.containsOption("seed-reset");
        boolean seed = args.containsOption("seed") || appProperties.getSeed().isAutoOnStartup();
        if (seed || reset) {
            SeedDatasetService.SeedResult result = seedDatasetService.seedDataset(reset);
            log.info("seed_dataset 完成:\n{}",
                    objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(result));
        }
        if (args.containsOption("seed-obs-demo")) {
            seedObsDemo.upload();
        }
    }
}
