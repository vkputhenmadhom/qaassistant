package com.vinodai.qast;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

@SpringBootApplication
@ConfigurationPropertiesScan
public class QastApplication {

	public static void main(String[] args) {
		SpringApplication.run(QastApplication.class, args);
	}

}
