package com.aquacare.iotdevice;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

@SpringBootApplication
@ConfigurationPropertiesScan
public class IotDeviceApplication {

    public static void main(String[] args) {
        SpringApplication.run(IotDeviceApplication.class, args);
    }
}
