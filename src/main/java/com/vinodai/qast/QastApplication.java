package com.vinodai.qast;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.core.env.Profiles;

@SpringBootApplication
@ConfigurationPropertiesScan
public class QastApplication {

	public static void main(String[] args) {
		var context = SpringApplication.run(QastApplication.class, args);
		if (context.getEnvironment().acceptsProfiles(Profiles.of("eval"))) {
			System.exit(SpringApplication.exit(context));
		}
	}

}
