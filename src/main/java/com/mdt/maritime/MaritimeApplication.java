package com.mdt.maritime;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

@SpringBootApplication
@ConfigurationPropertiesScan
public class MaritimeApplication {
    public static void main(String[] args) {
        SpringApplication.run(MaritimeApplication.class, args);
    }
}
